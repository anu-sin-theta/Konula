package app.redrive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.redrive.smart.IndexCrypto
import app.redrive.smart.SmartIndex
import app.redrive.smart.SmartWorker
import app.redrive.storage.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PasscodeMode { Set, Unlock }

/**
 * Set: pick the passcode that encrypts faces, names and text read from files before they go to
 * GitHub (also used to change it). Unlock: this phone found an encrypted index on GitHub (new phone or
 * reinstall) and needs the passcode to read it.
 */
@Composable
fun PasscodeDialog(mode: PasscodeMode, store: SecureStore, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val changing = mode == PasscodeMode.Set && IndexCrypto.key(store) != null

    PopDialog(Icons.Rounded.Lock, onDismiss = { if (!busy) onDone() }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                when {
                    mode == PasscodeMode.Unlock -> "Enter your reDrive passcode"
                    changing -> "Change passcode"
                    else -> "Protect people & text"
                },
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                if (mode == PasscodeMode.Unlock)
                    "Your search index on GitHub is encrypted. Enter the passcode you chose to bring back people, names and text from your files."
                else
                    "Faces, names and text read from your photos and documents are encrypted with this passcode before they reach GitHub. It never leaves this phone. If you forget it, those parts can't be recovered (photos are not affected).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                pass, { pass = it; error = null }, label = { Text("Passcode") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (mode == PasscodeMode.Set) {
                OutlinedTextField(
                    again, { again = it; error = null }, label = { Text("Repeat passcode") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton({ onDone() }, enabled = !busy) { Text(if (mode == PasscodeMode.Unlock) "Not now" else "Later") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        when {
                            pass.length < 6 -> error = "Use at least 6 characters"
                            mode == PasscodeMode.Set && pass != again -> error = "The two passcodes don't match"
                            else -> scope.launch {
                                busy = true
                                // PBKDF2 with 210k rounds takes a moment on purpose: it's what makes guessing slow.
                                val ok = withContext(Dispatchers.Default) {
                                    if (mode == PasscodeMode.Unlock) {
                                        val remote = store.get("idx_remote")?.let { runCatching { IndexCrypto.fromJson(org.json.JSONObject(it)) }.getOrNull() }
                                        val key = remote?.let { IndexCrypto.unlock(pass, it) }
                                        if (key != null) {
                                            IndexCrypto.save(store, key, remote)
                                            IndexCrypto.setNeedsPasscode(store, false)
                                            true
                                        } else false
                                    } else {
                                        val (key, params) = IndexCrypto.create(pass)
                                        if (changing) IndexCrypto.rotate(store, key, params)
                                        else {
                                            IndexCrypto.save(store, key, params)
                                            // First passcode: send the personal parts that were kept on the phone until now.
                                            SmartIndex(ctx).markAllDirty()
                                        }
                                        true
                                    }
                                }
                                busy = false
                                if (ok) {
                                    SmartWorker.kick(ctx, full = mode == PasscodeMode.Unlock)
                                    onDone()
                                } else error = "That passcode doesn't match"
                            }
                        }
                    },
                    enabled = !busy && pass.isNotEmpty(),
                ) {
                    if (busy) CircularProgressIndicator(Modifier.width(18.dp), strokeWidth = 2.dp)
                    else Text(if (mode == PasscodeMode.Unlock) "Unlock" else "Save")
                }
            }
        }
    }
}
