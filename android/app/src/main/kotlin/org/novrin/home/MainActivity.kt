package org.novrin.home

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import org.novrin.home.alerts.Notifications
import org.novrin.home.ui.look.NovrinScaffold
import org.novrin.home.ui.look.NovrinTheme
import org.novrin.home.ui.look.NovrinType

class MainActivity : ComponentActivity() {
    private val model get() = (application as HomeApp).model

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark bars whatever the system theme: the backdrop is always dark, so bar icons stay light.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Only the frame so far: the screens are not built yet.
        setContent { NovrinTheme { NovrinScaffold { Text(stringResource(R.string.app_name), style = NovrinType.SheetTitle) } } }
        // Not when Android builds the screen again, and not from the list of recent apps: that intent was dealt with
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onStart() {
        super.onStart()
        model.setVisible(true)
    }

    override fun onStop() {
        model.setVisible(false)
        super.onStop()
    }

    /** A pairing link is only handed on, never followed; any app can send one. */
    private fun take(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(model::ask)
        intent.getStringExtra(Notifications.SERVER)?.let(model::show)
    }
}
