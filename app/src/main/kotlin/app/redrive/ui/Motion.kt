package app.redrive.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.redrive.ui.theme.BrandGradient
import kotlinx.coroutines.delay

/** Rises and fades in once, [delayMs] after first composition: used to stagger the home screen. */
@Composable
fun Modifier.appear(delayMs: Int, animate: Boolean = true): Modifier {
    if (!animate) return this
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        a.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
    }
    return this.graphicsLayer {
        alpha = a.value
        translationY = (1f - a.value) * 48.dp.toPx()
        scaleX = 0.96f + 0.04f * a.value
        scaleY = 0.96f + 0.04f * a.value
    }
}

/** A gently breathing, tilting icon for hero spots (popup header, empty states). */
@Composable
fun PulsingIcon(icon: ImageVector, tint: Color, size: androidx.compose.ui.unit.Dp) {
    val t = rememberInfiniteTransition(label = "pulse")
    val scale by t.animateFloat(0.9f, 1.12f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "s")
    val tilt by t.animateFloat(-10f, 10f, infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "r")
    Icon(icon, null, tint = tint, modifier = Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale; rotationZ = tilt })
}

/** A dialog that pops in (spring scale + fade) with a gradient header holding a pulsing icon. */
@Composable
fun PopDialog(icon: ImageVector, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val shown = remember { MutableTransitionState(false) }.apply { targetState = true }
        AnimatedVisibility(
            visibleState = shown,
            enter = fadeIn(tween(180)) + scaleIn(spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.78f),
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                Column {
                    Box(Modifier.fillMaxWidth().height(112.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        PulsingIcon(icon, app.redrive.ui.theme.Accent, 52.dp)
                    }
                    Column(Modifier.padding(24.dp)) { content() }
                }
            }
        }
    }
}

private val HINTS = listOf(
    "Search “sunset”",
    "Search “food”",
    "Search “mumbai 2026”",
    "Search “beach last year”",
    "Search files and folders",
)

/**
 * The app's one search bar. Idle it shows rotating hints of what smart search understands; tap it
 * and you type right there (no second bar). Back arrow closes, ✕ clears.
 */
@Composable
fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    active: Boolean,
    onActivate: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2600); i = (i + 1) % HINTS.size } }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(active) { if (active) { delay(60); runCatching { focus.requestFocus() } } else focusManager.clearFocus() }
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .let { if (!active) it.clickable(onClick = onActivate) else it }
            .padding(start = 6.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.IconButton({ if (active) onClose() else onActivate() }) {
            Icon(
                if (active) androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Search,
                if (active) "Close search" else "Search", tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (active) {
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
            if (query.isEmpty()) {
                AnimatedContent(
                    targetState = HINTS[i],
                    transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) },
                    label = "hint",
                ) { hint ->
                    Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        if (active && query.isNotEmpty()) {
            androidx.compose.material3.IconButton({ onQuery("") }) {
                Icon(androidx.compose.material.icons.Icons.Rounded.Close, "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Box(Modifier.size(32.dp).clip(CircleShape).background(BrandGradient), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, "Smart search", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** A light sweep across a placeholder; drawn in the draw phase so it never recomposes. */
@Composable
fun Modifier.shimmer(): Modifier {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x = t.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300, easing = androidx.compose.animation.core.LinearEasing)), label = "x")
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    val glow = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    return this.drawBehind {
        val w = size.width
        drawRect(base)
        drawRect(
            androidx.compose.ui.graphics.Brush.linearGradient(
                listOf(Color.Transparent, glow, Color.Transparent),
                start = androidx.compose.ui.geometry.Offset(x.value * w - w * 0.5f, 0f),
                end = androidx.compose.ui.geometry.Offset(x.value * w + w * 0.5f, size.height),
            )
        )
    }
}

/** "✨ Searching by meaning…" with a breathing sparkle and walking dots. */
@Composable
fun ThinkingRow(text: String) {
    val t = rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(0f, 3f, infiniteRepeatable(tween(1200, easing = androidx.compose.animation.core.LinearEasing)), label = "p")
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulsingIcon(Icons.Rounded.AutoAwesome, MaterialTheme.colorScheme.primary, 22.dp)
        Spacer(Modifier.width(10.dp))
        Text(text + ".".repeat(phase.toInt() + 1), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** Placeholder tile/row shown while smart search ranks results. */
@Composable
fun SkeletonItem(grid: Boolean) {
    if (grid) {
        Column(Modifier.clip(MaterialTheme.shapes.medium).padding(6.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).shimmer())
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.7f).height(10.dp).clip(CircleShape).shimmer())
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).shimmer())
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Box(Modifier.fillMaxWidth(0.6f).height(12.dp).clip(CircleShape).shimmer())
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(0.35f).height(10.dp).clip(CircleShape).shimmer())
            }
        }
    }
}
