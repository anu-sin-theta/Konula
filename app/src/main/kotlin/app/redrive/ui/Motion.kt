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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.redrive.ui.theme.BrandGradient
import kotlinx.coroutines.delay

/** Rises and fades in once, [delayMs] after first composition: used to stagger the home screen. */
@Composable
fun Modifier.appear(delayMs: Int): Modifier {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        a.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow))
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
                    Box(Modifier.fillMaxWidth().height(112.dp).background(BrandGradient), contentAlignment = Alignment.Center) {
                        PulsingIcon(icon, Color.White, 52.dp)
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
    "Search “mumbai 2024”",
    "Search “beach last year”",
    "Search files and folders",
)

/** The home screen's dedicated search bar; the hint rotates through things smart search understands. */
@Composable
fun SearchPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2600); i = (i + 1) % HINTS.size } }
    Row(
        modifier.fillMaxWidth().height(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        AnimatedContent(
            targetState = HINTS[i],
            transitionSpec = {
                (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut())
            },
            modifier = Modifier.weight(1f),
            label = "hint",
        ) { hint ->
            Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Box(Modifier.size(32.dp).clip(CircleShape).background(BrandGradient), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.AutoAwesome, "Smart search", tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}
