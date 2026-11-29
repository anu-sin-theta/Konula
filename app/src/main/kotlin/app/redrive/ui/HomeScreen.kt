package app.redrive.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.material.icons.rounded.Settings
import app.redrive.smart.SmartModel
import app.redrive.smart.SmartPrefs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.redrive.storage.Backends
import app.redrive.storage.Entry
import app.redrive.storage.LocalIndex
import app.redrive.storage.Router
import app.redrive.storage.SecureStore
import app.redrive.smart.SmartIndex
import app.redrive.smart.SmartSearch
import app.redrive.smart.SmartWorker
import app.redrive.sync.SyncPrefs
import app.redrive.telegram.Telegram
import app.redrive.ui.theme.BrandGradient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun displayName(ctx: Context, uri: Uri): String =
    if (uri.scheme == "file") uri.lastPathSegment ?: "file"
    else ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "file_${System.currentTimeMillis()}"

private fun join(folder: String, name: String) = listOf(folder, name).filter { it.isNotEmpty() }.joinToString("/")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    backend: Router,
    index: LocalIndex,
    store: SecureStore,
    sharedUris: List<Uri>,
    onSharesHandled: () -> Unit,
    onSettings: () -> Unit,
    onOpenSync: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var path by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf<Category?>(null) }
    var grid by rememberSaveable { mutableStateOf(store.get("view_grid") == "1") }

    var entries by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<List<LocalIndex.SourceStat>>(emptyList()) }

    var previewing by remember { mutableStateOf<Entry?>(null) }
    var selected by remember { mutableStateOf<Entry?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Entry?>(null) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    var saving by remember { mutableStateOf<Entry?>(null) }
    var cameraFile by remember { mutableStateOf<File?>(null) }
    val transfers by Telegram.transfers.collectAsState()
    val smartIndex = remember { SmartIndex(ctx) }
    var askModel by remember { mutableStateOf(!SmartModel.ready(ctx) && !SmartPrefs.consented(store)) }
    val gridState = rememberLazyGridState()
    val fabExpanded by remember { derivedStateOf { gridState.firstVisibleItemIndex == 0 } }
    var smart by remember { mutableStateOf<SmartSearch.Result?>(null) }
    var smartNote by remember { mutableStateOf<String?>(null) }

    suspend fun reindex() {
        try {
            val tree = backend.tree()
            withContext(Dispatchers.IO) { index.replaceAll(tree) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        stats = withContext(Dispatchers.IO) { index.stats() }
    }

    fun run(label: String, block: suspend () -> Unit) = scope.launch {
        busy = label
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "Something went wrong")
        } finally {
            busy = null
        }
    }

    suspend fun uploadUris(uris: List<Uri>, folder: String) {
        uris.forEachIndexed { i, uri ->
            busy = if (uris.size > 1) "Uploading ${i + 1} of ${uris.size}…" else "Uploading…"
            val name = displayName(ctx, uri)
            val staged = withContext(Dispatchers.IO) { Backends.stage(ctx, name) { ctx.contentResolver.openInputStream(uri)!! } }
            try {
                backend.upload(join(folder, name), staged)
            } finally {
                Backends.unstage(staged)
            }
        }
        reindex()
        refresh++
        SmartWorker.kick(ctx)
    }

    LaunchedEffect(Unit) {
        stats = withContext(Dispatchers.IO) { index.stats() }
        reindex()
    }

    LaunchedEffect(path, query, category, refresh) {
        loading = true
        try {
            entries = when {
                query.isNotBlank() -> withContext(Dispatchers.IO) { index.search(query) }
                category != null -> withContext(Dispatchers.IO) { index.byExtensions(category!!.exts) }
                else -> backend.list(path)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            snackbar.showSnackbar(e.message ?: "Couldn't load files")
        } finally {
            loading = false
        }
    }

    // Smart search: meaning, place and date, ranked on the phone. Older months are fetched from GitHub on demand.
    LaunchedEffect(query) {
        smart = null
        smartNote = null
        val q = query.trim()
        if (q.length < 2) return@LaunchedEffect
        delay(400)
        try {
            smart = SmartSearch.search(ctx, smartIndex, q)
            smartNote = "Looking through older photos…"
            if (SmartSearch.loadOlder(ctx, smartIndex)) smart = SmartSearch.search(ctx, smartIndex, q)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            smartNote = "Smart search: ${e.message}"
            return@LaunchedEffect
        }
        smartNote = null
    }

    // Files shared into reDrive from other apps land in Inbox.
    LaunchedEffect(sharedUris) {
        if (sharedUris.isNotEmpty()) {
            val list = sharedUris
            onSharesHandled()
            run("Saving shared files…") {
                uploadUris(list, "Inbox")
                snackbar.showSnackbar("Saved ${list.size} file${if (list.size > 1) "s" else ""} to Inbox")
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) run("Uploading…") { uploadUris(uris, path) }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile
        cameraFile = null
        if (ok && f != null) run("Uploading photo…") {
            try { backend.upload(join("Camera", f.name), f) } finally { f.delete() }
            reindex(); refresh++
            SmartWorker.kick(ctx)
            snackbar.showSnackbar("Photo saved to Camera")
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val e = saving
        saving = null
        if (uri != null && e != null) run("Saving to phone…") {
            FileActions.saveTo(ctx, FileActions.fetch(ctx, backend, e), uri)
            snackbar.showSnackbar("Saved ${e.name}")
        }
    }

    previewing?.let { p ->
        PreviewScreen(p, backend, onBack = { previewing = null }, onSave = { saving = it; saver.launch(it.name) })
        return
    }

    BackHandler(enabled = searching || category != null || path.isNotEmpty()) {
        when {
            searching -> { searching = false; query = "" }
            category != null -> category = null
            else -> path = path.substringBeforeLast('/', "")
        }
    }

    fun openEntry(e: Entry) {
        if (e.isDir) { category = null; query = ""; searching = false; path = e.path } else previewing = e
    }

    val atRoot = path.isEmpty() && query.isBlank() && category == null
    val uploads = transfers.values.filter { it.upload }

    Scaffold(
        topBar = {
          AnimatedContent(
              targetState = searching,
              transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
              label = "topbar",
          ) { isSearching ->
            if (isSearching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                TopAppBar(
                    navigationIcon = { IconButton({ searching = false; query = "" }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close search") } },
                    title = {
                        TextField(
                            query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
                            placeholder = { Text("Search your whole drive") }, singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                            ),
                        )
                    },
                    actions = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        if (path.isNotEmpty() || category != null) {
                            IconButton({ if (category != null) category = null else path = path.substringBeforeLast('/', "") }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                            }
                        } else {
                            BrandMark(36.dp, Modifier.padding(start = 12.dp, end = 4.dp))
                        }
                    },
                    title = {
                        Column {
                            AnimatedContent(
                                targetState = category?.label ?: path.substringAfterLast('/').ifEmpty { "reDrive" },
                                transitionSpec = {
                                    (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                                },
                                label = "title",
                            ) { title ->
                                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (path.contains('/')) {
                                Text("/$path", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    actions = {
                        if (!atRoot) IconButton({ searching = true }) { Icon(Icons.Rounded.Search, "Search") }
                        IconButton({ grid = !grid; store.put("view_grid", if (grid) "1" else "0") }) {
                            Icon(if (grid) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView, "Change view")
                        }
                        IconButton(onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
                    },
                )
            }
          }
        },
        floatingActionButton = {
            if (!searching && category == null) {
                ExtendedFloatingActionButton(
                    expanded = fabExpanded,
                    onClick = { showCreate = true },
                    icon = { Icon(Icons.Rounded.Add, null) },
                    text = { Text("New") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (uploads.isNotEmpty()) TransferBar(uploads) },
    ) { pad ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; reindex(); refresh++; refreshing = false } },
            modifier = Modifier.padding(pad).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                if (busy != null || loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    busy?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }
                LazyVerticalGrid(
                    columns = if (grid) GridCells.Adaptive(108.dp) else GridCells.Fixed(1),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (grid) 10.dp else 2.dp),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val full: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }
                    if (atRoot) {
                        item(span = full) { SearchPill({ searching = true }, Modifier.appear(0)) }
                        item(span = full) { Box(Modifier.appear(70)) { StorageCard(stats) } }
                        item(span = full) { Box(Modifier.appear(140)) { BackupCard(store, onOpenSync) } }
                    }
                    if (path.isEmpty() && query.isBlank()) {
                        item(span = full) { Box(Modifier.appear(210)) { CategoryRow(category) { category = if (category == it) null else it } } }
                    }
                    if (searching) {
                        item(span = full) { SmartStatus(smartIndex, smartNote) }
                    }
                    if ((query.isNotBlank() && entries.isNotEmpty()) || category != null) {
                        item(span = full) {
                            Text(
                                if (query.isNotBlank()) "Name matches · ${entries.size}" else "${entries.size} result${if (entries.size == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        }
                    } else if (atRoot && entries.isNotEmpty()) {
                        item(span = full) {
                            Text("All files", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                        }
                    }
                    val smartHits = smart?.entries.orEmpty().let { hits ->
                        val shown = entries.map { it.id }.toSet()
                        hits.filter { it.id !in shown }
                    }
                    if (entries.isEmpty() && !loading && smartHits.isEmpty()) {
                        item(span = full) {
                            EmptyState(
                                searching = query.isNotBlank() || category != null,
                                text = when {
                                    query.isNotBlank() -> "Nothing matches “$query”"
                                    category != null -> "No ${category!!.label.lowercase()} yet"
                                    else -> "This folder is empty"
                                },
                            )
                        }
                    }
                    itemsIndexed(entries, key = { _, e -> e.id }) { i, e ->
                        val showPath = query.isNotBlank() || category != null
                        Box(Modifier.animateItem().appear(if (i < 14) 260 + i * 40 else 0)) {
                            if (grid) FileTile(e, onClick = { openEntry(e) }, onMore = { selected = e })
                            else FileRow(e, showPath, onClick = { openEntry(e) }, onMore = { selected = e })
                        }
                    }
                    if (query.isNotBlank() && smartHits.isNotEmpty()) {
                        item(span = full) {
                            Column(Modifier.padding(top = 16.dp, bottom = 4.dp)) {
                                Text("Smart matches", style = MaterialTheme.typography.titleSmall)
                                smart?.summary?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        itemsIndexed(smartHits, key = { _, e -> "smart:" + e.id }) { i, e ->
                            Box(Modifier.animateItem().appear(if (i < 14) i * 45 else 0)) {
                                if (grid) FileTile(e, onClick = { openEntry(e) }, onMore = { selected = e })
                                else FileRow(e, true, onClick = { openEntry(e) }, onMore = { selected = e })
                            }
                        }
                    }
                }
            }
        }
    }

    if (askModel) ModelPrompt(store, onDone = { askModel = false })

    if (showCreate) {
        ModalBottomSheet(onDismissRequest = { showCreate = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text("Add to /$path", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                SheetAction(Icons.Rounded.UploadFile, "Upload files", "Pick one or more files") { showCreate = false; picker.launch("*/*") }
                SheetAction(Icons.Rounded.PhotoCamera, "Take a photo", "Goes straight to the Camera folder") {
                    showCreate = false
                    val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
                    val f = File(dir, "IMG_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg")
                    cameraFile = f
                    camera.launch(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f))
                }
                SheetAction(Icons.Rounded.CreateNewFolder, "New folder", null) { showCreate = false; newFolder = true }
                SheetAction(Icons.Rounded.CloudSync, "Backup & sync", "Gallery albums and phone folders") { showCreate = false; onOpenSync() }
                val widgets = android.appwidget.AppWidgetManager.getInstance(ctx)
                if (widgets.isRequestPinAppWidgetSupported) {
                    SheetAction(Icons.Rounded.Widgets, "Add reCamera widget", "One tap on your home screen shoots straight into reDrive, even offline") {
                        showCreate = false
                        widgets.requestPinAppWidget(android.content.ComponentName(ctx, app.redrive.widget.ReCameraWidget::class.java), null, null)
                    }
                }
            }
        }
    }

    selected?.let { e ->
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    KindTile(e, 52.dp, corner = 14.dp)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (e.isDir) "Folder · /${e.path}" else listOf(formatSize(e.size), sourceLabel(e.source)).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (!e.isDir) {
                    SheetAction(Icons.Rounded.Visibility, "Preview", null) { selected = null; previewing = e }
                    SheetAction(Icons.Rounded.Share, "Share", null) {
                        selected = null
                        run("Preparing…") { FileActions.share(ctx, FileActions.fetch(ctx, backend, e)) }
                    }
                    SheetAction(Icons.Rounded.Download, "Save to phone", null) { selected = null; saving = e; saver.launch(e.name) }
                    SheetAction(Icons.Rounded.DriveFileRenameOutline, "Rename", null) { selected = null; renaming = e }
                } else {
                    SheetAction(Icons.Rounded.ChevronRight, "Open", null) { selected = null; openEntry(e) }
                }
                SheetAction(Icons.Rounded.Delete, "Delete", null, danger = true) { selected = null; deleting = e }
            }
        }
    }

    if (newFolder) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newFolder = false },
            icon = { Icon(Icons.Rounded.CreateNewFolder, null) },
            title = { Text("New folder") },
            text = { OutlinedTextField(name, { name = it.replace("/", "") }, singleLine = true, placeholder = { Text("Folder name") }) },
            confirmButton = {
                TextButton({
                    newFolder = false
                    run("Creating folder…") { backend.mkdir(join(path, name.trim())); reindex(); refresh++ }
                }, enabled = name.isNotBlank()) { Text("Create") }
            },
            dismissButton = { TextButton({ newFolder = false }) { Text("Cancel") } },
        )
    }

    renaming?.let { e ->
        var name by remember(e.id) { mutableStateOf(e.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            icon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
            title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it.replace("/", "") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    renaming = null
                    run("Renaming…") {
                        backend.rename(e, join(e.path.substringBeforeLast('/', ""), name.trim()))
                        reindex(); refresh++
                    }
                }, enabled = name.isNotBlank() && name.trim() != e.name) { Text("Rename") }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }

    deleting?.let { e ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete ${if (e.isDir) "folder" else "file"}?") },
            text = {
                Text(
                    if (e.isDir) "“${e.name}” and everything inside it will be permanently deleted from your cloud."
                    else "“${e.name}” will be permanently deleted from ${sourceLabel(e.source).ifEmpty { "your cloud" }}."
                )
            },
            confirmButton = {
                TextButton({
                    deleting = null
                    run("Deleting…") { backend.delete(e); reindex(); refresh++; SmartWorker.kick(ctx) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StorageCard(stats: List<LocalIndex.SourceStat>) {
    val total = stats.sumOf { it.bytes }
    val files = stats.sumOf { it.files }
    val colors = mapOf("tg-media" to Color.White, "tg-docs" to Color(0xFFFDE68A), "gh" to Color(0xFFA7F3D0))
    // The total counts up and the bar grows when the card appears or the numbers change.
    val shownBytes by animateFloatAsState(total.toFloat(), tween(1200), label = "bytes")
    val grow by animateFloatAsState(if (total > 0) 1f else 0f, tween(1400, delayMillis = 200), label = "bar")
    val drift = androidx.compose.animation.core.rememberInfiniteTransition(label = "drift")
    val shift by drift.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(tween(6000), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "shift",
    )
    val gradient = androidx.compose.ui.graphics.Brush.linearGradient(
        listOf(Color(0xFF4F46E5), Color(0xFF6366F1), Color(0xFF0EA5E9)),
        start = androidx.compose.ui.geometry.Offset(shift * 600f, 0f),
        end = androidx.compose.ui.geometry.Offset(900f + shift * 600f, 700f),
    )
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(gradient).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Cloud, null, tint = Color.White)
            Spacer(Modifier.width(8.dp))
            Text("Your cloud", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        Text(formatSize(shownBytes.toLong()), color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text(
            "$files file${if (files == 1) "" else "s"} · Telegram storage is free, up to 2 GB per file",
            color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall,
        )
        Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
            Row(Modifier.fillMaxWidth(grow.coerceIn(0.001f, 1f)).height(8.dp).clip(CircleShape)) {
                stats.filter { it.bytes > 0 }.forEach { s ->
                    Box(Modifier.weight(s.bytes.toFloat()).fillMaxSize().background(colors[s.source] ?: Color.White))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            stats.sortedByDescending { it.bytes }.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(colors[s.source] ?: Color.White))
                    Spacer(Modifier.width(6.dp))
                    Text("${sourceLabel(s.source)} ${formatSize(s.bytes)}", color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun BackupCard(store: SecureStore, onOpen: () -> Unit) {
    val on = SyncPrefs.galleryOn(store)
    val folders = SyncPrefs.folders(store).size
    val status = when {
        !on && folders == 0 -> "Off. Tap to back up photos and folders automatically"
        else -> listOfNotNull(
            if (on) "Photos on" else null,
            if (folders > 0) "$folders folder${if (folders > 1) "s" else ""}" else null,
            if (SyncPrefs.wifiOnly(store)) "Wi‑Fi only" else null,
        ).joinToString(" · ")
    }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HeroIcon(Icons.Rounded.CloudSync, MaterialTheme.colorScheme.primary, 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Backup & sync", style = MaterialTheme.typography.titleSmall)
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CategoryRow(selected: Category?, onSelect: (Category) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Category.entries.forEach { c ->
            FilterChip(
                selected = selected == c,
                onClick = { onSelect(c) },
                label = { Text(c.label) },
                leadingIcon = { Icon(c.icon, null, Modifier.size(FilterChipDefaults.IconSize)) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(e: Entry, showPath: Boolean, onClick: () -> Unit, onMore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onMore)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindTile(e, 46.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = when {
                e.isDir -> if (showPath) "/${e.path}" else "Folder"
                else -> listOfNotNull(
                    formatSize(e.size),
                    sourceLabel(e.source).ifEmpty { null },
                    if (showPath) "/" + e.path.substringBeforeLast('/', "") else null,
                ).joinToString(" · ")
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onMore) { Icon(Icons.Rounded.MoreVert, "More", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileTile(e: Entry, onClick: () -> Unit, onMore: () -> Unit) {
    Column(
        Modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .combinedClickable(onClick = onClick, onLongClick = onMore).padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val kind = Kind.of(e)
            val thumb = rememberThumb(e)
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(kind.color.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) {
                    androidx.compose.foundation.Image(thumb, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                } else {
                    Icon(kind.icon, null, tint = kind.color, modifier = Modifier.size(44.dp))
                }
            }
        }
        Text(
            e.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
        )
        Text(
            if (e.isDir) "Folder" else formatSize(e.size),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun EmptyState(searching: Boolean, text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HeroIcon(if (searching) Icons.Rounded.SearchOff else Icons.Rounded.CloudUpload, MaterialTheme.colorScheme.primary, 88.dp)
        Text(text, style = MaterialTheme.typography.titleMedium)
        if (!searching) Text("Tap New to upload files, take a photo or make a folder", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SheetAction(icon: ImageVector, title: String, subtitle: String?, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(20.dp))
        Column {
            Text(title, color = color, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun TransferBar(uploads: List<Telegram.Transfer>) {
    val done = uploads.sumOf { it.done }
    val total = uploads.sumOf { it.total }.coerceAtLeast(1)
    Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CloudUpload, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Uploading ${uploads.size} file${if (uploads.size > 1) "s" else ""} · ${formatSize(done)} of ${formatSize(total)}",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        }
    }
}
