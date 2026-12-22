package org.novrin.home.model

import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.novrin.home.core.AlertNotice
import org.novrin.home.core.AlertRules
import org.novrin.home.core.Client
import org.novrin.home.core.Dial
import org.novrin.home.core.HomeAlert
import org.novrin.home.core.PairLink
import org.novrin.home.core.PairingCode
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Wire
import org.novrin.home.data.Remembered
import org.novrin.home.data.SavedServer
import org.novrin.home.data.ServerStore

/** Shows notifications. */
interface Teller {
    /** False when Android would drop them. */
    val allowed: Boolean
    fun tell(notice: AlertNotice)
    /** Takes away what is still shown about a server. */
    fun clear(server: String)
    /** Takes away one notification, by [AlertNotice.id]. */
    fun takeBack(notice: String)
}

/** Lets [HomeModel.checkAlerts] be called now and then while the app is closed. Called often with the same value. */
fun interface BackgroundChecks {
    fun set(on: Boolean)
}

/**
 * All servers this phone is paired with. One for the process: the screens and the background job share it, so that they
 * take turns and tell each alert once. Calls that throw, throw a [Problem], whose text is for people.
 * [scope] outlives every screen, and its dispatcher may block (files, Keystore).
 */
class HomeModel(
    private val store: ServerStore,
    private val dial: Dial,
    private val teller: Teller,
    private val checks: BackgroundChecks,
    private val phoneName: String,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val EVERY_MILLIS = 10_000L
        /** Numbers older than this are not shown as current when the app is opened again. */
        const val LONG_AWAY_MILLIS = 30_000L
        /** A server that answers for this long with the same numbers has stopped measuring. */
        const val STUCK_MILLIS = 180_000L
    }

    /** One pairing. Pairing again makes a new one, so an answer still on its way to the old one is dropped. */
    private class Keeper(val saved: SavedServer, var last: Remembered) {
        val id get() = saved.id
        /** Held while the server is asked about its state or alerts: an older list must never be taken after a newer one. */
        val turn = Mutex()
        @Volatile var client: Client? = null
        /** The server's own time and when it was first seen, by this phone's clock. */
        var measured = last.status?.let { s -> last.reached?.let { s.time to it } }
        var closed = false
        var loop: Job? = null
        fun close() { closed = true; loop?.cancel() }
    }

    /** Around every change of the files and of [keepers]. Never held while a server is asked. */
    private val disk = Any()
    @Volatile private var keepers: Map<String, Keeper> = store.servers.associate { it.id to Keeper(it, store.last(it.id)) }
    private val visible = MutableStateFlow(false)
    private val _state = MutableStateFlow(HomeState(
        servers = keepers.values.map { k -> Server(k.id, k.last.status?.serverName ?: k.saved.name, k.saved.address, status = k.last.status, reached = k.last.reached) },
        alertsOn = store.alertsOn,
        trouble = store.trouble,
    ))
    val state: StateFlow<HomeState> = _state.asStateFlow()

    init {
        keepers.values.forEach(::start)
        scope.launch { synchronized(disk) { store.removeLeftovers(); setChecks() } }
    }

    // What the activity says

    /** Servers are asked every ten seconds while this is true, at once when it becomes true, and never while it is false. */
    fun setVisible(yes: Boolean) {
        if (yes && !visible.value) _state.update { s ->
            s.copy(servers = s.servers.map { if (it.reach == Reach.Current && now() - (it.reached ?: 0) !in 0..LONG_AWAY_MILLIS) it.copy(reach = Reach.Loading) else it })
        }
        visible.value = yes
    }

    /**
     * A link opened the app or was scanned. Nothing is paired: it waits in [HomeState.asked] until the user decided.
     * Another link is dropped until then, so that no web page can change the question under a finger.
     */
    fun ask(link: String) = _state.update { if (it.asked != null) it else it.copy(asked = Asked(PairLink.parse(link))) }
    fun askedIsDone() = _state.update { it.copy(asked = null) }

    /** A notification was tapped. */
    fun show(server: String) = _state.update { if (it.server(server) == null) it else it.copy(toShow = server) }
    fun showIsDone() = _state.update { it.copy(toShow = null) }
    fun troubleIsRead() = _state.update { it.copy(trouble = null) }

    // Pairing

    /** The id of the server. Both go on when the caller is cancelled: the code works only once, and the token comes only with it. */
    suspend fun pair(link: PairLink, name: String = phoneName): String = pair(link.address, link.fingerprint, link.code, name) {
        _state.update { if (it.asked?.link === link) it.copy(asked = null) else it }
    }

    /** What people type: an address and a code. */
    suspend fun pair(address: String, code: String, name: String = phoneName): String =
        pair(ServerAddress.typed(address) ?: throw Problem.BadAddress, null, PairingCode.normalise(code) ?: throw Problem.BadCode, name)

    private suspend fun pair(address: ServerAddress, expected: String?, code: String, name: String, done: () -> Unit = {}): String = scope.async {
        // A problem is for the caller, not for the scope
        try { Result.success(pairNow(address, expected, code, name).also { done() }) } catch (p: Problem) { Result.failure(p) }
    }.await().getOrThrow()

    private suspend fun pairNow(address: ServerAddress, expected: String?, code: String, name: String): String {
        // Before anything is asked: the code works only once
        if (!store.maySave) throw Problem.NotSaved
        val fingerprint = expected ?: dial.fingerprint(address)
        val wire = dial.to(address, fingerprint)
        Client(wire).hello()
        val answer = Client(wire).pair(code, fingerprint, name)
        return synchronized(disk) { keep(address, fingerprint, answer.serverName, answer.token, wire) }
    }

    /** The same certificate again keeps its place, its numbers and which alerts were told. */
    private fun keep(address: ServerAddress, fingerprint: String, name: String, token: String, wire: Wire): String {
        val old = keepers.values.find { it.saved.fingerprint == fingerprint }
        val oldToken = old?.let { try { store.token(it.id) } catch (_: Problem) { null } }
        val saved = SavedServer(old?.id ?: UUID.randomUUID().toString(), name, address, fingerprint)
        try { store.keep(saved, token) } catch (p: Problem) { giveBack(wire, token); throw p }
        old?.close()
        old?.let(::worksAgain)
        val new = Keeper(saved, old?.last ?: Remembered())
        keepers = keepers + (saved.id to new)
        _state.update { s ->
            if (old == null) s.copy(servers = s.servers + Server(saved.id, name, address))
            else s.copy(servers = s.servers.map { if (it.id == saved.id) it.copy(name = name, address = address, reach = Reach.Loading) else it })
        }
        start(new)
        setChecks()
        if (oldToken != null) giveBack(wire, oldToken)
        return saved.id
    }

    private fun giveBack(wire: Wire, token: String) {
        scope.launch { try { Client(wire, token).logout() } catch (_: Problem) {} }
    }

    /**
     * Takes the server and its token off this phone first, then tells the server. Goes on when the caller is cancelled.
     * False when the server could not be told: it then still lists this phone until it is removed there.
     */
    suspend fun forget(id: String): Boolean = scope.async {
        val client = synchronized(disk) {
            val k = keepers[id] ?: return@async false
            val client = try { client(k) } catch (_: Problem) { null }
            k.close()
            keepers = keepers - id
            val name = state.value.server(id)?.name ?: k.saved.name
            val gone = store.forget(id)
            _state.update { s ->
                s.copy(servers = s.servers.filter { it.id != id }, toShow = s.toShow.takeIf { it != id }, trouble = if (gone) s.trouble else "$name was forgotten, but this could not be saved on this phone, so it may reappear. If it does, forget it again.")
            }
            teller.clear(id)
            setChecks()
            client
        }
        try { client?.logout(); client != null } catch (_: Problem) { false }
    }.await()

    // What people ask of one server

    /** Asks now. What comes of it is in [state]. */
    suspend fun refresh(id: String) = away { keepers[id]?.let { poll(it) } ?: Unit }

    suspend fun loadHistory(id: String, hours: Int = 24) = away {
        val history = client(keepers[id] ?: return@away).history(hours)
        change(id) { copy(history = history) }
    }

    suspend fun loadDevices(id: String) = away {
        val devices = client(keepers[id] ?: return@away).devices()
        change(id) { copy(devices = devices) }
    }

    /** Throws only when it was not removed. One that the server does not know any more is as good as removed. */
    suspend fun removeDevice(id: String, device: String) = away {
        try { client(keepers[id] ?: return@away).removeDevice(device) } catch (_: Problem.NotFound) {}
        change(id) { copy(devices = devices?.filter { it.id != device }) }
        scope.launch { try { loadDevices(id) } catch (_: Problem) {} }
    }

    /** All alerts that are shown now, on this phone only. */
    suspend fun markSeen(id: String) = away {
        val k = keepers[id] ?: return@away
        val shown = state.value.server(id)?.alerts.orEmpty()
        if (shown.none { it.seen == false }) return@away
        val top = shown.maxOf { it.id }
        k.turn.withLock {
            client(k).markSeen(top)
            change(id) { copy(alerts = alerts?.map { if (it.id <= top) it.copy(seen = true) else it }) }
        }
        teller.clear(id)
    }

    // Alerts while the app is closed

    /** Whether Android shows this app's notifications at all. Ask for the permission before [setAlerts]. */
    val notificationsAllowed get() = teller.allowed

    suspend fun setAlerts(on: Boolean) = away {
        synchronized(disk) {
            store.alertsOn = on
            val saved = store.alertsOn
            _state.update { it.copy(alertsOn = saved, trouble = if (saved == on) it.trouble else "The choice about alerts could not be saved on this phone.") }
            setChecks()
        }
    }

    /** For the background job. Does nothing while notifications are off or would be dropped, so that none is lost. */
    suspend fun checkAlerts() = away {
        if (!state.value.alertsOn || !teller.allowed) return@away
        coroutineScope {
            for (k in keepers.values) launch { k.turn.withLock { try { take(k, client(k).alerts()) } catch (p: Problem) { stopped(k, p) } } }
        }
    }

    // Inside

    private suspend fun <T> away(work: suspend CoroutineScope.() -> T): T = withContext(scope.coroutineContext[ContinuationInterceptor]!!, work)

    private fun setChecks() = checks.set(store.alertsOn && keepers.isNotEmpty())

    private fun start(k: Keeper) {
        k.loop = scope.launch { visible.collectLatest { yes -> while (yes) { poll(k); delay(EVERY_MILLIS) } } }
    }

    private fun client(k: Keeper): Client = k.client
        ?: Client(dial.to(k.saved.address, k.saved.fingerprint), store.token(k.id) ?: throw Problem.TokenRefused).also { k.client = it }

    private fun change(id: String, how: Server.() -> Server) = _state.update { s -> s.copy(servers = s.servers.map { if (it.id == id) it.how() else it }) }

    /** Not after the server was forgotten or paired again. */
    private inline fun ifKept(k: Keeper, work: () -> Unit) = synchronized(disk) { if (!k.closed) work() }

    private suspend fun poll(k: Keeper) = k.turn.withLock {
        try {
            val status = client(k).status()
            ifKept(k) {
                worksAgain(k)
                val before = k.measured
                // The second: this phone's clock was put back
                val since = if (before == null || before.first != status.time || before.second > now()) now() else before.second
                k.measured = status.time to since
                k.last = k.last.copy(status = status, reached = now())
                store.remember(k.id, k.last)
                change(k.id) { copy(name = status.serverName ?: name, reach = if (now() - since > STUCK_MILLIS) Reach.NotMeasuredSince(status.time) else Reach.Current, status = status, reached = k.last.reached) }
            }
            // Each time, also when the latest id is the same: an alert can open again under its old id
            val alerts = try { client(k).alerts() } catch (_: Problem) { null }
            if (alerts != null) take(k, alerts) else ifKept(k) { change(k.id) { copy(alertsFailed = true) } }
        } catch (p: Problem) {
            val reach = when (p) {
                Problem.TokenRefused -> Reach.PairAgain
                Problem.OtherCertificate -> Reach.OtherCertificate
                else -> k.last.reached?.let { Reach.NotReachedSince(it, p) } ?: Reach.NeverReached(p)
            }
            ifKept(k) { change(k.id) { copy(reach = reach) } }
        }
    }

    /** Told once, and again only after [worksAgain]. Saved first, like the alerts in [take]. */
    private fun stopped(k: Keeper, problem: Problem): Unit = ifKept(k) {
        val notice = AlertRules.stopped(problem, k.id, state.value.server(k.id)?.name ?: k.saved.name) ?: return
        val next = k.last.copy(stopTold = true)
        if (k.last.stopTold || !store.remember(k.id, next)) return
        k.last = next
        teller.tell(notice)
    }

    /** The caller saves [Keeper.last]. */
    private fun worksAgain(k: Keeper) {
        if (!k.last.stopTold) return
        k.last = k.last.copy(stopTold = false)
        teller.takeBack(AlertRules.stoppedId(k.id))
    }

    private fun take(k: Keeper, list: List<HomeAlert>): Unit = ifKept(k) {
        change(k.id) { copy(alerts = AlertRules.sorted(list), alertsFailed = false) }
        if (k.last.stopTold) { worksAgain(k); store.remember(k.id, k.last) }
        val news = AlertRules.news(k.last.highestAlert, list, k.last.passedOver)
        val next = k.last.copy(highestAlert = news.highest, passedOver = news.passedOver)
        if (next == k.last) return
        // What is not saved would be told again after a restart, so it waits for the next time
        if (!store.remember(k.id, next)) return
        k.last = next
        if (state.value.alertsOn) AlertRules.notices(news.toTell, k.id, state.value.server(k.id)?.name ?: k.saved.name).forEach(teller::tell)
    }
}
