package leaf.novel.presentation.reader.comments

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.components.RadioMenuItem
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import kotlinx.coroutines.launch
import leaf.novel.api.NovelComment
import leaf.novel.api.NovelCommentScope
import leaf.novel.ui.reader.comments.NovelCommentKind
import leaf.novel.ui.reader.comments.NovelCommentLocalSort
import leaf.novel.ui.reader.comments.NovelCommentRow
import leaf.novel.ui.reader.comments.NovelCommentTree
import leaf.novel.ui.reader.comments.NovelCommentVerification
import leaf.novel.ui.reader.comments.NovelComments
import leaf.novel.ui.reader.comments.NovelCommentsState
import leaf.novel.ui.reader.setting.NovelReaderPreferences
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Sort
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.KeyboardArrowDown
import mihon.icons.materialsymbols.rounded.KeyboardArrowUp
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.roundedfilled.Extension
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.TriState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.TriStateItem
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha
import java.text.NumberFormat

/**
 * The comments, over the chapter.
 *
 * Takes the controller rather than two dozen callbacks. Every control on this sheet is one call on
 * [NovelComments], the sheet holds no state of its own beyond the composer's draft and which menu
 * is open, and threading twenty lambdas through the reader screen to say the same thing would be
 * the larger file, not the smaller one.
 *
 * On the reader's own [AdaptiveSheet], so it is a bottom sheet on a phone and a centred dialog on a
 * tablet without a second layout, exactly as the chapter list is.
 */
@Composable
fun NovelCommentsSheet(
    comments: NovelComments,
    preferences: NovelReaderPreferences,
    onDismissRequest: () -> Unit,
) {
    val state by comments.state.collectAsState()
    val capabilities = state.capabilities ?: return
    val showAvatars by preferences.commentsShowAvatars.collectAsState()
    val spoilerGuard by preferences.commentsSpoilerGuard.collectAsState()
    val context = LocalContext.current

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(comments) { comments.open() }

    // Focusing re-roots the list, so it has to start at the top rather than wherever the previous
    // thread happened to be scrolled to.
    LaunchedEffect(state.focus, state.sort, state.kind, state.originFilter) {
        listState.scrollToItem(0)
    }

    // Closing something long — a comment's text, or a thread of replies — leaves the reader wherever
    // its end was, which is past everything that followed it. So a close brings the comment's own
    // top back into view, but only when that top has gone off the top of the list: a comment still
    // on screen stays exactly where it is.
    fun scrollBackTo(id: String) {
        val index = comments.state.value.rows.indexOfFirst { it is NovelCommentRow.Body && it.comment.id == id }
        if (index < 0) return
        val first = listState.firstVisibleItemIndex
        if (index < first || (index == first && listState.firstVisibleItemScrollOffset > 0)) {
            scope.launch { listState.animateScrollToItem(index) }
        }
    }

    fun toggleReplies(comment: NovelComment) {
        val closing = comment.id in comments.state.value.expandedReplies
        comments.toggleReplies(comment)
        if (closing) scrollBackTo(comment.id)
    }

    // The WebView browses as the extension, so a check cleared there is cleared for it too.
    fun openInWebView(site: NovelCommentVerification) {
        context.startActivity(WebViewActivity.newIntent(context, site.url, site.sourceId, site.name))
    }

    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(modifier = Modifier.fillMaxHeight(0.9f).navigationBarsPadding().imePadding()) {
            NovelCommentsHeader(
                state = state,
                onRefresh = comments::reload,
                onSetKind = comments::setKind,
                onSetOriginFilter = comments::setOriginFilter,
                onClearOriginFilter = comments::clearOriginFilter,
                onSetSort = comments::setSort,
                onCollapseAll = comments::collapseAll,
                onExpandAll = comments::expandAll,
                onClearFocus = { comments.focus(null) },
                onDismiss = onDismissRequest,
            )

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    state.loading -> Loading()

                    // Only reachable with auto-load off, which is a reader who asked to be asked.
                    !state.loaded && state.error == null -> Message(
                        text = null,
                        action = stringResource(MR.strings.leaf_novel_comments_load),
                        onAction = comments::load,
                    )

                    state.error != null && state.rows.isEmpty() -> {
                        // A site that will not answer is worth looking at by hand: some guard
                        // themselves with a check only a person can pass, and the WebView carries
                        // the same cookies, so clearing it there clears it for the extension too.
                        val verification = remember(state.error) { comments.verification() }
                        Message(
                            text = state.error.orEmpty(),
                            action = stringResource(MR.strings.action_retry),
                            onAction = comments::reload,
                            secondary = verification?.let { stringResource(MR.strings.action_open_in_web_view) },
                            onSecondary = verification?.let { { openInWebView(it) } },
                        )
                    }

                    state.isEmpty -> Message(
                        text = stringResource(
                            if (state.scope == NovelCommentScope.NOVEL) {
                                MR.strings.leaf_novel_comments_empty_novel
                            } else {
                                MR.strings.leaf_novel_comments_empty
                            },
                        ),
                    )

                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxHeight(),
                        contentPadding = ListPadding,
                    ) {
                        itemsIndexed(state.rows, key = { _, row -> row.key }) { index, row ->
                            // A thread's rule sits under the last of the rows that close it, not
                            // above them and not between them.
                            val ruled = state.rows.getOrNull(index + 1) !is NovelCommentRow.HideReplies
                            NovelCommentThreadRow(
                                ancestors = row.ancestors,
                                onCollapse = { id ->
                                    NovelCommentTree.find(state.roots, id)?.let(::toggleReplies)
                                },
                            ) {
                                when (row) {
                                    is NovelCommentRow.Body -> {
                                        val page = comments.page(row.comment)
                                        NovelCommentItem(
                                            comment = row.comment,
                                            depth = row.ancestors.size,
                                            collapsed = row.collapsed,
                                            hiddenCount = row.hiddenCount,
                                            ruled = ruled,
                                            capabilities = comments.capabilities(row.comment) ?: capabilities,
                                            feedback = comments.feedback(row.comment),
                                            sourceName = comments.sourceName(row.comment),
                                            showChapter = state.scope == NovelCommentScope.NOVEL,
                                            voting = row.comment.id in state.voting,
                                            repliesExpanded = row.comment.id in state.expandedReplies,
                                            loadingReplies = row.comment.id in state.loadingReplies,
                                            showAvatar = showAvatars,
                                            spoilerGuard = spoilerGuard,
                                            onToggleCollapsed = { comments.toggleCollapsed(row.comment.id) },
                                            onVote = { vote -> comments.vote(row.comment, vote) },
                                            onToggleReplies = { toggleReplies(row.comment) },
                                            page = page?.url,
                                            onOpenPage = { page?.let(::openInWebView) },
                                            onShrink = { scrollBackTo(row.comment.id) },
                                        )
                                    }

                                    is NovelCommentRow.MoreReplies -> ThreadAction(
                                        label = stringResource(
                                            MR.strings.leaf_novel_comments_show_replies,
                                            row.count,
                                        ),
                                        loading = row.loading,
                                        onClick = { comments.loadReplies(row.comment) },
                                    )

                                    is NovelCommentRow.HideReplies -> NovelCommentRepliesRow(
                                        depth = row.ancestors.size,
                                        label = stringResource(MR.strings.leaf_novel_comments_collapse_replies),
                                        open = true,
                                        loading = row.loading,
                                        ruled = ruled,
                                        onClick = { toggleReplies(row.comment) },
                                    )

                                    is NovelCommentRow.ContinueThread -> ThreadAction(
                                        label = stringResource(
                                            MR.strings.leaf_novel_comments_continue_thread,
                                            row.count,
                                        ),
                                        loading = false,
                                        onClick = { comments.focus(row.comment.id) },
                                    )
                                }
                            }
                        }

                        // No button while the rest is on its way — the next page is already
                        // being fetched, and a button that says "load more" over a fetch that is
                        // running is one the reader can only get wrong. It appears only where the
                        // fetch stopped short: at the page cap, or on a failure part way down.
                        if (state.loadingMore || state.hasMore) {
                            item(key = "more") {
                                ThreadAction(
                                    label = stringResource(MR.strings.leaf_novel_comments_load_more),
                                    loading = state.loadingMore,
                                    onClick = comments::loadMore,
                                )
                            }
                        }
                    }
                }
            }

            // A failure with comments already on screen is a banner rather than a replacement: the
            // thread that did load is still worth reading, and the vote that did not is worth
            // knowing about.
            if (state.error != null && state.rows.isNotEmpty()) {
                ErrorBanner(message = state.error.orEmpty(), onDismiss = comments::dismissError)
            }

            if (capabilities.posting) {
                HorizontalDivider()
                NovelCommentComposer(state = state, comments = comments)
            }
        }
    }
}

/**
 * One row of controls: the count, then the review star, the extension filter, the order, refresh,
 * expand or collapse every thread, and close.
 *
 * Each control is its own button rather than a page of a settings dialog or a line of an overflow
 * menu, so every one of them is a single tap from the sheet.
 */
@Composable
private fun NovelCommentsHeader(
    state: NovelCommentsState,
    onRefresh: () -> Unit,
    onSetKind: (NovelCommentKind) -> Unit,
    onSetOriginFilter: (Long, TriState) -> Unit,
    onClearOriginFilter: () -> Unit,
    onSetSort: (NovelCommentLocalSort) -> Unit,
    onCollapseAll: () -> Unit,
    onExpandAll: () -> Unit,
    onClearFocus: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state.capabilities == null) return
    val enabled = !state.posting && state.voting.isEmpty() && state.draft.isBlank()
    val context = LocalContext.current

    Column(modifier = Modifier.padding(start = MaterialTheme.padding.medium, end = MaterialTheme.padding.extraSmall)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Reviews and comments together stack as two short lines rather than one long one, which
            // beside the buttons was cut down to a scrolling fragment like "reviews · 527 co".
            Column(modifier = Modifier.weight(1f)) {
                if (state.loaded) {
                    val lines = commentCountLines(context, state)
                    val style = if (lines.size == 1) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.labelMedium
                    }
                    lines.forEach { line ->
                        // A narrow phone leaves the count a sliver beside the buttons: smaller
                        // type before an ellipsis, so the number itself is never what is lost.
                        Text(
                            text = line,
                            style = style,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize),
                        )
                    }
                }
            }
            if (state.searching) {
                val searching = stringResource(MR.strings.leaf_novel_comments_searching)
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.small)
                        .size(16.dp)
                        .semantics { contentDescription = searching },
                    strokeWidth = 2.dp,
                )
            }
            if (NovelCommentKind.REVIEWS in state.kinds && NovelCommentKind.COMMENTS in state.kinds) {
                NovelCommentKindToggle(state.kind, enabled) { onSetKind(state.kind.next) }
            }
            // With one extension there is nothing to choose between.
            if (state.origins.size > 1) {
                NovelCommentsSourceButton(state, enabled, onSetOriginFilter, onClearOriginFilter)
            }
            NovelCommentsSortButton(state, enabled, onSetSort)
            IconButton(onClick = onRefresh, enabled = !state.loading && !state.posting && state.voting.isEmpty()) {
                Icon(MaterialSymbols.Rounded.Refresh, stringResource(MR.strings.action_webview_refresh))
            }
            // Nothing folded offers to fold everything; anything folded offers to open everything.
            if (state.collapsed.isEmpty()) {
                IconButton(onClick = onCollapseAll, enabled = state.roots.isNotEmpty()) {
                    Icon(NovelCommentGlyphs.CollapseAll, stringResource(MR.strings.leaf_novel_comments_collapse_all))
                }
            } else {
                IconButton(onClick = onExpandAll) {
                    Icon(NovelCommentGlyphs.ExpandAll, stringResource(MR.strings.leaf_novel_comments_expand_all))
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(MaterialSymbols.Rounded.Close, contentDescription = stringResource(MR.strings.action_close))
            }
        }

        if (state.focus != null) {
            TextButton(
                onClick = onClearFocus,
                contentPadding = PaddingValues(0.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(MaterialTheme.padding.extraSmall))
                Text(stringResource(MR.strings.leaf_novel_comments_back_to_thread))
            }
        }
    }
}

/**
 * How many there are, as the sheet and the preview under a chapter both say it: reviews and
 * comments counted apart while both are showing, else whichever it is, in full and in the
 * singular where there is one. A thread whose site gave no total counts what arrived.
 */
fun commentCountLabel(context: Context, state: NovelCommentsState): String =
    commentCountLines(context, state).joinToString(" · ")

private fun commentCountLines(context: Context, state: NovelCommentsState): List<String> {
    val mixed = state.kind == NovelCommentKind.ALL &&
        NovelCommentKind.REVIEWS in state.kinds && NovelCommentKind.COMMENTS in state.kinds
    val reviewsOnly = !mixed &&
        (state.kind == NovelCommentKind.REVIEWS || state.kinds == setOf(NovelCommentKind.REVIEWS))
    val reviews = state.reviewCount
    val comments = state.commentCount.takeIf { it > 0 || reviews > 0 } ?: state.roots.size
    val reviewText = context.countText(
        reviews,
        MR.strings.leaf_novel_comments_review_count_one,
        MR.strings.leaf_novel_comments_review_count,
    )
    val commentText = context.countText(
        comments,
        MR.strings.leaf_novel_comments_count_one,
        MR.strings.leaf_novel_comments_count,
    )
    return when {
        mixed -> listOf(reviewText, commentText)
        reviewsOnly -> listOf(reviewText)
        else -> listOf(commentText)
    }
}

private fun Context.countText(count: Int, one: StringResource, other: StringResource): String =
    stringResource(if (count == 1) one else other, NumberFormat.getIntegerInstance().format(count))

/**
 * The extensions the comments came from, each a tri-state row, shown only or hidden, exactly as the
 * library filters by tracker. Tinted while one is filtered, as the library's own filter button is.
 */
@Composable
private fun NovelCommentsSourceButton(
    state: NovelCommentsState,
    enabled: Boolean,
    onSetOriginFilter: (Long, TriState) -> Unit,
    onClearOriginFilter: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(
                MaterialSymbols.RoundedFilled.Extension,
                stringResource(MR.strings.label_extensions),
                tint = if (state.originFilter.isNotEmpty()) {
                    MaterialTheme.colorScheme.active
                } else {
                    LocalContentColor.current
                },
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            state.origins.forEach { origin ->
                TriStateItem(
                    label = origin.count?.let {
                        stringResource(MR.strings.leaf_novel_comments_feed_count, origin.name, it)
                    } ?: origin.name,
                    state = state.originFilter[origin.id] ?: TriState.DISABLED,
                    onClick = { next: TriState -> onSetOriginFilter(origin.id, next) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(MR.strings.action_reset)) },
                enabled = state.originFilter.isNotEmpty(),
                onClick = onClearOriginFilter,
            )
        }
    }
}

/** The order, as a menu of radio rows the way Mihon's app bars offer a choice of one. */
@Composable
private fun NovelCommentsSortButton(
    state: NovelCommentsState,
    enabled: Boolean,
    onSetSort: (NovelCommentLocalSort) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(MaterialSymbols.AutoMirroredRounded.Sort, stringResource(MR.strings.action_sort))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            NovelCommentLocalSort.entries.forEach { sort ->
                RadioMenuItem(
                    text = { Text(stringResource(sort.titleRes)) },
                    isChecked = sort == state.sort,
                    onClick = {
                        expanded = false
                        onSetSort(sort)
                    },
                )
            }
        }
    }
}

/**
 * The review filter as one chip that cycles: grey for everything, green for reviews alone, red for
 * comments alone. A star, because a rating is what makes a review one.
 */
@Composable
private fun NovelCommentKindToggle(kind: NovelCommentKind, enabled: Boolean, onClick: () -> Unit) {
    val (description, tint) = when (kind) {
        NovelCommentKind.ALL -> MR.strings.leaf_novel_comments_kind_all to Color.Unspecified
        NovelCommentKind.REVIEWS -> MR.strings.leaf_novel_comments_kind_reviews to ReviewsGreen
        NovelCommentKind.COMMENTS -> MR.strings.leaf_novel_comments_kind_comments to CommentsRed
    }
    val label = stringResource(description)
    val selected = kind != NovelCommentKind.ALL
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label },
        label = {
            Icon(
                imageVector = if (selected) NovelCommentGlyphs.FilledStar else NovelCommentGlyphs.Star,
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = tint.copy(alpha = 0.22f),
            selectedLabelColor = tint,
        ),
    )
}

private val ReviewsGreen = Color(0xFF43A047)
private val CommentsRed = Color(0xFFE53935)

/** A "load more", "show replies" or "continue this thread" row — the same shape for all three. */
@Composable
private fun ThreadAction(label: String, loading: Boolean, onClick: () -> Unit) {
    if (loading) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        }
    } else {
        TextButton(onClick = onClick) { Text(label) }
    }
}

@Composable
private fun Loading() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MaterialTheme.padding.large),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

/** An empty thread, an unloaded one or a failure: one line, and the way out of it. */
@Composable
private fun Message(
    text: String?,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    /** Offered beside [action] where there is something the reader can do about it themselves. */
    secondary: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MaterialTheme.padding.large),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Null where the button says everything: a line of explanation above a button labelled
        // "load comments" would only be the button again in a quieter colour.
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.secondaryItemAlpha(),
            )
        }
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (secondary != null && onSecondary != null) {
                TextButton(onClick = onSecondary) { Text(secondary) }
            }
            if (action != null && onAction != null) {
                TextButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_close)) }
    }
}

/**
 * The composer, for the sites that take a comment back.
 *
 * Only drawn when the source says it can post. A field that collects what someone typed and then
 * cannot send it is the worst possible version of this feature.
 */
@Composable
private fun NovelCommentComposer(state: NovelCommentsState, comments: NovelComments) {
    Column(modifier = Modifier.padding(MaterialTheme.padding.medium)) {
        state.replyingTo?.let { parent ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(MR.strings.leaf_novel_comments_replying_to, parent.author),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .weight(1f)
                        .secondaryItemAlpha(),
                )
                TextButton(onClick = { comments.replyTo(null) }, enabled = !state.posting) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            }
        }

        OutlinedTextField(
            value = state.draft,
            onValueChange = comments::setDraft,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(MR.strings.leaf_novel_comments_write)) },
            enabled = !state.posting,
            maxLines = COMPOSER_MAX_LINES,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.capabilities?.requiresAccount == true) {
                Text(
                    text = stringResource(MR.strings.leaf_novel_comments_requires_account),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .weight(1f)
                        .secondaryItemAlpha(),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }

            FilledTonalButton(
                onClick = { comments.post(state.draft) },
                enabled = state.draft.isNotBlank() && !state.posting && state.loaded,
            ) {
                if (state.posting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(MR.strings.leaf_novel_comments_post))
            }
        }
    }
}

private const val COMPOSER_MAX_LINES = 6

private val ListPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
