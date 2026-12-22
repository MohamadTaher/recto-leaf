package leaf.novel.presentation.manga

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.source.Source
import leaf.novel.api.NovelCommentScope
import leaf.novel.presentation.reader.comments.NovelCommentsSheet
import leaf.novel.ui.reader.comments.NovelCommentCache
import leaf.novel.ui.reader.comments.NovelCommentMatcher
import leaf.novel.ui.reader.comments.NovelComments
import mihon.app.di.appGraph
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.util.collectAsState

/**
 * An entry's comments from its own source and other installed sources, on its detail screen.
 *
 * A chapter's comments are about that chapter and belong in the reader. A novel's are about the
 * book, and a tab in the reader was the wrong home for them: it asked someone mid-chapter to leave
 * the chapter in order to read general discussion, and it put two different things behind one
 * button. So the reader now serves only [NovelCommentScope.CHAPTER] and this is the only entry
 * point for [NovelCommentScope.NOVEL] — one place each, chosen by where the reader already is.
 *
 * Written as a composable that both draws the sheet and *returns the action that opens it*, which
 * is unusual and deliberate. The alternative was threading a controller, a visibility flag and a
 * dismiss callback from the view model through [eu.kanade.presentation.manga.MangaScreen] and both
 * of its layouts, and every one of those lines is an upstream file the fork has to merge for ever.
 * This way the seam is a nullable lambda: the action row gains one parameter with a default and one
 * guarded button, and everything else lives here.
 *
 * Returns null — which is what withdraws the button — when the reader has turned comments off, and
 * on a manga while no installed manga source has any. A novel always has the button: its own source
 * may have no novel feed and there can still be comments elsewhere.
 */
@Composable
fun novelCommentsAction(manga: Manga, source: Source): (() -> Unit)? {
    val context = LocalContext.current
    val graph = remember { context.appGraph }
    val preferences = graph.novelReaderPreferences
    val enabled by preferences.commentsEnabled.collectAsState()
    val scope = rememberCoroutineScope()

    // Bound once per entry. The scope is the action row's, so leaving the screen, or scrolling the
    // row away, cancels whatever is still being fetched; what arrived is in the cache.
    val matcher = remember(manga.id) {
        NovelCommentMatcher.installed(graph.sourceManager, graph.sourcePreferences, novels = manga.isNovel)
    }
    val offered by produceState(manga.isNovel, matcher, source.id) {
        value = manga.isNovel || matcher.offers(source, NovelCommentScope.NOVEL)
    }
    val comments = remember(manga.id, source.id) {
        NovelComments(
            scope = scope,
            preferences = preferences,
            commentScope = NovelCommentScope.NOVEL,
            matcher = matcher,
            allowCrossSourceOnly = true,
            cache = NovelCommentCache.shared,
        ).apply { bind(source, manga) }
    }
    var showing by rememberSaveable(manga.id) { mutableStateOf(false) }

    // Every `remember` above runs whatever the answer is, so the slots either side of this stay put.
    if (!enabled || !offered || !comments.supported) return null

    if (showing) {
        NovelCommentsSheet(
            comments = comments,
            preferences = preferences,
            onDismissRequest = { showing = false },
        )
    }

    return {
        comments.open()
        showing = true
    }
}
