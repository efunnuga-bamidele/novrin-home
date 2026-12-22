package org.novrin.home.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.novrin.home.core.PairedApp
import org.novrin.home.core.Problem
import org.novrin.home.core.Words
import org.novrin.home.core.ago
import org.novrin.home.model.HomeState
import org.novrin.home.model.Server
import org.novrin.home.ui.look.*

/** [forget] only asks; the question outlives this page. */
@Composable
fun SettingsPage(state: HomeState, actions: HomeActions, nav: Nav, go: (Nav) -> Unit, forget: (Server) -> Unit) = Scroll {
    Pane(title = "Servers") {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            state.servers.forEach { s ->
                fun openFor(page: Page) = go(nav.copy(server = s.id).open(page))
                SettingRow(s.name, "${s.address.label}. ${s.sentence(actions.now())}") {
                    Chip("Paired apps", { openFor(Page.Devices) }, Modifier.described("Apps paired with ${s.name}"))
                    Chip("Pair again", { openFor(Page.PairAgain) }, Modifier.described("Pair again with ${s.name}"))
                    Chip("Forget", { forget(s) }, Modifier.described("Forget ${s.name}"))
                }
            }
            Chip(if (state.servers.isEmpty()) "Add a server" else "Add another server", { go(nav.open(Page.Add)) })
        }
    }
    Pane(title = "This phone") { AlertsSwitch(state.alertsOn, actions) }
}

/** A name, a note about it and what can be done with it. */
@Composable
private fun SettingRow(title: String, note: String, word: String? = null, chips: (@Composable FlowRowScope.() -> Unit)? = null) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(title, Modifier.padding(end = 12.dp), style = NovrinType.BodyStrong)
            if (word != null) Text(word, color = NovrinColors.Ok, style = NovrinType.BodyStrong)
        }
        Note(note)
    }
    if (chips != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = chips)
}

private fun mayAsk(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

/** Alerts as notifications. Android is asked for its permission only here, before anything is turned on. */
@Composable
private fun AlertsSwitch(isOn: Boolean, actions: HomeActions) {
    val context = LocalContext.current
    val work = rememberWork()
    var isAllowed by remember { mutableStateOf(actions.notificationsAllowed()) }
    var isRefused by rememberSaveable { mutableStateOf(false) }
    val turnOn = {
        isAllowed = actions.notificationsAllowed()
        isRefused = !isAllowed
        if (isAllowed) work.start { actions.setAlerts(true) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turnOn() }
    // People come back from the settings of Android
    LifecycleResumeEffect(Unit) {
        isAllowed = actions.notificationsAllowed()
        if (isAllowed) isRefused = false
        onPauseOrDispose {}
    }
    val shown = isOn && isAllowed
    val isBlocked = !isAllowed && (isOn || isRefused)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(shown, enabled = !work.isBusy, role = Role.Switch) { on ->
            if (!on) work.start { actions.setAlerts(false) } else if (mayAsk(context)) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else turnOn()
        },
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text("Notifications", style = NovrinType.BodyStrong)
            Note(
                if (shown) "On. Each new alert is shown once. While the app is closed, this phone asks about every 15 minutes."
                else "Off. New alerts are only shown in this app.",
            )
        }
        NovrinSwitch(shown, null)
    }
    if (isBlocked) {
        Trouble("Android does not let this app show notifications. Allow them in the settings of Android" + if (isOn) "." else ", then turn them on here.")
        Chip("Open the notification settings", {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        })
    }
    work.problem?.let { Trouble(it) }
}

/** The phones and computers that may see this server. */
@Composable
fun DevicesPage(server: Server, actions: HomeActions, open: (Page) -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<PairedApp?>(null) }
    // Again when the server answers again
    LaunchedEffect(server.answers, turn) { problem = try { actions.loadDevices(server.id); null } catch (p: Problem) { p.text } }
    removing?.let { d ->
        val close = { removing = null }
        Question(
            "Remove ${d.name ?: "this app"}?", "It can then no longer see ${server.name}, until someone pairs it again.",
            "Remove", "Asking the server", close,
        ) { actions.removeDevice(server.id, d.id); close() }
    }
    Scroll {
        problem?.let {
            Pane {
                Trouble("The list could not be read. $it" + if (server.devices != null) " Below is the list from before." else "")
                Chip("Try again", { turn++ })
            }
        }
        if (problem == null || server.devices != null) Pane(title = "Apps paired with ${server.name}") {
            if (server.devices == null) Note("The list is not here yet.")
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                server.devices?.forEach { d ->
                    if (d.thisOne == true) SettingRow(d.title, "To remove it, forget the server in Settings.", "This phone") { Chip("Open Settings", { open(Page.Settings) }) }
                    else SettingRow(d.title, "Last seen: " + if (d.lastSeen == null) Words.UNKNOWN else server.status?.ago(d.lastSeen) ?: Words.moment(d.lastSeen)) {
                        Chip("Remove", { removing = d }, Modifier.described("Remove ${d.name ?: "this app"}"))
                    }
                }
            }
        }
    }
}

private val PairedApp.title get() = name ?: "Name not known"
