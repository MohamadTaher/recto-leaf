package leaf.novel.ui.reader.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Comment
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import leaf.novel.api.NovelComment
import leaf.novel.api.NovelCommentCapabilities
import leaf.novel.api.NovelCommentFeed
import leaf.novel.api.NovelCommentFeedSource
import leaf.novel.api.NovelCommentFeedback
import leaf.novel.api.NovelCommentFeedbackSource
import leaf.novel.api.NovelCommentPage
import leaf.novel.api.NovelCommentRating
import leaf.novel.api.NovelCommentRequest
import leaf.novel.api.NovelCommentScope
import leaf.novel.api.NovelCommentSource
import logcat.LogPriority
import org.intellij.markdown.flavours.commonmark.CommonMarkFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.MarkdownParser
import tachiyomi.core.common.util.system.logcat
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.intercepted
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Comments from an extension built without `:novel-api`, such as one of Keiyoushi's.
 *
 * Such an extension overrides these on its base class, where apps without comments never call them:
 *
 * ```
 * val supportsComments: Boolean
 * val supportsReviews: Boolean
 * suspend fun fetchCommentList(manga: SManga, chapter: SChapter?, page: String?): CommentsPage
 * suspend fun fetchReviewList(manga: SManga, page: String?): CommentsPage
 * suspend fun fetchReplyList(manga: SManga, chapter: SChapter?, commentId: String, page: String?): CommentsPage
 * ```
 *
 * They are found by name because Mihon's `CatalogueSource` does not declare them.
 */
internal class ExtensionComments private constructor(
    val extension: Source,
    override val commentFeeds: List<NovelCommentFeed>,
) : Source by extension, NovelCommentFeedSource, NovelCommentFeedbackSource {

    override val commentCapabilities = NovelCommentCapabilities(scopes = emptySet())

    /** For the page fetched last, which is the only one asked about: see [NovelComments]'s origin lock. */
    @Volatile
    private var feedback: Map<String, NovelCommentFeedback> = emptyMap()

    override fun getCommentFeedback(comment: NovelComment) = feedback[comment.id] ?: NovelCommentFeedback()

    override suspend fun getComments(request: NovelCommentRequest): NovelCommentPage =
        getComments(request, commentFeeds.first())

    override suspend fun getComments(request: NovelCommentRequest, feed: NovelCommentFeed): NovelCommentPage =
        withContext(Dispatchers.IO) {
            val manga = request.target.novel
            val chapter = request.target.chapter
            val parent = request.parent
            val page = when {
                parent != null -> call(
                    "fetchReplyList",
                    SManga::class.java to manga,
                    SChapter::class.java to chapter,
                    String::class.java to parent.id,
                    String::class.java to request.cursor,
                )
                feed.key == NovelCommentFeed.REVIEWS -> call(
                    "fetchReviewList",
                    SManga::class.java to manga,
                    String::class.java to request.cursor,
                )
                else -> call(
                    "fetchCommentList",
                    SManga::class.java to manga,
                    SChapter::class.java to chapter,
                    String::class.java to request.cursor,
                )
            }
            feedback = buildMap { page.comments.forEach { collect(it) } }
            NovelCommentPage(
                comments = page.comments.map { it.toNovelComment() },
                hasNextPage = page.nextPage != null,
                nextCursor = page.nextPage,
            )
        }

    /** Calls one of the extension's suspend functions, whose compiled form takes the continuation last. */
    private suspend fun call(name: String, vararg arguments: Pair<Class<*>, Any?>): CommentsPage {
        val types = arguments.map { it.first } + Continuation::class.java
        val function = extension.javaClass.getMethod(name, *types.toTypedArray())
        val values = arguments.map { it.second }
        return suspendCoroutineUninterceptedOrReturn { continuation: Continuation<CommentsPage> ->
            try {
                function.invoke(extension, *values.toTypedArray(), continuation.intercepted())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    private fun MutableMap<String, NovelCommentFeedback>.collect(comment: Comment) {
        put(
            comment.id,
            NovelCommentFeedback(
                rating = comment.rating?.let { NovelCommentRating(it / 10.0, maximum = 10.0) },
                likes = comment.likes?.toInt(),
                dislikes = comment.dislikes?.toInt(),
            ),
        )
        comment.replies.forEach { collect(it) }
    }

    private fun Comment.toNovelComment(): NovelComment = NovelComment(
        id = id,
        body = markdownToHtml(body),
        author = author,
        avatarUrl = avatarUrl,
        postedAt = postedAt,
        score = likes?.minus(dislikes ?: 0)?.toInt(),
        replyCount = replyCount,
        replies = replies.map { it.toNovelComment() },
    )

    companion object {
        private val markdown = CommonMarkFlavourDescriptor()

        /** As extensions write descriptions: a single newline is a line break. */
        private fun markdownToHtml(text: String): String {
            val source = text.replace("\n", "  \n")
            val tree = MarkdownParser(markdown).buildMarkdownTreeFromString(source)
            return HtmlGenerator(source, tree, markdown).generateHtml()
                .removeSurrounding("<body>", "</body>")
                .replace("<br />\n", "<br />")
        }

        private fun feed(key: String, label: String, vararg scopes: NovelCommentScope) = NovelCommentFeed(
            key = key,
            label = label,
            capabilities = NovelCommentCapabilities(
                scopes = scopes.toSet(),
                maxDepth = NovelCommentCapabilities.UNLIMITED,
                lazyReplies = true,
                scored = true,
                avatars = true,
            ),
        )

        private fun Source.supports(getter: String): Boolean = try {
            javaClass.getMethod(getter).invoke(this) as Boolean
        } catch (_: NoSuchMethodException) {
            false
        }

        /** [source] as a comment source, or null when it has no comments to give. */
        fun of(source: Source): NovelCommentSource? {
            if (source is NovelCommentSource) return source
            return try {
                val feeds = buildList {
                    if (source.supports("getSupportsComments")) {
                        add(
                            feed(
                                NovelCommentFeed.COMMENTS,
                                "Comments",
                                NovelCommentScope.NOVEL,
                                NovelCommentScope.CHAPTER,
                            ),
                        )
                    }
                    if (source.supports("getSupportsReviews")) {
                        add(feed(NovelCommentFeed.REVIEWS, "Reviews", NovelCommentScope.NOVEL))
                    }
                }
                if (feeds.isEmpty()) null else ExtensionComments(source, feeds)
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not read whether ${source.name} has comments" }
                null
            }
        }
    }
}
