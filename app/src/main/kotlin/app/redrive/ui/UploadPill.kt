package app.redrive.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.redrive.smart.SmartModel
import app.redrive.sync.ActivityNotifier
import app.redrive.sync.UploadProgress
import app.redrive.telegram.Telegram

/**
 * Corner pill for everything in flight: "↑ 2/20 · 10%  80 MB of 700 MB" and "✨ Understanding 3/40"
 * (plus the one-time model download). Tap for a per-batch breakdown.
 */
@Composable
fun UploadPill(modifier: Modifier = Modifier) {
    // Re-read the combined status whenever any source changes.
    val batches by UploadProgress.batches.collectAsState()
    val transfers by Telegram.transfers.collectAsState()
    val model by SmartModel.download.collectAsState()
    val s = remember(batches, transfers, model) { ActivityNotifier.status() }
    val fraction by animateFloatAsState(s.fraction, tween(400), label = "activity")
    var expanded by remember { mutableStateOf(false) }

    AnimatedVisibility(
        visible = s.active,
        enter = slideInHorizontally { -it } + fadeIn(),
        exit = slideOutHorizontally { -it } + fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            tonalElevation = 6.dp,
            shadowElevation = 8.dp,
            modifier = Modifier.clickable { expanded = !expanded }.animateContentSize(),
        ) {
            Row(Modifier.padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val icon = when {
                    s.uploading -> Icons.Rounded.ArrowUpward
                    s.understanding -> Icons.Rounded.AutoAwesome
                    else -> Icons.Rounded.Download
                }
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(40.dp), strokeWidth = 4.dp)
                    Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    // The ring already carries the icon (arrow, sparkle or download), so the lines are text only.
                    if (s.uploading) {
                        Line("${(s.upDone + 1).coerceAtMost(s.upTotal)}/${s.upTotal} · ${(s.bytesDone * 100 / s.bytesTotal.coerceAtLeast(1))}%")
                        Text(
                            "${formatSize(s.bytesDone)} of ${formatSize(s.bytesTotal)}",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (s.understanding) Line("Understanding ${s.thinkDone}/${s.thinkTotal}")
                    if (s.downloading) Line("Smart search ${(s.modelDone * 100 / s.modelTotal)}%")
                    if (expanded) {
                        batches.values.forEach { b ->
                            Text(
                                if (b.kind == UploadProgress.Kind.Upload) "${b.label}: ${b.done}/${b.total} · ${formatSize(b.doneBytes)} of ${formatSize(b.totalBytes)}"
                                else "${b.label}: ${b.done}/${b.total}",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall)
}
