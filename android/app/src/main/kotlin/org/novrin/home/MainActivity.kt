package org.novrin.home

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Text
import androidx.compose.ui.res.stringResource
import org.novrin.home.ui.look.NovrinScaffold
import org.novrin.home.ui.look.NovrinTheme
import org.novrin.home.ui.look.NovrinType

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark bars whatever the system theme: the backdrop is always dark, so bar icons stay light.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Only the frame so far: the screens are not built yet.
        setContent { NovrinTheme { NovrinScaffold { Text(stringResource(R.string.app_name), style = NovrinType.SheetTitle) } } }
    }
}
