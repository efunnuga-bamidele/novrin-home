package org.novrin.home.data

import java.io.File
import java.security.ProviderException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress

class ServerStoreTest {
    @TempDir lateinit var folder: File
    private val soft = SoftKeys()
    private var mayRead = true
    private var mayWrite = true
    private val keys = object : KeySource {
        override fun get() = if (mayRead) soft.get() else throw ProviderException("not now")
        override fun getOrCreate() = if (mayWrite) soft.getOrCreate() else throw ProviderException("not now")
        override fun delete() = soft.delete()
    }
    private val server = SavedServer("a", "Home", ServerAddress.of("10.0.0.1", 8686)!!, "f")
    private val store by lazy { ServerStore(folder) { keys }.apply { keep(server, "old") } }

    @Test fun `pairing again while the Keystore is locked keeps the old token`(): Unit {
        store.token("a")
        mayRead = false
        mayWrite = false
        assertThrows(Problem.Keystore::class.java) { store.keep(server, "new") }
        mayRead = true
        assertEquals("old", store.token("a"))
    }

    @Test fun `pairing again that cannot be saved puts back a token that could not be read`(): Unit {
        store.token("a")
        File(folder, "servers.json").delete()
        File(folder, "servers.json/x").mkdirs()
        mayRead = false
        assertThrows(Problem.NotSaved::class.java) { store.keep(server, "new") }
        mayRead = true
        assertEquals("old", store.token("a"))
    }
}
