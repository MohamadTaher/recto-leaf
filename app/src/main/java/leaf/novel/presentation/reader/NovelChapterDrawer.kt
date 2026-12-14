package leaf.novel.presentation.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.relativeDateText
import eu.kanade.presentation.manga.components.MangaChapterListItem
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.data.coil.ChapterThumbnailImage
import eu.kanade.tachiyomi.data.download.model.Download
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import leaf.novel.ui.reader.NovelReaderCss
import leaf.novel.ui.reader.setting.NovelReaderColors
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.IconButtonTokens
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import java.text.NumberFormat
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The book's chapters, written over the page between the reader's bars: in the page's own colours,
 * sliding in from its start edge and thinning into the text beside it rather than ending at an edge.
 *
 * The rows are the title page's own, so a chapter reads the same in both places; what they offer
 * there and the reader has no use for — downloading, swiping, selecting — is left off.
 *
 * The list comes from reader state rather than a fresh query, so it is sorted exactly as the
 * previous and next buttons walk it. Re-reading it here would risk the panel and the buttons
 * disagreeing about what comes next.
 */
@Composable
fun NovelChapterDrawer(
    visible: Boolean,
    manga: Manga?,
    chapters: List<Chapter>,
    currentIndex: Int,
    colors: NovelReaderColors,
    onSelectChapter: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    BackHandler(enabled = visible, onBack = onDismissRequest)
    val currentOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val page = Color(colors.background)
    val ink = Color(colors.foreground)

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Deepest beside the panel, so the text there sits well behind the list's read
                    // chapters, and easing off across the page like light falling away from it.
                    .drawBehind {
                        val panel = min(size.width * PANEL_FRACTION, PANEL_MAX_WIDTH.toPx())
                        val near = page.copy(alpha = WASH_NEAR)
                        val far = page.copy(alpha = WASH_FAR)
                        val wash = if (rtl) {
                            Brush.horizontalGradient(listOf(far, near), startX = 0f, endX = size.width - panel)
                        } else {
                            Brush.horizontalGradient(listOf(near, far), startX = panel, endX = size.width)
                        }
                        drawRect(wash)
                    }
                    // A tap closes the list; a swipe, which a tap detector would count as one too, does not.
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                            if ((up.position - down.position).getDistance() < viewConfiguration.touchSlop) {
                                currentOnDismissRequest()
                            }
                        }
                    },
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally { width -> if (rtl) width else -width } + fadeIn(),
            exit = slideOutHorizontally { width -> if (rtl) width else -width } + fadeOut(),
        ) {
            // A long book opens on the chapter being read, with a few before it so it is not on the edge.
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(PANEL_FRACTION)
                    .widthIn(max = PANEL_MAX_WIDTH)
                    // Clear of the status bar when the reader's own bar is not there to be.
                    .windowInsetsPadding(
                        WindowInsets.systemBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start),
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        // No edge: the panel, rows and all, thins into the washed page beside it, so
                        // the list reads as written over the text rather than as a sheet laid on it.
                        .fadingInto(rtl)
                        .background(page),
                ) {
                    Header(chapters.size)
                    // The rows' accents are the theme's; here they take the page's ink, so the
                    // unread dots and the current chapter's tint read as part of the page.
                    MaterialTheme(
                        colorScheme = MaterialTheme.colorScheme.copy(
                            primary = ink,
                            secondary = lerp(page, ink, HIGHLIGHT_INK),
                        ),
                    ) {
                        ChapterList(listState, manga, chapters, currentIndex) { index ->
                            onDismissRequest()
                            // The same path the chapter buttons take, which is what flushes the
                            // position of the chapter being left.
                            onSelectChapter(index)
                        }
                    }
                }
                // Outside the fade, at the panel's edge where a scroll bar belongs, drawn as the
                // page's own indicator is.
                ChapterScrollbar(
                    listState = listState,
                    color = ink,
                    modifier = Modifier.align(Alignment.TopEnd).fillMaxHeight(),
                )
            }
        }
    }
}

/** Only the count: the book's title is already in the reader's bar above. */
@Composable
private fun Header(chapterCount: Int) {
    Text(
        text = pluralStringResource(
            MR.plurals.manga_num_chapters,
            chapterCount,
            NumberFormat.getIntegerInstance().format(chapterCount),
        ),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = MaterialTheme.padding.small)
            .secondaryItemAlpha(),
    )
}

@Composable
private fun ChapterList(
    listState: LazyListState,
    manga: Manga?,
    chapters: List<Chapter>,
    currentIndex: Int,
    onSelect: (Int) -> Unit,
) {
    // As the title page sizes them: the middle of the chapters' own shapes, so one odd picture
    // does not set the rest.
    val thumbnailRatio = remember(chapters) {
        val ratios = chapters.mapNotNull { it.thumbnail?.aspectRatio }.sorted()
        ratios.getOrNull(ratios.size / 2)?.coerceIn(0.5, 2.0)?.toFloat() ?: 1f
    }

    LazyColumn(state = listState, modifier = Modifier.fadingEdges()) {
        itemsIndexed(chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
            Box(modifier = Modifier.withoutDownloadButton()) {
                ChapterRow(manga, chapter, thumbnailRatio, current = index == currentIndex) { onSelect(index) }
            }
        }
    }
}

/**
 * A thin line of ink at the panel's edge, the page's own indicator matched, that shows while the
 * list moves and can be taken hold of to cross a book thousands of chapters long.
 *
 * Only the thumb takes a touch, through a target far larger than the line, so a scroll that starts
 * near the edge still scrolls the list. It shows as the panel opens, to say it is there, and widens
 * under the finger to say it has been caught.
 */
@Composable
private fun ChapterScrollbar(listState: LazyListState, color: Color, modifier: Modifier = Modifier) {
    val alpha = remember { Animatable(1f) }
    var dragging by remember { mutableStateOf(false) }
    // Where the finger has put the thumb, which the list follows a row at a time behind it.
    var dragTop by remember { mutableFloatStateOf(0f) }
    var trackHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val thumb = with(density) { SCROLLBAR_THUMB.toPx() }
    val travel = (trackHeight - thumb).coerceAtLeast(0f)
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress || dragging }
            .collectLatest { moving ->
                if (moving) {
                    alpha.animateTo(1f, tween(SCROLLBAR_FADE_IN_MS))
                } else {
                    delay(SCROLLBAR_SHOWN_MS)
                    alpha.animateTo(0f, tween(SCROLLBAR_FADE_OUT_MS))
                }
            }
    }
    // How far down the list is, from its first row: a list this long scrolls by rows, not pixels.
    fun thumbTop(): Float {
        if (dragging) return dragTop
        val info = listState.layoutInfo
        val last = (info.totalItemsCount - info.visibleItemsInfo.size).coerceAtLeast(1)
        return travel * (listState.firstVisibleItemIndex.toFloat() / last).coerceIn(0f, 1f)
    }
    val shown by remember { derivedStateOf { alpha.value > 0f } }

    Box(
        modifier = modifier
            .width(SCROLLBAR_TOUCH_WIDTH)
            .onSizeChanged { trackHeight = it.height }
            .drawBehind {
                if (alpha.value <= 0f) return@drawBehind
                val width = (if (dragging) SCROLLBAR_HELD_WIDTH else SCROLLBAR_WIDTH).toPx()
                val start = if (layoutDirection == LayoutDirection.Rtl) 0f else size.width - width
                drawRoundRect(
                    color = color.copy(alpha = (if (dragging) SCROLLBAR_HELD_ALPHA else SCROLLBAR_ALPHA) * alpha.value),
                    topLeft = Offset(start, thumbTop()),
                    size = Size(width, thumb),
                    cornerRadius = CornerRadius(width / 2),
                )
            },
    ) {
        // Only while it can be seen: an unseen target would take touches meant for the rows' ends.
        if (shown || dragging) {
            val reach = with(density) { SCROLLBAR_REACH.roundToPx() }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, thumbTop().roundToInt() - reach) }
                    .size(SCROLLBAR_TOUCH_WIDTH, SCROLLBAR_THUMB + SCROLLBAR_REACH * 2)
                    .pointerInput(listState, travel) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                dragTop = thumbTop()
                                dragging = true
                            },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        ) { change, dragAmount ->
                            change.consume()
                            dragTop = (dragTop + dragAmount).coerceIn(0f, travel)
                            val last = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            val at = if (travel > 0f) dragTop / travel else 0f
                            listState.requestScrollToItem((at * last).roundToInt())
                        }
                    },
            )
        }
    }
}

@Composable
private fun ChapterRow(manga: Manga?, chapter: Chapter, thumbnailRatio: Float, current: Boolean, onClick: () -> Unit) {
    val title = if (manga?.displayMode == Manga.CHAPTER_DISPLAY_NUMBER) {
        stringResource(MR.strings.display_mode_chapter, formatChapterNumber(chapter.chapterNumber))
    } else {
        chapter.name
    }
    MangaChapterListItem(
        // A narrow panel, where "Chapter" in front of every number only pushes the names out of it.
        title = NovelReaderCss.withoutChapterWord(title),
        date = relativeDateText(chapter.dateUpload),
        // A novel keeps how far into a chapter it got as a percentage, not a page.
        readProgress = chapter.lastPageRead.takeIf { !chapter.read && it > 0L }?.let { "$it%" },
        scanlator = chapter.scanlator.takeIf { !it.isNullOrBlank() },
        thumbnail = if (manga?.showChapterThumbnail == true) {
            chapter.thumbnail?.let { ChapterThumbnailImage(manga.source, it.url) } ?: manga.asMangaCover()
        } else {
            null
        },
        thumbnailRatio = thumbnailRatio,
        read = chapter.read,
        bookmark = chapter.bookmark,
        selected = current,
        downloadIndicatorEnabled = false,
        downloadStateProvider = { Download.State.NOT_DOWNLOADED },
        downloadProgressProvider = { 0 },
        chapterSwipeStartAction = LibraryPreferences.ChapterSwipeAction.Disabled,
        chapterSwipeEndAction = LibraryPreferences.ChapterSwipeAction.Disabled,
        onLongClick = {},
        onClick = onClick,
        onDownloadClick = null,
        onChapterSwipe = {},
    )
}

/** Thins out over the last [EDGE_FADE] toward the end edge, ending in nothing. */
private fun Modifier.fadingInto(
    rtl: Boolean,
): Modifier = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val fade = EDGE_FADE.toPx()
        // Eased at both ends, so there is no line where the fade begins or where it runs out.
        val stops = FADE_STOPS.map { (at, alpha) -> at to Color.Black.copy(alpha = alpha) }
        val mask = if (rtl) {
            Brush.horizontalGradient(
                *stops.map { (at, color) -> 1f - at to color }.reversed().toTypedArray(),
                startX = 0f,
                endX = fade,
            )
        } else {
            Brush.horizontalGradient(*stops.toTypedArray(), startX = size.width - fade, endX = size.width)
        }
        drawRect(mask, blendMode = BlendMode.DstIn)
    }

/** Rows thin out as they reach the bars rather than being cut off by them. */
private fun Modifier.fadingEdges(): Modifier = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val fade = (LIST_FADE.toPx() / size.height).coerceAtMost(0.5f)
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                fade to Color.Black,
                1f - fade to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * The title page's row always ends in its download button, which the reader has no use for. Rather
 * than change the shared row, it is laid out that much wider and the button left past the edge.
 */
private fun Modifier.withoutDownloadButton(): Modifier = clipToBounds().layout { measurable, constraints ->
    val hidden = DOWNLOAD_BUTTON_WIDTH.roundToPx()
    val row = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + hidden, maxWidth = constraints.maxWidth + hidden),
    )
    layout(row.width - hidden, row.height) { row.placeRelative(0, 0) }
}

/** The button and the gap the row leaves before it. */
private val DOWNLOAD_BUTTON_WIDTH = IconButtonTokens.StateLayerSize + 4.dp

/** The wash over the page beside the panel, and at the far edge. */
private const val WASH_NEAR = 0.9f
private const val WASH_FAR = 0.72f

/** How far the panel takes to thin into the page: long enough to read as a fade, not an edge. */
private val EDGE_FADE = 96.dp

/** Across [EDGE_FADE], how much of the panel is left: a smoothstep, so it eases in and out. */
private val FADE_STOPS = listOf(0f to 1f, 0.2f to 0.9f, 0.4f to 0.65f, 0.6f to 0.35f, 0.8f to 0.1f, 1f to 0f)

private val LIST_FADE = 24.dp

/** As wide as a thumb is easy to catch, though only the line in it is drawn. */
private val SCROLLBAR_TOUCH_WIDTH = 40.dp

/** How far above and below the thumb a finger still catches it. */
private val SCROLLBAR_REACH = 16.dp

/** The page's indicator, matched: see NovelScrollIndicator. */
private val SCROLLBAR_WIDTH = 3.dp
private val SCROLLBAR_THUMB = 40.dp
private const val SCROLLBAR_ALPHA = 0.35f

/** Held, a little wider and darker, so the finger knows it has it. */
private val SCROLLBAR_HELD_WIDTH = 6.dp
private const val SCROLLBAR_HELD_ALPHA = 0.6f

private const val SCROLLBAR_FADE_IN_MS = 120
private const val SCROLLBAR_SHOWN_MS = 900L
private const val SCROLLBAR_FADE_OUT_MS = 300

/**
 * Halves the shared row's selection tint, which at full ink outweighs the text it marks. Mixed
 * toward the page rather than made transparent, because the row sets the tint's alpha itself.
 */
private const val HIGHLIGHT_INK = 0.5f

/** Room for a chapter's title, with a third of the page still in view beside it. */
private const val PANEL_FRACTION = 0.65f

private val PANEL_MAX_WIDTH = 400.dp
