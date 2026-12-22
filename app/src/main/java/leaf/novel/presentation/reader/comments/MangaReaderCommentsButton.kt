package leaf.novel.presentation.reader.comments

import androidx.activity.compose.LocalActivity
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import leaf.novel.ui.reader.comments.MangaReaderComments
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

/**
 * The manga reader's comments button and the sheet it opens.
 *
 * Finds the reader it is in for itself, so the seam in Mihon's bar is this one call and nothing is
 * threaded down to it.
 */
@Composable
fun MangaReaderCommentsButton() {
    val activity = LocalActivity.current as? ReaderActivity ?: return
    val preferences = activity.appGraph.novelReaderPreferences
    val enabled by preferences.commentsEnabled.collectAsState()
    if (!enabled) return

    val holder = viewModel<MangaReaderComments>(
        viewModelStoreOwner = activity,
        factory = viewModelFactory {
            initializer { MangaReaderComments(activity.viewModel.state, activity.appGraph) }
        },
    )
    val offered by holder.offered.collectAsState()
    if (!offered) return

    var showing by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { showing = true }) {
        Icon(
            imageVector = NovelCommentGlyphs.Comment,
            contentDescription = stringResource(MR.strings.leaf_novel_comments),
        )
    }
    if (showing) {
        NovelCommentsSheet(
            comments = holder.comments,
            preferences = preferences,
            onDismissRequest = { showing = false },
        )
    }
}
