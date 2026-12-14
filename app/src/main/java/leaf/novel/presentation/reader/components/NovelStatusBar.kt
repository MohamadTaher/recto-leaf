package leaf.novel.presentation.reader.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import leaf.novel.ui.reader.NovelStatusLine
import leaf.novel.ui.reader.setting.NovelReaderColors
import leaf.novel.ui.reader.setting.NovelStatusItem
import leaf.novel.ui.reader.setting.NovelStatusPlacement
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * How tall the bar is, so the page above it can reserve the space.
 *
 * It is a constant rather than a measurement because the bar is one line of a fixed text style, and
 * a measured height would cost a frame of the last line sitting underneath it on every chapter.
 */
val NovelStatusBarHeight = 22.dp

/**
 * The strip at the foot of the page: battery, clock, where you are in the chapter and in the book.
 *
 * Which of those it shows and in which of its three sections is a placement per item rather than a
 * fixed layout — see [NovelStatusItem]. A section with nothing placed in it renders empty and stays
 * tappable, so the bindings are where the reader left them whatever the bar is showing.
 *
 * It takes the page's own colours rather than the app theme's, so a permanent strip does not sit
 * dark on a white page whenever the app is in dark mode, and a fork theme moves the two together.
 */
@Composable
fun NovelStatusBar(
    placements: Map<NovelStatusItem, NovelStatusPlacement>,
    chapterName: String,
    chapterNumber: Int,
    chapterCount: Int,
    chapterPercent: Int,
    /** The fill, as exactly as the page measures it; read while drawing, so a scroll never recomposes. */
    chapterFraction: () -> Float,
    screens: NovelStatusLine.Screens,
    minutesRemaining: Int,
    colors: NovelReaderColors,
    onTap: (NovelStatusPlacement) -> Unit,
    onLongTap: (NovelStatusPlacement) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Only the two that cost a broadcast receiver are read conditionally. The rest are values the
    // screen already holds, so formatting one that turns out to be unplaced costs nothing.
    val battery = if (placements[NovelStatusItem.BATTERY] != NovelStatusPlacement.OFF) batteryPercent() else null
    val clock = if (placements[NovelStatusItem.CLOCK] != NovelStatusPlacement.OFF) clockText() else null

    val texts = mapOf(
        NovelStatusItem.BATTERY to battery?.let { "$it%" },
        NovelStatusItem.CLOCK to clock,
        NovelStatusItem.REMAINING_TIME to stringResource(MR.strings.leaf_novel_reader_minutes_left, minutesRemaining),
        // The bar has little room, and "Chapter" in front of the number says nothing it does not.
        NovelStatusItem.CHAPTER_NAME to chapterName.replace(CHAPTER_PREFIX, ""),
        NovelStatusItem.POSITION_IN_CHAPTER to "(${screens.current}/${screens.total})",
        NovelStatusItem.CHAPTER_NUMBER to "$chapterNumber/$chapterCount",
        NovelStatusItem.CHAPTER_PERCENT to "$chapterPercent%",
        NovelStatusItem.BOOK_PERCENT to
            "${NovelStatusLine.bookPercent(chapterNumber - 1, chapterCount, chapterPercent)}%",
    )

    val foreground = Color(colors.foreground)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(colors.background))
            .navigationBarsPadding(),
    ) {
        ChapterProgress(fraction = chapterFraction, chapter = chapterNumber, color = foreground)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(NovelStatusBarHeight - PROGRESS_HEIGHT)
                .padding(horizontal = MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NovelStatusBarSection(
                text = sectionText(NovelStatusPlacement.LEFT, placements, texts),
                placement = NovelStatusPlacement.LEFT,
                weight = SIDE_WEIGHT,
                arrangement = Arrangement.Start,
                color = foreground.copy(alpha = CONTENT_ALPHA),
                onTap = onTap,
                onLongTap = onLongTap,
            )
            NovelStatusBarSection(
                text = sectionText(NovelStatusPlacement.MIDDLE, placements, texts),
                placement = NovelStatusPlacement.MIDDLE,
                weight = MIDDLE_WEIGHT,
                arrangement = Arrangement.Center,
                color = foreground.copy(alpha = CONTENT_ALPHA),
                onTap = onTap,
                onLongTap = onLongTap,
            )
            NovelStatusBarSection(
                text = sectionText(NovelStatusPlacement.RIGHT, placements, texts),
                placement = NovelStatusPlacement.RIGHT,
                weight = SIDE_WEIGHT,
                arrangement = Arrangement.End,
                color = foreground.copy(alpha = CONTENT_ALPHA),
                onTap = onTap,
                onLongTap = onLongTap,
            )
        }
    }
}

/**
 * The edge between the page and the bar, filled as far as the reader has got through the chapter.
 *
 * Both the track and the fill are the page's text colour, so it is ink on every theme rather than
 * an accent that suits one page and vanishes on another. While the page scrolls the fill sits
 * exactly where the page is, however fast it goes; only a jump — a page turn, a seek — glides, so
 * it reads as filling rather than stepping. A new chapter starts its fill from where it is while
 * the last chapter's full one fades out, rather than draining back across the screen. Everything
 * moves in the draw phase, so none of it recomposes the bar.
 */
@Composable
private fun ChapterProgress(fraction: () -> Float, chapter: Int, color: Color) {
    val shown = remember { Animatable(fraction().coerceIn(0f, 1f)) }
    val leaving = remember { Animatable(0f) }
    var leavingWidth by remember { mutableFloatStateOf(0f) }
    val currentChapter by rememberUpdatedState(chapter)
    val currentFraction by rememberUpdatedState(fraction)
    val scope = rememberCoroutineScope()

    LaunchedEffect(shown) {
        var drawnChapter = currentChapter
        var lastMove = 0L
        snapshotFlow { currentChapter to currentFraction().coerceIn(0f, 1f) }
            .collectLatest { (chapter, target) ->
                val now = SystemClock.uptimeMillis()
                // A scroll reports every frame, a page turn or a seek once: only a lone move glides.
                // Judged by size alone, a fling through a short chapter would glide, and trail it.
                val scrolling = now - lastMove < SCROLL_GAP_MS
                lastMove = now
                when {
                    chapter != drawnChapter -> {
                        drawnChapter = chapter
                        leavingWidth = shown.value
                        shown.snapTo(target)
                        scope.launch {
                            leaving.snapTo(1f)
                            leaving.animateTo(0f, tween(CHAPTER_FADE_MS))
                        }
                    }
                    !scrolling && abs(target - shown.value) > JUMP ->
                        shown.animateTo(target, spring(stiffness = Spring.StiffnessMediumLow))
                    else -> shown.snapTo(target)
                }
            }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(PROGRESS_HEIGHT)
            .drawBehind {
                drawRect(color.copy(alpha = TRACK_ALPHA))
                fun fill(fraction: Float, alpha: Float) {
                    val filled = size.width * fraction.coerceIn(0f, 1f)
                    if (filled <= 0f || alpha <= 0f) return
                    val start = if (layoutDirection == LayoutDirection.Rtl) size.width - filled else 0f
                    drawRect(
                        color = color.copy(alpha = CONTENT_ALPHA * alpha),
                        topLeft = Offset(start, 0f),
                        size = Size(filled, size.height),
                    )
                }
                fill(leavingWidth, leaving.value)
                fill(shown.value, 1f)
            },
    )
}

/**
 * One section, which claims its own presses.
 *
 * The click modifier is what stops a tap on the bar also reaching the page's tap grid underneath —
 * the page is padded out from under the bar as well, so the two agree rather than one relying on
 * the other.
 */
@Composable
private fun RowScope.NovelStatusBarSection(
    text: String,
    placement: NovelStatusPlacement,
    weight: Float,
    arrangement: Arrangement.Horizontal,
    color: Color,
    onTap: (NovelStatusPlacement) -> Unit,
    onLongTap: (NovelStatusPlacement) -> Unit,
) {
    Row(
        modifier = Modifier
            .weight(weight)
            .fillMaxHeight()
            .combinedClickable(
                onLongClick = { onLongTap(placement) },
                onClick = { onTap(placement) },
            ),
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Scrolls when it does not fit, the way the comments sheet shows the chapter title.
            modifier = Modifier.basicMarquee(repeatDelayMillis = 2_000),
        )
    }
}

/** Everything placed in one section, in the order [NovelStatusItem] declares. */
private fun sectionText(
    placement: NovelStatusPlacement,
    placements: Map<NovelStatusItem, NovelStatusPlacement>,
    texts: Map<NovelStatusItem, String?>,
): String = NovelStatusItem.entries
    .filter { placements[it] == placement }
    .mapNotNull { texts[it]?.takeIf(String::isNotBlank) }
    .joinToString(" ")

/**
 * The charge level, from the sticky battery broadcast.
 *
 * Sticky is why the bar is never blank on its first frame: registering delivers the last value the
 * system sent rather than waiting for the next change. No permission is involved.
 */
@Composable
private fun batteryPercent(): Int {
    val context = LocalContext.current
    var percent by remember { mutableIntStateOf(0) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) percent = level * 100 / scale
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    return percent
}

/**
 * The time of day, in whichever of the two formats the phone is set to.
 *
 * Driven by the minute tick the system already broadcasts rather than a timer of our own, so the
 * bar changes at the same moment the system clock does and costs nothing in between.
 */
@Composable
private fun clockText(): String {
    val context = LocalContext.current
    val formatter = remember(context) {
        val pattern = if (DateFormat.is24HourFormat(context)) HOUR_24_PATTERN else HOUR_12_PATTERN
        DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
    }
    var text by remember(formatter) { mutableStateOf(LocalTime.now().format(formatter)) }

    DisposableEffect(context, formatter) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                text = LocalTime.now().format(formatter)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_TIME_TICK),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    return text
}

/** Thick enough to read as a fill at a glance, thin enough to still be the bar's edge. */
private val PROGRESS_HEIGHT = 2.dp

private val CHAPTER_PREFIX = Regex("""^\s*(chapter|ch\.?)\s*(?=\d)""", RegexOption.IGNORE_CASE)

/** A move bigger than this is a jump the fill glides over; anything smaller is the page scrolling. */
private const val JUMP = 0.02f

/** Moves closer together than this are one scroll, which the fill follows exactly. */
private const val SCROLL_GAP_MS = 120L

private const val CHAPTER_FADE_MS = 450

/** Legible without competing with the page: the bar is furniture, not text. The fill shares it. */
private const val CONTENT_ALPHA = 0.6f

/** Enough to separate the bar from the last line of text without reading as a rule. */
private const val TRACK_ALPHA = 0.12f

/**
 * The middle gets half the bar because it carries the chapter name, which is the only item long
 * enough to need the room. The sections stay fixed fractions either way, so a section is where the
 * reader last saw it however little is placed in it.
 */
private const val SIDE_WEIGHT = 1f
private const val MIDDLE_WEIGHT = 2f

private const val HOUR_24_PATTERN = "HH:mm"
private const val HOUR_12_PATTERN = "h:mm a"
