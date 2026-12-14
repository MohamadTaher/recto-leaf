package leaf.novel.presentation.reader.appbars

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.RadioMenuItem
import eu.kanade.presentation.reader.appbars.ReaderTopBar
import eu.kanade.presentation.reader.components.ChapterNavigator
import eu.kanade.presentation.reader.components.ChapterNavigatorType
import leaf.novel.ui.reader.setting.NovelReaderAction
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Sort
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

private val readerBarsSlideAnimationSpec = tween<IntOffset>(200)
private val readerBarsFadeAnimationSpec = tween<Float>(150)

/**
 * The novel reader's chrome, assembled from the image reader's own bars.
 *
 * It cannot call `ReaderAppBars` itself: that composite requires a reading mode, an orientation and a
 * crop-borders toggle, and always renders [eu.kanade.presentation.reader.appbars.ReaderBottomBar],
 * none of which mean anything to text. Rather than widen an upstream signature (rule 1) this mirrors
 * its structure and reuses the two parts that are genuinely shared — [ReaderTopBar] and
 * [ChapterNavigator] — so both readers animate, colour and lay out identically.
 */
@Composable
fun NovelReaderAppBars(
    visible: Boolean,

    novelTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    onClickTopAppBar: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,

    onPreviousChapter: () -> Unit,
    enabledPrevious: Boolean,
    onNextChapter: () -> Unit,
    enabledNext: Boolean,
    percentRead: Int,
    onPercentChange: (Int) -> Unit,

    barButtons: List<NovelReaderAction>,
    onAction: (NovelReaderAction) -> Unit,
    additionalOptionsExpanded: Boolean,
    onAdditionalOptionsExpandedChange: (Boolean) -> Unit,
    additionalOptions: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
    /** What sits over the page between the bars, sized to the gap they leave whether shown or not. */
    between: @Composable BoxScope.() -> Unit = {},
) {
    val backgroundColor = MaterialTheme.colorScheme
        .surfaceColorAtElevation(3.dp)
        .copy(alpha = if (isSystemInDarkTheme()) 0.9f else 0.95f)

    Column(modifier = Modifier.fillMaxHeight()) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { -it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { -it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            ReaderTopBar(
                modifier = Modifier
                    .background(backgroundColor)
                    .clickable(onClick = onClickTopAppBar),
                mangaTitle = novelTitle,
                chapterTitle = chapterTitle,
                navigateUp = navigateUp,
                bookmarked = bookmarked,
                onToggleBookmarked = onToggleBookmarked,
                // A novel has no page to open, share or view on the web; the entry screen owns those.
                onOpenInWebView = null,
                onOpenInBrowser = null,
                onShare = null,
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // The bars already keep it clear of the system's own; hidden, they leave that to it.
                .consumeWindowInsets(if (visible) WindowInsets.systemBars else WindowInsets(0)),
            content = between,
        )

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(readerBarsSlideAnimationSpec) { it } + fadeIn(readerBarsFadeAnimationSpec),
            exit = slideOutVertically(readerBarsSlideAnimationSpec) { it } + fadeOut(readerBarsFadeAnimationSpec),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                ChapterNavigator(
                    type = ChapterNavigatorType.HORIZONTAL_LTR,
                    onNextChapter = onNextChapter,
                    enabledNext = enabledNext,
                    onPreviousChapter = onPreviousChapter,
                    enabledPrevious = enabledPrevious,
                    currentPage = percentRead.coerceIn(MIN_PERCENT, MAX_PERCENT),
                    totalPages = MAX_PERCENT,
                    pageLabel = { "$it%" },
                    onPageIndexChange = { onPercentChange(it + 1) },
                    onPageIndexChangeFinished = {},
                )
                NovelReaderBottomBar(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(backgroundColor)
                        .padding(horizontal = MaterialTheme.padding.small)
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    buttons = barButtons,
                    onAction = onAction,
                    additionalOptionsExpanded = additionalOptionsExpanded,
                    onAdditionalOptionsExpandedChange = onAdditionalOptionsExpandedChange,
                    additionalOptions = additionalOptions,
                )
            }
        }
    }
}

/**
 * Whichever buttons the reader has chosen, in the order they chose them.
 *
 * Every one is an action the dispatcher already performs and a glyph the generated Material Symbols
 * set already carries; see [NovelBarButtons] for why that list is what it is.
 */
@Composable
private fun NovelReaderBottomBar(
    buttons: List<NovelReaderAction>,
    onAction: (NovelReaderAction) -> Unit,
    additionalOptionsExpanded: Boolean,
    onAdditionalOptionsExpandedChange: (Boolean) -> Unit,
    additionalOptions: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        // Swallows taps so the bar itself never toggles the menu, as ReaderBottomBar does.
        modifier = modifier.pointerInput(Unit) {},
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        buttons.forEach { action ->
            val icon = NovelBarButtons.iconFor(action) ?: return@forEach

            // The menu has to hang off wherever its own button ended up, so it is rendered in
            // place rather than always last.
            if (action == NovelReaderAction.ADDITIONAL_OPTIONS) {
                AdditionalOptionsMenu(
                    expanded = additionalOptionsExpanded,
                    onExpandedChange = onAdditionalOptionsExpandedChange,
                    showButton = true,
                    content = additionalOptions,
                )
            } else {
                IconButton(onClick = { onAction(action) }) {
                    Icon(imageVector = icon, contentDescription = stringResource(action.titleRes))
                }
            }
        }

        // The menu is still reachable from a tap zone, a key or a gesture when its button is not on
        // the bar, and it is the only route to speech, speed reading and the settings backup — so it
        // keeps an anchor here either way. Without one the binding opened nothing at all.
        if (NovelReaderAction.ADDITIONAL_OPTIONS !in buttons) {
            AdditionalOptionsMenu(
                expanded = additionalOptionsExpanded,
                onExpandedChange = onAdditionalOptionsExpandedChange,
                showButton = false,
                content = additionalOptions,
            )
        }
    }
}

/**
 * The menu of things you *start*, as opposed to the three tabs of things you *set*.
 *
 * Its items come from the screen rather than being threaded down here as a callback each. Every one
 * of them is an action a tap or a key can also be bound to, so letting the screen build them keeps
 * one path from an action to its effect instead of a second one running alongside the dispatcher.
 *
 * The same shape [eu.kanade.presentation.components.TabbedDialog] uses for its own overflow.
 */
@Composable
private fun AdditionalOptionsMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    showButton: Boolean,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    Box {
        if (showButton) {
            IconButton(onClick = { onExpandedChange(true) }) {
                Icon(
                    imageVector = MaterialSymbols.AutoMirroredRounded.Sort,
                    contentDescription = stringResource(MR.strings.leaf_novel_reader_additional_options),
                )
            }
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            content { onExpandedChange(false) }
        }
    }
}

/**
 * The slider spans the chapter, not the book: where the image reader feeds [ChapterNavigator] a page
 * number, this feeds it a scroll percent. It keeps the navigator's original one-based contract;
 * only the displayed label gains the percentage sign.
 */
private const val MIN_PERCENT = 1
private const val MAX_PERCENT = 100
