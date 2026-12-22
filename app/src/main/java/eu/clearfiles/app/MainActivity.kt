package eu.clearfiles.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.clearfiles.app.ui.AccessScreen
import eu.clearfiles.app.ui.hasFileAccess
import eu.clearfiles.app.ui.theme.ClearFilesTheme

class MainActivity : ComponentActivity() {
    private var hasAccess by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        hasAccess = hasFileAccess()
        setContent { ClearFilesTheme { if (!hasAccess) AccessScreen() } }
    }

    override fun onResume() {
        super.onResume()
        hasAccess = hasFileAccess()
    }
}
