package app.redrive.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.redrive.storage.LocalIndex
import app.redrive.storage.SecureStore
import app.redrive.sync.Sync
import app.redrive.sync.SyncPrefs
import app.redrive.ui.theme.BrandGradient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun mediaPermissions() = if (Build.VERSION.SDK_INT >= 33)
    arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

/** Backup settings: gallery albums, any folders the user picks, Wi-Fi only, and "back up now". */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SyncScreen(index: LocalIndex, store: SecureStore, onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    fun hasMedia() = mediaPermissions().all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    var galleryOn by remember { mutableStateOf(SyncPrefs.galleryOn(store) && hasMedia()) }
    var chosenAlbums by remember { mutableStateOf(SyncPrefs.albums(store)) }
    var albums by remember { mutableStateOf<List<Sync.Album>>(emptyList()) }
    var folders by remember { mutableStateOf(SyncPrefs.folders(store)) }
    var folderNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var folderStats by remember { mutableStateOf<Map<String, Pair<Int, Long>>>(emptyMap()) }
    var removing by remember { mutableStateOf<String?>(null) }
    var showAlbums by remember { mutableStateOf(false) }
    val suggestions = remember { Sync.SUGGESTIONS.filter { Sync.suggestionExists(it) } }
    var wifiOnly by remember { mutableStateOf(SyncPrefs.wifiOnly(store)) }
    var photos by remember { mutableIntStateOf(0) }
    var files by remember { mutableIntStateOf(0) }
    var syncAfterGrant by remember { mutableStateOf(false) }

    val infos by WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(Sync.NOW).collectAsState(emptyList())
    val running = infos.any { it.state == WorkInfo.State.RUNNING }
    val queued = infos.any { it.state == WorkInfo.State.ENQUEUED }

    LaunchedEffect(running) {
        withContext(Dispatchers.IO) { photos = index.syncedCount(); files = index.syncedDocCount() }
    }
    LaunchedEffect(galleryOn) { if (galleryOn) albums = withContext(Dispatchers.IO) { runCatching { Sync.albums(ctx) }.getOrDefault(emptyList()) } }
    LaunchedEffect(folders) {
        folderNames = withContext(Dispatchers.IO) { folders.associateWith { runCatching { Sync.folderName(ctx, Uri.parse(it)) }.getOrDefault("Folder") } }
        folderStats = withContext(Dispatchers.IO) { folders.associateWith { Sync.folderStats(ctx, Uri.parse(it)) } }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        // Notifications are optional (they only show progress); media access is what gallery backup needs.
        if (mediaPermissions().all { res[it] == true }) {
            galleryOn = true
            SyncPrefs.setGallery(store, true)
            Sync.schedule(ctx)
        }
        if (syncAfterGrant) Sync.syncNow(ctx)
        syncAfterGrant = false
    }
    fun askPermissions() {
        // Notifications show backup progress; media location lets smart search know where photos were taken.
        val extra = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null,
            if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACCESS_MEDIA_LOCATION else null,
        ).toTypedArray()
        permissionLauncher.launch(mediaPermissions() + extra)
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess) {
            if (uri.toString() !in folders) {
                folders = folders + uri.toString()
                SyncPrefs.setFolders(store, folders)
                Sync.schedule(ctx)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Backup & sync") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CloudSync, null, tint = app.redrive.ui.theme.Accent)
                        Spacer(Modifier.size(8.dp))
                        Text(
                            when { running -> "Backing up now…"; queued -> "Waiting for network…"; else -> "Your phone, mirrored to your cloud" },
                            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text("$photos photos & videos · $files files from folders backed up", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp), color = app.redrive.ui.theme.Accent, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                    Spacer(Modifier.height(6.dp))
                    Button(
                        {
                            if (galleryOn && !hasMedia()) { syncAfterGrant = true; askPermissions() } else Sync.syncNow(ctx)
                        },
                        enabled = !running && (galleryOn || folders.isNotEmpty()),
                                            ) {
                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Back up now")
                    }
                }
            }

            item { SectionTitle("Gallery") }
            item {
                SettingRow(Icons.Rounded.PhotoLibrary, MaterialTheme.colorScheme.onSurfaceVariant, "Photos & videos", "Originals go to the Telegram Media channel") {
                    Switch(galleryOn, { on ->
                        if (on) askPermissions() else { galleryOn = false; SyncPrefs.setGallery(store, false); Sync.schedule(ctx) }
                    })
                }
            }
            if (galleryOn) {
                item {
                    val picked = albums.filter { it.id in chosenAlbums }
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { showAlbums = true }
                            .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Albums", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (picked.isEmpty()) "Camera and Pictures (default) · tap to choose"
                                else picked.joinToString(", ") { it.name } + " · ${picked.sumOf { it.count }} items",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text("Change", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            item { SectionTitle("Folders") }
            item {
                Text(
                    "Back up any folder on your phone. Each one is copied to Folders/<name> in your drive, and edited files are sent again.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            items(folders, key = { it }) { f ->
                val name = folderNames[f] ?: "…"
                val stats = folderStats[f]
                Row(
                    Modifier.fillMaxWidth().animateItem().clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFF59E0B).copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Folder, null, tint = Color(0xFFF59E0B))
                    }
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Sync.prettyPath(Uri.parse(f)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stats?.let { "${it.first} file${if (it.first == 1) "" else "s"} · ${formatSize(it.second)} → Folders/$name" } ?: "Counting files…",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton({ removing = f }) { Icon(Icons.Rounded.Close, "Stop backing up $name") }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Quick add", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val added = folders.map { runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(it)) }.getOrDefault("") }.toSet()
                        suggestions.filter { "primary:${it.path}" !in added }.forEach { sug ->
                            AssistChip(
                                onClick = { folderPicker.launch(Sync.suggestionUri(sug)) },
                                label = { Text(sug.label) },
                                leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(18.dp)) },
                            )
                        }
                    }
                    FilledTonalButton({ folderPicker.launch(null) }) {
                        Icon(Icons.Rounded.Folder, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Choose another folder")
                    }
                    Text(
                        "Android's folder picker opens: tap “Use this folder”, then “Allow”. Android doesn't let apps pick the whole phone or the top of Downloads, so choose a folder inside it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item { SectionTitle("Options") }
            item {
                SettingRow(Icons.Rounded.Wifi, MaterialTheme.colorScheme.onSurfaceVariant, "Wi‑Fi only", "Don't use mobile data for backups") {
                    Switch(wifiOnly, { wifiOnly = it; SyncPrefs.setWifiOnly(store, it); Sync.schedule(ctx) })
                }
            }
            item {
                Text(
                    "Backup is one-way and runs about every 6 hours: files are copied from the phone to your cloud. Deleting on the phone never deletes them from the cloud.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
    }

    if (showAlbums) {
        ModalBottomSheet(onDismissRequest = { showAlbums = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Albums to back up", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (chosenAlbums.isEmpty()) "None picked: Camera and Pictures are backed up" else "${chosenAlbums.size} picked",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton({ chosenAlbums = albums.map { it.id }.toSet(); SyncPrefs.setAlbums(store, chosenAlbums) }) { Text("All") }
                    TextButton({ chosenAlbums = emptySet(); SyncPrefs.setAlbums(store, chosenAlbums) }) { Text("Clear") }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(albums, key = { it.id }) { a ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                chosenAlbums = if (a.id in chosenAlbums) chosenAlbums - a.id else chosenAlbums + a.id
                                SyncPrefs.setAlbums(store, chosenAlbums)
                            }.padding(horizontal = 16.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(a.id in chosenAlbums, null)
                            Spacer(Modifier.size(8.dp))
                            Text(a.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.count}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Button({ showAlbums = false }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) { Text("Done") }
            }
        }
    }

    removing?.let { f ->
        val name = folderNames[f] ?: "this folder"
        AlertDialog(
            onDismissRequest = { removing = null },
            icon = { Icon(Icons.Rounded.Folder, null) },
            title = { Text("Stop backing up $name?") },
            text = { Text("New changes won't be backed up. Files already in Folders/$name stay in your drive.") },
            confirmButton = {
                TextButton({
                    runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(f), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    folders = folders - f
                    SyncPrefs.setFolders(store, folders)
                    Sync.schedule(ctx)
                    removing = null
                }) { Text("Stop") }
            },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
private fun SettingRow(icon: ImageVector, color: Color, title: String, subtitle: String, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(color.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = color)
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        trailing()
    }
}
