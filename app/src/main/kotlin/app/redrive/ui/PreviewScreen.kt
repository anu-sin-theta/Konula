package app.redrive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaPlayer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.redrive.storage.Entry
import app.redrive.storage.StorageBackend
import app.redrive.telegram.Telegram
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** In-app viewer: photos (pinch/double-tap zoom), video, audio, PDF pages, text/code. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(entry: Entry, backend: StorageBackend, onBack: () -> Unit, onSave: (Entry) -> Unit) {
    val ctx = LocalContext.current
    var file by remember(entry.id) { mutableStateOf<File?>(null) }
    var error by remember(entry.id) { mutableStateOf<String?>(null) }
    val transfers by Telegram.transfers.collectAsState()
    val kind = Kind.of(entry)
    val dark = kind == Kind.Image || kind == Kind.Video

    // Who's in it and what it says, from the smart index (filled in by the overnight deep pass).
    val smartIndex = remember { app.redrive.smart.SmartIndex(ctx) }
    var people by remember(entry.id) { mutableStateOf<List<Pair<app.redrive.smart.SmartIndex.FaceRow, app.redrive.smart.SmartIndex.Person?>>>(emptyList()) }
    var text by remember(entry.id) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var showText by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<app.redrive.smart.SmartIndex.Person?>(null) }
    LaunchedEffect(entry.id, reload) {
        withContext(Dispatchers.IO) {
            val key = app.redrive.smart.SmartIndex.keyOf(entry)
            // Only faces that belong to a group can be named; low-quality "unsure" faces stay out of sight.
            people = smartIndex.facesOf(key).filter { it.person != null }.map { f -> f to f.person?.let { smartIndex.person(it) } }
                .distinctBy { it.second?.id ?: it.first.id }
            text = smartIndex.get(key)?.ocr
        }
    }

    LaunchedEffect(entry.id) {
        try {
            file = FileActions.fetch(ctx, backend, entry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn't download this file"
        }
    }
    BackHandler(onBack = onBack)

    val onBar = if (dark) Color.White else MaterialTheme.colorScheme.onSurface
    Scaffold(
        containerColor = if (dark) Color.Black else MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (dark) Color.Black else MaterialTheme.colorScheme.surface,
                    titleContentColor = onBar, navigationIconContentColor = onBar, actionIconContentColor = onBar,
                ),
                title = {
                    Column {
                        Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text(
                            listOf(formatSize(entry.size), sourceLabel(entry.source)).filter { it.isNotEmpty() }.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = onBar.copy(alpha = 0.7f),
                        )
                    }
                },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                actions = {
                    file?.let { f ->
                        IconButton({ FileActions.share(ctx, f) }) { Icon(Icons.Rounded.Share, "Share") }
                        IconButton({ runCatching { FileActions.open(ctx, f) }.onFailure { error = it.message } }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open with")
                        }
                    }
                    IconButton({ onSave(entry) }) { Icon(Icons.Rounded.Download, "Save to phone") }
                },
            )
        },
        bottomBar = {
            if (people.isNotEmpty() || !text.isNullOrBlank()) {
                androidx.compose.material3.Surface(color = if (dark) Color.Black else MaterialTheme.colorScheme.surface) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (people.isNotEmpty()) {
                            Text("In this photo", style = MaterialTheme.typography.labelMedium, color = onBar.copy(alpha = 0.7f))
                            people.forEach { (face, person) ->
                                Row(
                                    Modifier.clip(androidx.compose.foundation.shape.CircleShape)
                                        .background(onBar.copy(alpha = 0.10f))
                                        .clickable { person?.let { naming = it } }
                                        .padding(start = 3.dp, end = 12.dp, top = 3.dp, bottom = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FaceAvatar(face.crop, 28.dp)
                                    Spacer(Modifier.size(8.dp))
                                    Text(person?.name ?: "Who's this?", color = if (person?.name == null) app.redrive.ui.theme.Accent else onBar, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                        if (!text.isNullOrBlank()) {
                            androidx.compose.material3.AssistChip(
                                onClick = { showText = true },
                                label = { Text("Text", color = onBar) },
                                leadingIcon = { Icon(androidx.compose.material.icons.Icons.Rounded.TextFields, null, tint = onBar) },
                            )
                        }
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
            val f = file
            when {
                error != null -> Message(Icons.Rounded.ErrorOutline, error!!, onBar)
                f == null -> {
                    val fileId = entry.ref?.split(":")?.getOrNull(2)?.toIntOrNull()
                    val t = fileId?.let { transfers[it] }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (t != null && t.total > 0) CircularProgressIndicator(progress = { t.done.toFloat() / t.total })
                        else CircularProgressIndicator()
                        Text(
                            if (t != null && t.total > 0) "Downloading ${formatSize(t.done)} of ${formatSize(t.total)}" else "Downloading…",
                            color = onBar,
                        )
                    }
                }
                kind == Kind.Image -> ZoomableImage(f)
                kind == Kind.Video -> VideoPlayer(f)
                kind == Kind.Audio -> AudioPlayer(f, entry)
                kind == Kind.Pdf -> PdfPages(f)
                kind == Kind.Text || kind == Kind.Code -> TextPreview(f)
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    KindTile(entry, 96.dp, corner = 28.dp)
                    Text("No built-in preview for this type", color = onBar)
                    Button({ runCatching { FileActions.open(ctx, f) }.onFailure { error = it.message } }) { Text("Open with another app") }
                }
            }
        }
    }

    naming?.let { p ->
        NamePersonDialog(p.name, onSave = { n -> smartIndex.renamePerson(p.id, n); naming = null; reload++ }, onDismiss = { naming = null })
    }
    if (showText) {
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        androidx.compose.material3.ModalBottomSheet(onDismissRequest = { showText = false }) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Text in this file", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(text ?: "")) }) { Text("Copy") }
                }
                SelectionContainer(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(text ?: "", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Message(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, color: Color) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(48.dp))
        Text(text, color = color)
    }
}

private fun decodeForScreen(f: File, max: Int = 2048): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= max) sample *= 2
    val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val degrees = runCatching {
        when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    }.getOrDefault(0f)
    return if (degrees == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
}

@Composable
private fun ZoomableImage(f: File) {
    var bmp by remember(f) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(f) { mutableStateOf(false) }
    LaunchedEffect(f) {
        val b = withContext(Dispatchers.IO) { runCatching { decodeForScreen(f) }.getOrNull() }
        if (b == null) failed = true else bmp = b.asImageBitmap()
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val b = bmp
    when {
        failed -> Message(Icons.Rounded.ErrorOutline, "This image format can't be shown here", Color.White)
        b == null -> CircularProgressIndicator()
        else -> Image(
            b, null,
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                    })
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                }
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun VideoPlayer(f: File) {
    AndroidView(
        factory = { c ->
            VideoView(c).apply {
                setVideoURI(Uri.fromFile(f))
                setMediaController(MediaController(c).also { it.setAnchorView(this) })
                setOnPreparedListener { start() }
            }
        },
        onRelease = { it.stopPlayback() },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun AudioPlayer(f: File, entry: Entry) {
    val player = remember(f) { runCatching { MediaPlayer().apply { setDataSource(f.path); prepare() } }.getOrNull() }
    DisposableEffect(player) { onDispose { player?.release() } }
    if (player == null) { Message(Icons.Rounded.ErrorOutline, "This audio format can't be played here", MaterialTheme.colorScheme.onSurface); return }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableIntStateOf(0) }
    val duration = player.duration.coerceAtLeast(1)
    LaunchedEffect(player) { player.setOnCompletionListener { playing = false; pos = 0 } }
    LaunchedEffect(playing) { while (playing) { pos = player.currentPosition; delay(250) } }
    fun clock(ms: Int) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        KindTile(entry, 160.dp, corner = 40.dp)
        Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Slider(
            value = pos.toFloat() / duration,
            onValueChange = { pos = (it * duration).toInt(); player.seekTo(pos) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth()) {
            Text(clock(pos), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text(clock(duration), style = MaterialTheme.typography.labelSmall)
        }
        FilledIconButton(
            { if (playing) player.pause() else player.start(); playing = !playing },
            modifier = Modifier.size(72.dp),
        ) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(40.dp)) }
    }
}

@Composable
private fun PdfPages(f: File) {
    val doc = remember(f) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd to PdfRenderer(pfd)
        }.getOrNull()
    }
    val lock = remember { Mutex() }
    DisposableEffect(doc) { onDispose { doc?.let { runCatching { it.second.close(); it.first.close() } } } }
    if (doc == null) { Message(Icons.Rounded.ErrorOutline, "This PDF can't be shown here (it may be password protected)", MaterialTheme.colorScheme.onSurface); return }
    val renderer = doc.second
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        val widthPx = constraints.maxWidth.coerceAtMost(1440)
        LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(renderer.pageCount) { i ->
                var page by remember { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(i) {
                    page = withContext(Dispatchers.IO) {
                        lock.withLock {
                            val p = renderer.openPage(i)
                            try {
                                val h = (widthPx * p.height / p.width.toFloat()).toInt()
                                Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888).also {
                                    it.eraseColor(android.graphics.Color.WHITE)
                                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }.asImageBitmap()
                            } finally {
                                p.close()
                            }
                        }
                    }
                }
                val pg = page
                if (pg != null) Image(pg, "Page ${i + 1}", Modifier.fillMaxWidth().aspectRatio(pg.width.toFloat() / pg.height))
                else Box(Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White))
            }
        }
    }
}

@Composable
private fun TextPreview(f: File) {
    val limit = 256 * 1024
    val text = remember(f) {
        runCatching {
            val bytes = f.inputStream().use { it.readNBytesCompat(limit) }
            String(bytes) + if (f.length() > limit) "\n\n… (showing the first 256 KB)" else ""
        }.getOrDefault("Couldn't read this file")
    }
    SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
        Text(text, Modifier.padding(16.dp), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val buf = ByteArray(n)
    var read = 0
    while (read < n) {
        val r = read(buf, read, n - read)
        if (r < 0) break
        read += r
    }
    return buf.copyOf(read)
}

