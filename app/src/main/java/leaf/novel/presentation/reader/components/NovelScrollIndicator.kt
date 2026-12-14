package leaf.novel.presentation.reader.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * Where the page is in the chapter being read, at the page's edge while it scrolls.
 *
 * Stands in for the WebView's own bar, which a continuous document sizes by every chapter loaded
 * around this one. The thumb is one screen of the chapter long, as a scroll bar's is, and shows
 * only while the reader scrolls — each change of [scrolls] — then fades as the platform's does.
 */
@Composable
fun NovelScrollIndicator(
    scrolls: () -> Int,
    fraction: () -> Float,
    screens: () -> Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val alpha = remember { Animatable(0f) }
    val currentScrolls by rememberUpdatedState(scrolls)
    LaunchedEffect(alpha) {
        snapshotFlow { currentScrolls() }
            .drop(1)
            .collectLatest {
                alpha.animateTo(1f, tween(FADE_IN_MS))
                delay(SHOWN_MS)
                alpha.animateTo(0f, tween(FADE_OUT_MS))
            }
    }

    Box(
        modifier = modifier
            .width(INDICATOR_WIDTH)
            .drawBehind {
                if (alpha.value <= 0f) return@drawBehind
                val track = size.height - EDGE_GAP.toPx() * 2
                val thumb = (track / screens().coerceAtLeast(1)).coerceIn(MIN_THUMB.toPx(), track)
                val top = EDGE_GAP.toPx() + (track - thumb) * fraction().coerceIn(0f, 1f)
                val width = THUMB_WIDTH.toPx()
                drawRoundRect(
                    color = color.copy(alpha = THUMB_ALPHA * alpha.value),
                    topLeft = Offset(size.width - width - EDGE_GAP.toPx(), top),
                    size = Size(width, thumb),
                    cornerRadius = CornerRadius(width / 2),
                )
            },
    )
}

private val INDICATOR_WIDTH = 8.dp
private val THUMB_WIDTH = 3.dp
private val MIN_THUMB = 32.dp
private val EDGE_GAP = 2.dp

/** Ink, but faint: it says where, not look here. */
private const val THUMB_ALPHA = 0.35f

private const val FADE_IN_MS = 120
private const val SHOWN_MS = 900L
private const val FADE_OUT_MS = 300
