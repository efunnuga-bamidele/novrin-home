package org.novrin.home

import android.app.Application
import android.os.Build
import android.provider.Settings
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.novrin.home.alerts.AlertSchedule
import org.novrin.home.alerts.Notifications
import org.novrin.home.data.AndroidKeystoreKey
import org.novrin.home.data.ServerStore
import org.novrin.home.model.HomeModel
import org.novrin.home.net.PinnedDial

/** Holds the one [HomeModel] that the screens and the background job share. */
class HomeApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var model: HomeModel
        private set

    override fun onCreate() {
        super.onCreate()
        model = HomeModel(
            // Never backed up: a token belongs to this phone
            ServerStore(File(noBackupFilesDir, "servers"), ::AndroidKeystoreKey),
            PinnedDial(), Notifications(this), AlertSchedule(this),
            phoneName = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL ?: "Android",
            scope,
        )
    }
}
