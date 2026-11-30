package app.redrive.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.redrive.BuildConfig
import app.redrive.smart.ModelRegistry
import app.redrive.smart.SmartIndex
import app.redrive.smart.SmartModel
import app.redrive.smart.SmartPrefs
import app.redrive.smart.SmartWorker
import app.redrive.storage.SecureStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings: smart search (models, schedule), backup, accounts, storage, about. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    index: SmartIndex,
    store: SecureStore,
    onBack: () -> Unit,
    onAccounts: () -> Unit,
    onOpenSync: () -> Unit,
    themeMode: String = "light",
    onThemeMode: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    BackHandler(onBack = onBack)

    var showModels by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    var askDownload by remember { mutableStateOf(false) }
    var setPass by remember { mutableStateOf(false) }
    var hour by remember { mutableStateOf(SmartPrefs.hour(store)) }
    var minute by remember { mutableStateOf(SmartPrefs.minute(store)) }
    var charging by remember { mutableStateOf(SmartPrefs.chargingOnly(store)) }
    val ready = SmartModel.ready(ctx)

    fun clock(h: Int, m: Int) = "%d:%02d %s".format(if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Smart search", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    IconButton({ showModels = true }) { Icon(Icons.Rounded.Info, "Models used on this phone", tint = MaterialTheme.colorScheme.primary) }
                }
            }
            item { SmartStatus(index) }
            if (!ready) {
                item {
                    Row2(Icons.Rounded.Download, MaterialTheme.colorScheme.onSurfaceVariant, "Download smart search model", "${formatSize(SmartModel.spec(ctx).size)} · one time") { askDownload = true }
                }
            }
            item {
                Row2(Icons.Rounded.Schedule, MaterialTheme.colorScheme.onSurfaceVariant, "Indexing schedule", "Every night at ${clock(hour, minute)}${if (charging) " · while charging" else ""}") { showTime = true }
            }
            item {
                val toggle = { on: Boolean -> charging = on; SmartPrefs.setChargingOnly(store, on); SmartWorker.schedule(ctx, replace = true) }
                Row2(
                    Icons.Rounded.BatteryChargingFull, Color(0xFF16A34A), "Only while charging",
                    "New photos are still indexed right away; the big nightly run waits for the charger",
                    { Switch(charging, { toggle(it) }) },
                ) { toggle(!charging) }
            }
            item {
                Row2(Icons.Rounded.PlayArrow, MaterialTheme.colorScheme.onSurfaceVariant, "Index now", "Process every photo that's waiting, right now") {
                    SmartWorker.kick(ctx, full = true)
                    scope.launch { snackbar.showSnackbar("Indexing started") }
                }
            }
            item {
                Row2(Icons.Rounded.Face, MaterialTheme.colorScheme.onSurfaceVariant, "Re-scan faces", "Find and group everyone again (names you gave are kept)") {
                    scope.launch {
                        withContext(kotlinx.coroutines.Dispatchers.IO) { index.resetFaces() }
                        SmartWorker.kick(ctx, full = true)
                        snackbar.showSnackbar("Re-scanning faces")
                    }
                }
            }
            item {
                Row2(Icons.Rounded.Sync, MaterialTheme.colorScheme.onSurfaceVariant, "Check for model updates", "Reads models.json from GitHub") {
                    scope.launch {
                        val before = SmartModel.id(ctx)
                        val spec = ModelRegistry.refresh(ctx)
                        val msg = when {
                            spec.id != before && SmartPrefs.consented(store) -> { SmartWorker.fetchModel(ctx); "New model ${spec.name}: downloading" }
                            spec.id != before -> "New model available: ${spec.name}"
                            else -> "You have the latest model"
                        }
                        snackbar.showSnackbar(msg)
                    }
                }
            }

            item { Section("Appearance") }
            item {
                val label = mapOf("light" to "Light", "dark" to "Dark", "system" to "Follow phone")
                Row2(
                    Icons.Rounded.Palette, MaterialTheme.colorScheme.onSurfaceVariant, "Theme", label[themeMode] ?: "Light",
                    { Text(label[themeMode] ?: "Light", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
                ) { onThemeMode(when (themeMode) { "light" -> "dark"; "dark" -> "system"; else -> "light" }) }
            }
            item {
                val on = app.redrive.smart.IndexCrypto.key(store) != null
                Row2(
                    Icons.Rounded.Lock, MaterialTheme.colorScheme.onSurfaceVariant,
                    if (on) "Passcode: on" else "Set a passcode",
                    if (on) "Faces, names and text from files sync encrypted. Tap to change."
                    else "Needed to sync faces, names and text from files (they stay on this phone until then)",
                ) { setPass = true }
            }
            item { Section("Backup & accounts") }
            item { Row2(Icons.Rounded.CloudSync, MaterialTheme.colorScheme.onSurfaceVariant, "Backup & sync", "Gallery albums, phone folders, Wi‑Fi only", onOpenSync) }
            item { Row2(Icons.Rounded.ManageAccounts, MaterialTheme.colorScheme.onSurfaceVariant, "Accounts", "Telegram and GitHub", onAccounts) }

            item { Section("Storage") }
            item {
                Row2(Icons.Rounded.Storage, MaterialTheme.colorScheme.onSurfaceVariant, "90-day cache", "The phone keeps 90 days of search index and opened files; older index lives on GitHub and comes back when a search needs it", null)
            }
            item { Section("About") }
            item {
                Text(
                    "reDrive ${BuildConfig.VERSION_NAME} · github.com/anu-sin-theta/reDrive",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp).clickable {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/anu-sin-theta/reDrive")))
                    },
                )
            }
        }
    }

    if (showModels) ModelsDialog { showModels = false }
    if (askDownload) ModelPrompt(store, onDone = { askDownload = false })
    if (setPass) PasscodeDialog(PasscodeMode.Set, store) { setPass = false }
    if (showTime) {
        val state = rememberTimePickerState(hour, minute, is24Hour = false)
        AlertDialog(
            onDismissRequest = { showTime = false },
            title = { Text("Nightly indexing time") },
            text = { TimePicker(state) },
            confirmButton = {
                TextButton({
                    hour = state.hour; minute = state.minute
                    SmartPrefs.setTime(store, hour, minute)
                    SmartWorker.schedule(ctx, replace = true)
                    showTime = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ showTime = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Row2(icon: ImageVector, color: Color, title: String, subtitle: String, onClick: (() -> Unit)?) =
    Row2(icon, color, title, subtitle, null, onClick)

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
private fun Row2(icon: ImageVector, color: Color, title: String, subtitle: String, trailing: (@Composable () -> Unit)?, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = color)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) trailing() else if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The ⓘ dialog: every model or engine that runs on this phone, what it does, and where it came from. */
@Composable
fun ModelsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val spec = SmartModel.spec(ctx)
    val ready = SmartModel.ready(ctx)
    PopDialog(Icons.Rounded.Memory, onDismiss = onDismiss) {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("On-device models", style = MaterialTheme.typography.headlineSmall)
                ModelItem(
                    Icons.Rounded.AutoAwesome, spec.name, spec.purpose,
                    listOf(
                        "Status" to if (ready) "Downloaded${SmartModel.backend?.let { " · runs on $it" } ?: ""}" else "Not downloaded",
                        "Size" to formatSize(spec.size),
                        "Vector" to "${spec.dim} dims, int8 (${spec.dim} bytes per photo)",
                        "Runtime" to spec.runtime,
                        "License" to spec.license,
                        "From" to spec.urls.joinToString(" → ") { Uri.parse(it).host ?: it },
                    ),
                )
                HorizontalDivider()
                val face = app.redrive.smart.ModelRegistry.face(ctx)
                ModelItem(
                    Icons.Rounded.Face, face.name, face.purpose,
                    listOf(
                        "Status" to if (app.redrive.smart.FaceModel.ready(ctx)) "Downloaded" else "Downloads with smart search",
                        "Size" to formatSize(face.size), "Vector" to "${face.dim} dims per face",
                        "Runtime" to face.runtime, "License" to face.license,
                    ),
                )
                HorizontalDivider()
                ModelItem(
                    Icons.Rounded.TextFields, "ML Kit text & face detection", "Reads text (Latin + Devanagari) and finds faces in photos",
                    listOf("Runs" to "On the phone; models come from Google Play services"),
                )
                HorizontalDivider()
                ModelItem(
                    Icons.Rounded.Sync, "TDLib (Telegram)", "Official Telegram client library, built from source",
                    listOf("Size" to "≈18 MB, bundled", "License" to "BSL-1.0"),
                )
                HorizontalDivider()
                ModelItem(
                    Icons.Rounded.Place, "Android Geocoder", "Turns a photo's GPS into a place name",
                    listOf("Runs" to "System service; sends coordinates to Google, cached per ~1 km"),
                )
                Text(
                    "Model list: ${ModelRegistry.URL_.removePrefix("https://")}",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onDismiss) { Text("Close") } }
            }
    }
}

@Composable
private fun ModelItem(icon: ImageVector, name: String, purpose: String, facts: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(name, style = MaterialTheme.typography.titleSmall)
        }
        Text(purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        facts.forEach { (k, v) ->
            Row {
                Text("$k  ", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The popup asking once to download the smart-search model (pops in with a pulsing sparkle). */
@Composable
fun ModelPrompt(store: SecureStore, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val spec = SmartModel.spec(ctx)
    var mobile by remember { mutableStateOf(false) }
    PopDialog(Icons.Rounded.AutoAwesome, onDismiss = onDone) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Turn on smart search?", style = MaterialTheme.typography.headlineSmall)
            Text("Find photos by what's in them: “sunset”, “food”, “mumbai beach 2026”.")
            Text(
                "reDrive needs a one-time download of ${spec.name} (${formatSize(spec.size)}). It runs entirely on this phone; your photos are never sent anywhere to be analysed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.clip(MaterialTheme.shapes.small).clickable { mobile = !mobile }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(mobile, { mobile = it })
                Text("Also use mobile data", style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onDone) { Text("Later") }
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Button({
                    SmartPrefs.setConsented(store)
                    SmartPrefs.setAnyNetwork(store, mobile)
                    SmartWorker.fetchModel(ctx)
                    onDone()
                }) {
                    Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Download")
                }
            }
        }
    }
}
