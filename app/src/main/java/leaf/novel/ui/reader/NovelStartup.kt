package leaf.novel.ui.reader

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.util.system.logcat

/**
 * Opens the novel read last when the app is started from the launcher, if the reader is set to.
 *
 * A provider only because Android creates one at every process start without a line of
 * `App` or `MainActivity` changing; it serves nothing. The novel opens over the library rather
 * than instead of it, so Back from the reader lands where a normal start would have.
 */
class NovelStartup : ContentProvider() {

    override fun onCreate(): Boolean {
        val app = context?.applicationContext as? Application ?: return true
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    // A restored or re-created library is not a start, nor is a shortcut or a link.
                    if (activity !is MainActivity || savedInstanceState != null) return
                    val launched = activity.intent?.let {
                        it.action == Intent.ACTION_MAIN && it.hasCategory(Intent.CATEGORY_LAUNCHER)
                    } == true
                    if (!launched) return
                    val graph = activity.appGraph
                    if (!graph.novelReaderPreferences.openLastNovelOnStartup.get()) return
                    activity.lifecycleScope.launch {
                        runCatching { graph.novelReaderRouter.lastNovelIntent(activity) }
                            .onFailure { logcat(LogPriority.ERROR, it) { "Could not find the last novel" } }
                            .getOrNull()
                            ?.let(activity::startActivity)
                    }
                }

                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ) = null

    override fun getType(uri: Uri) = null

    override fun insert(uri: Uri, values: ContentValues?) = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
