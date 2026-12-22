package leaf.novel.ui.reader.comments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import leaf.novel.api.NovelCommentScope
import mihon.app.di.AppGraph

/**
 * The comments on whichever chapter the manga reader has open.
 *
 * Follows the reader's own state from outside, so Mihon's view model needs no line for it. A view
 * model because the button that shows it is on a menu that comes and goes: held there, every tap to
 * hide the menu would cancel the thread being fetched.
 */
class MangaReaderComments(reader: StateFlow<ReaderViewModel.State>, graph: AppGraph) : ViewModel() {

    private val matcher =
        NovelCommentMatcher.installed(graph.sourceManager, graph.sourcePreferences, novels = false)

    val comments = NovelComments(
        scope = viewModelScope,
        preferences = graph.novelReaderPreferences,
        matcher = matcher,
        allowCrossSourceOnly = true,
        cache = NovelCommentCache.shared,
    )

    private val mutableOffered = MutableStateFlow(false)

    /** Whether any source could have comments on a chapter, which is whether to draw the button. */
    val offered: StateFlow<Boolean> = mutableOffered.asStateFlow()

    init {
        viewModelScope.launch {
            val opened = reader.first { it.manga != null && it.source != null }
            val source = opened.source!!
            if (!matcher.offers(source, NovelCommentScope.CHAPTER)) return@launch
            comments.bind(source, opened.manga)
            mutableOffered.value = true
            reader.mapNotNull { it.viewerChapters }
                .distinctUntilChangedBy { it.currChapter.chapter.id }
                .collect { open ->
                    val current = open.currChapter.chapter
                    val either = listOfNotNull(open.prevChapter?.chapter, open.nextChapter?.chapter)
                    comments.setChapter(current)
                    comments.prefetch(either)
                    comments.trim((either + current).mapTo(mutableSetOf()) { it.id })
                }
        }
    }
}
