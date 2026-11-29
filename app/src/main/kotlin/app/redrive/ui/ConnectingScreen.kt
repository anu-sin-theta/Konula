package app.redrive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.redrive.telegram.Telegram

/** Shown while a saved Telegram session comes back up (or if it needs logging in again). */
@Composable
fun ConnectingScreen(auth: Telegram.Auth, onAccounts: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        BrandMark(88.dp)
        when (auth) {
            Telegram.Auth.Initializing, Telegram.Auth.Ready -> {
                CircularProgressIndicator()
                Text("Connecting to your drive…", style = MaterialTheme.typography.titleMedium)
            }
            else -> {
                Text("Your Telegram session needs you to log in again.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                TextButton(onAccounts) { Text("Go to accounts") }
            }
        }
    }
}
