package app.redrive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.redrive.R
import app.redrive.storage.Entry
import app.redrive.telegram.Telegram
import app.redrive.ui.theme.BrandGradient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "svg", "avif")
private val VIDEO = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v")
private val AUDIO = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "amr")
private val ARCHIVE = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")
private val CODE = setOf(
    "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "go", "rs", "sh", "json", "yaml", "yml",
    "toml", "xml", "html", "css", "sql", "gradle", "swift", "dart", "rb", "php",
)
private val TEXT = setOf("txt", "md", "log", "csv", "rtf")
private val DOC = setOf("doc", "docx", "odt", "pages")
private val SHEET = setOf("xls", "xlsx", "ods", "numbers")
private val SLIDES = setOf("ppt", "pptx", "odp", "key")

/** Visual identity per file type: icon + accent colour (tile backgrounds use a tint of it). */
enum class Kind(val icon: ImageVector, val color: Color, val exts: Set<String>) {
    Folder(Icons.Rounded.Folder, Color(0xFFF59E0B), emptySet()),
    Image(Icons.Rounded.Image, Color(0xFF10B981), IMAGE),
    Video(Icons.Rounded.Movie, Color(0xFFEF4444), VIDEO),
    Audio(Icons.Rounded.MusicNote, Color(0xFFEC4899), AUDIO),
    Pdf(Icons.Rounded.PictureAsPdf, Color(0xFFDC2626), setOf("pdf")),
    Archive(Icons.Rounded.FolderZip, Color(0xFF8B5CF6), ARCHIVE),
    Code(Icons.Rounded.Code, Color(0xFF0EA5E9), CODE),
    Text(Icons.Rounded.Description, Color(0xFF64748B), TEXT),
    Doc(Icons.AutoMirrored.Rounded.Article, Color(0xFF2563EB), DOC),
    Sheet(Icons.Rounded.TableChart, Color(0xFF16A34A), SHEET),
    Slides(Icons.Rounded.Slideshow, Color(0xFFEA580C), SLIDES),
    Apk(Icons.Rounded.Android, Color(0xFF84CC16), setOf("apk")),
    Other(Icons.Rounded.InsertDriveFile, Color(0xFF6B7280), emptySet());

    companion object {
        fun of(e: Entry): Kind = if (e.isDir) Folder else of(e.name)
        fun of(name: String): Kind {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.exts } ?: Other
        }
    }
}

/** "Smart collections" shown as chips; they search the whole drive by type. */
enum class Category(val label: String, val icon: ImageVector, val exts: Set<String>) {
    Photos("Photos", Kind.Image.icon, IMAGE),
    Videos("Videos", Kind.Video.icon, VIDEO),
    Music("Music", Kind.Audio.icon, AUDIO),
    Documents("Docs", Icons.AutoMirrored.Rounded.Article, setOf("pdf") + DOC + SHEET + SLIDES + TEXT),
    Archives("Archives", Kind.Archive.icon, ARCHIVE),
    Code("Code", Kind.Code.icon, CODE),
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (v >= 100) "%.0f %s".format(v, units[i]) else "%.1f %s".format(v, units[i])
}

fun sourceLabel(source: String) = when (source) {
    "gh" -> "GitHub"
    "tg-media" -> "Telegram Media"
    "tg-docs" -> "Telegram Docs"
    else -> ""
}

fun mimeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

/** Telegram thumbnails, downloaded once and kept in memory. */
object Thumbs {
    private val cache = LruCache<Int, ImageBitmap>(300)
    fun peek(id: Int): ImageBitmap? = cache.get(id)
    suspend fun load(id: Int): ImageBitmap? {
        cache.get(id)?.let { return it }
        val f = Telegram.callRetry(TdApi.DownloadFile(id, 1, 0, 0, true))
        val bmp: Bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(f.local.path) } ?: return null
        return bmp.asImageBitmap().also { cache.put(id, it) }
    }
}

@Composable
fun rememberThumb(entry: Entry): ImageBitmap? {
    val id = entry.thumb ?: return null
    var bmp by remember(id) { mutableStateOf(Thumbs.peek(id)) }
    LaunchedEffect(id) { if (bmp == null) bmp = runCatching { Thumbs.load(id) }.getOrNull() }
    return bmp
}

/** Rounded tile with the type icon, or the real thumbnail when Telegram has one. */
@Composable
fun KindTile(entry: Entry, size: Dp, modifier: Modifier = Modifier, corner: Dp = 12.dp) {
    val kind = Kind.of(entry)
    val thumb = rememberThumb(entry)
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(kind.color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        if (thumb != null) {
            Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(kind.icon, null, tint = kind.color, modifier = Modifier.size(size * 0.5f))
        }
    }
}

/** The launcher mark on the brand gradient, used in headers. */
@Composable
fun BrandMark(size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(BrandGradient), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(size * 1.6f))
    }
}

/** A coloured circle holding an icon, used as the hero on setup screens. */
@Composable
fun HeroIcon(icon: ImageVector, color: Color, size: Dp = 64.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = color, modifier = Modifier.size(size * 0.5f))
    }
}
