package app.redrive.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.redrive.smart.SmartIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Round face avatar from a stored 96px crop. */
@Composable
fun FaceAvatar(crop: ByteArray?, size: androidx.compose.ui.unit.Dp) {
    val bmp = remember(crop) { crop?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.Face, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ask a name for a person (also used from the photo preview). */
@Composable
fun NamePersonDialog(current: String?, onSave: (String?) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(current ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Edit, null) },
        title = { Text(if (current == null) "Who is this?" else "Rename") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Name, e.g. Mom") }) },
        confirmButton = { TextButton({ onSave(name.trim().ifBlank { null }) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/**
 * Everyone reDrive has found in your photos, grouped by face. Name a group once ("Mom") and search
 * understands it everywhere. Merge two groups that are the same person; hide ones you don't care about.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleScreen(index: SmartIndex, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var all by remember { mutableStateOf<List<SmartIndex.Person>>(emptyList()) }
    var showSmall by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    // One-photo groups are usually people in the background; keep them out of the way unless asked.
    val people = if (showSmall) all else all.filter { it.count >= 2 || it.name != null }
    val hiddenSmall = all.size - all.count { it.count >= 2 || it.name != null }
    var open by remember { mutableStateOf<SmartIndex.Person?>(null) }
    var naming by remember { mutableStateOf<SmartIndex.Person?>(null) }
    var merging by remember { mutableStateOf<SmartIndex.Person?>(null) }
    LaunchedEffect(refresh) { all = withContext(Dispatchers.IO) { index.people() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("People") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        if (all.isEmpty()) {
            Column(Modifier.padding(pad).fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                HeroIcon(Icons.Rounded.Face, MaterialTheme.colorScheme.onSurfaceVariant, 88.dp)
                Spacer(Modifier.size(16.dp))
                Text("No faces yet", style = MaterialTheme.typography.titleMedium)
                Text(
                    "reDrive looks for faces in your photos on this phone, mostly overnight while charging. Settings → Index now starts it right away.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(96.dp),
                modifier = Modifier.padding(pad),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Tap someone to see their photos or give them a name. Names work in search: “mom beach 2026”.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (hiddenSmall > 0 || showSmall) {
                            TextButton({ showSmall = !showSmall }) {
                                Text(if (showSmall) "Hide groups with one photo" else "Show $hiddenSmall more with one photo")
                            }
                        }
                    }
                }
                items(people, key = { it.id }) { p ->
                    Column(
                        Modifier.clip(MaterialTheme.shapes.medium).clickable { open = p }.padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        FaceAvatar(p.cover, 84.dp)
                        Spacer(Modifier.size(6.dp))
                        Text(
                            p.name ?: "Add name", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        Text("${p.count} photo${if (p.count == 1) "" else "s"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    open?.let { p ->
        var photos by remember(p.id) { mutableStateOf<List<SmartIndex.Row>>(emptyList()) }
        LaunchedEffect(p.id) { photos = withContext(Dispatchers.IO) { index.photosOf(p.id) } }
        ModalBottomSheet(onDismissRequest = { open = null }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    FaceAvatar(p.cover, 56.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name ?: "Unnamed", style = MaterialTheme.typography.titleLarge)
                        Text("${p.count} photos", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ naming = p }) { Icon(Icons.Rounded.Edit, "Name") }
                    IconButton({ merging = p }) { Icon(Icons.Rounded.CallMerge, "Same person as…") }
                    IconButton({ index.hidePerson(p.id, true); open = null; refresh++ }) {
                        Icon(Icons.Rounded.VisibilityOff, "Hide")
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(96.dp),
                    modifier = Modifier.heightIn(max = 520.dp).padding(top = 12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(photos, key = { it.key }) { r ->
                        KindTile(r.entry(), 96.dp, Modifier.aspectRatio(1f), corner = 10.dp)
                    }
                }
            }
        }
    }

    naming?.let { p ->
        NamePersonDialog(p.name, onSave = { n ->
            index.renamePerson(p.id, n); naming = null; open = null; refresh++
        }, onDismiss = { naming = null })
    }

    merging?.let { from ->
        AlertDialog(
            onDismissRequest = { merging = null },
            icon = { Icon(Icons.Rounded.CallMerge, null) },
            title = { Text("Same person as…") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(people.filter { it.id != from.id }, key = { it.id }) { other ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                                index.mergePeople(from.id, other.id); merging = null; open = null; refresh++
                            }.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FaceAvatar(other.cover, 40.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(other.name ?: "Unnamed · ${other.count} photos")
                        }
                    }
                }
            },
            confirmButton = { TextButton({ merging = null }) { Text("Cancel") } },
        )
    }
}

