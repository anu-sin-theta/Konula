package app.redrive.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.automirrored.rounded.Send
import app.redrive.telegram.Telegram

@Composable
fun TelegramLoginScreen(onReady: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val auth by Telegram.auth.collectAsState()
    val error by Telegram.error.collectAsState()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { Telegram.start(ctx) }
    LaunchedEffect(auth) { if (auth is Telegram.Auth.Ready) onReady() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HeroIcon(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.Send, androidx.compose.ui.graphics.Color(0xFF229ED9), 72.dp)
        Text("Connect Telegram", style = MaterialTheme.typography.headlineSmall)

        when (val a = auth) {
            Telegram.Auth.Initializing -> Text("Starting…")
            Telegram.Auth.NeedCredentials -> {
                Text("Telegram needs every app to use its own API credentials. Sign in at my.telegram.org, open API development tools, create an app, and paste its api_id and api_hash here. They stay encrypted on this phone.")
                Button({ ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org/apps"))) }) { Text("Open my.telegram.org") }
                OutlinedTextField(
                    apiId, { apiId = it.filter(Char::isDigit) }, label = { Text("api_id") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    apiHash, { apiHash = it.trim() }, label = { Text("api_hash") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
                )
                Button(
                    { Telegram.saveCredentials(ctx, apiId.toInt(), apiHash) },
                    enabled = apiId.toIntOrNull() != null && apiHash.length >= 16,
                ) { Text("Save and continue") }
            }
            Telegram.Auth.Ready -> Text("Setting up your private channels…")
            Telegram.Auth.Closed -> {
                Text("Session closed.")
                Button({ Telegram.start(ctx) }) { Text("Try again") }
            }
            is Telegram.Auth.Failed -> Text(a.msg, color = MaterialTheme.colorScheme.error)
            Telegram.Auth.WaitPhone, is Telegram.Auth.WaitQr -> {
                if (a is Telegram.Auth.WaitQr) {
                    Text("Approve this login in your Telegram app:")
                    Button({
                        try {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.link)))
                        } catch (_: ActivityNotFoundException) {
                        }
                    }) { Text("Open Telegram") }
                } else {
                    Button({ Telegram.loginWithApp() }) { Text("Login with the Telegram app") }
                }
                Text("or use your phone number:")
                OutlinedTextField(
                    phone, { phone = it }, label = { Text("Phone (with country code)") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                Button({ Telegram.submitPhone(phone.trim()) }, enabled = phone.isNotBlank()) { Text("Send code") }
            }
            Telegram.Auth.WaitCode -> {
                Text("Enter the code Telegram sent you.")
                OutlinedTextField(
                    code, { code = it }, label = { Text("Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Button({ Telegram.submitCode(code.trim()) }, enabled = code.isNotBlank()) { Text("Continue") }
            }
            is Telegram.Auth.WaitPassword -> {
                Text("Two-step verification password" + if (a.hint.isNotBlank()) " (hint: ${a.hint})" else "")
                OutlinedTextField(
                    password, { password = it }, label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                Button({ Telegram.submitPassword(password) }, enabled = password.isNotBlank()) { Text("Continue") }
            }
        }

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(onBack) { Text("Back") }
    }
}
