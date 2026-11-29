package app.redrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val TelegramBlue = Color(0xFF229ED9)
private val GitHubInk = Color(0xFF6E40C9)

@Composable
fun AccountsScreen(
    telegramConnected: Boolean,
    githubConnected: Boolean,
    onTelegram: () -> Unit,
    onTelegramLogout: () -> Unit,
    onGitHub: () -> Unit,
    onGitHubDisconnect: () -> Unit,
    onDone: (() -> Unit)?,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        BrandMark(96.dp)
        Text("reDrive", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            "Your own cloud drive, built on storage you already have.",
            style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        AccountCard(
            icon = Icons.AutoMirrored.Rounded.Send, color = TelegramBlue, title = "Telegram",
            body = "Photos, videos and documents in two private channels. Free, up to 2 GB per file.",
            connected = telegramConnected, onConnect = onTelegram, onDisconnect = onTelegramLogout,
        )
        AccountCard(
            icon = Icons.Rounded.Code, color = GitHubInk, title = "GitHub · optional",
            body = "Small text and code files in a private repo, with full version history.",
            connected = githubConnected, onConnect = onGitHub, onDisconnect = onGitHubDisconnect,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(
                "Keys and sessions stay encrypted on this phone. No reDrive server.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onDone != null) Button(onDone, Modifier.fillMaxWidth().height(52.dp)) { Text("Open my drive") }
    }
}

@Composable
private fun AccountCard(
    icon: ImageVector,
    color: Color,
    title: String,
    body: String,
    connected: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Color.White)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (connected) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(14.dp), tint = Color(0xFF16A34A))
                        Spacer(Modifier.width(4.dp))
                        Text("Connected", style = MaterialTheme.typography.labelMedium, color = Color(0xFF16A34A))
                    }
                } else {
                    Text("Not connected", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (connected) OutlinedButton(onDisconnect) { Text("Disconnect") }
        else FilledTonalButton(onConnect) { Text("Connect $title".substringBefore(" ·")) }
    }
}
