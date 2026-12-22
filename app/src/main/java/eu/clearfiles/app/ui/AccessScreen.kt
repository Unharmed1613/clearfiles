package eu.clearfiles.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.clearfiles.app.R
import eu.clearfiles.app.ui.theme.LocalClearColors

fun hasFileAccess(): Boolean = Environment.isExternalStorageManager()

fun openAccessSettings(context: Context) {
    val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null))
    try {
        context.startActivity(own)
    } catch (_: ActivityNotFoundException) {
        // Some devices only offer the list of all apps.
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}

@Composable
fun AccessScreen() {
    val colors = LocalClearColors.current
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(colors.page).safeDrawingPadding(), Alignment.Center) {
        Column(
            Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.access_title), Modifier.semantics { heading() },
                color = colors.heading, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(stringResource(R.string.access_text), color = colors.body, fontSize = 16.sp, lineHeight = 24.sp)
            Button(
                onClick = { openAccessSettings(context) },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.action, contentColor = colors.onAction),
            ) { Text(stringResource(R.string.access_button)) }
        }
    }
}
