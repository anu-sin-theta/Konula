package app.redrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.redrive.smart.SmartIndex
import app.redrive.smart.SmartModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One line telling where smart search stands: downloading, learning N of M photos, or ready. */
@Composable
fun SmartStatus(index: SmartIndex, extra: String? = null) {
    val ctx = LocalContext.current
    val download by SmartModel.download.collectAsState()
    var counts by remember { mutableStateOf(SmartIndex.Counts(0, 0)) }
    var ready by remember { mutableStateOf(SmartModel.ready(ctx)) }
    LaunchedEffect(Unit) {
        while (true) {
            counts = withContext(Dispatchers.IO) { index.counts(SmartModel.stamp(ctx)) }
            ready = SmartModel.ready(ctx)
            delay(3000)
        }
    }
    val text = when {
        extra != null -> extra
        download != null -> "Getting smart search ready · ${(download!!.done * 100 / download!!.total)}%"
        !ready -> "Smart search needs a one-time model download (${formatSize(SmartModel.spec(ctx).size)})"
        counts.understood < counts.media -> "Smart search · learning your photos ${counts.understood} of ${counts.media}"
        else -> "Smart search · try “sunset”, “food”, “mumbai 2026”"
    }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}
