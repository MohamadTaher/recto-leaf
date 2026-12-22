package leaf.novel.ui.reader.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import tachiyomi.core.common.util.system.logcat
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.intercepted
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Comments from an extension built without `:novel-api`, such as one of Keiyoushi's.
 *
 * Such an extension cannot implement [NovelCommentSource]: the class would fail to load in every app
 * that lacks the interface. It declares two plain functions instead, which other apps never call and
 * this finds by name:
 *
 * ```
 * fun getCommentFeeds(): String
 * suspend fun getComments(request: String): String
 * ```
 *
 * Both speak JSON, because the two sides share no class that could carry a comment. The shapes are
 * [Feed], [Request] and [Page]; anything an extension leaves out takes its default, and anything
 * this does not know is ignored, so either side can grow without breaking the other.
 */
internal class ExtensionComments private constructor(
    val extension: Source,
    private val getComments: Method,
    override val commentFeeds: List<NovelCommentFeed>,
) : Source by extension, NovelCommentFeedSource, NovelCommentFeedbackSource {

    override val commentCapabilities = NovelCommentCapabilities(scopes = emptySet())

    /** For the page fetched last, which is the only one asked about: see [NovelComments]'s origin lock. */
    @Volatile
    private var feedback: Map<String, NovelCommentFeedback> = emptyMap()

    override fun getCommentFeedback(comment: NovelComment) = feedback[comment.id] ?: NovelCommentFeedback()

    override suspend fun getComments(request: NovelCommentRequest): NovelCommentPage =
        getComments(request, commentFeeds.first())

    override suspend fun getComments(request: NovelCommentRequest, feed: NovelCommentFeed): NovelCommentPage {
        val query = Request(
            feed = feed.key,
            manga = request.target.novel.toEntry(),
            chapter = request.target.chapter?.toEntry(),
            page = request.page,
            cursor = request.cursor,
            parent = request.parent?.id,
        )
        val page = withContext(Dispatchers.IO) {
            json.decodeFromString<Page>(call(json.encodeToString(query)))
        }
        feedback = buildMap { page.comments.forEach { collect(it) } }
        return NovelCommentPage(
            comments = page.comments.map { it.toNovelComment() },
            hasNextPage = page.hasNextPage,
            nextCursor = page.nextCursor,
            total = page.total,
        )
    }

    /** Calls the extension's suspend function, whose compiled form takes the continuation last. */
    private suspend fun call(request: String): String =
        suspendCoroutineUninterceptedOrReturn { continuation: Continuation<String> ->
            try {
                getComments.invoke(extension, request, continuation.intercepted())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }

    private fun MutableMap<String, NovelCommentFeedback>.collect(comment: Comment) {
        put(
            comment.id,
            NovelCommentFeedback(
                rating = comment.rating?.let { NovelCommentRating(it.value, it.maximum) },
                likes = comment.likes,
                dislikes = comment.dislikes,
            ),
        )
        comment.replies.forEach { collect(it) }
    }

    @Serializable
    private class Feed(
        /** [NovelCommentFeed.REVIEWS] for reviews; anything else is comments. */
        val key: String,
        val label: String,
        /** Any of `manga`, for the title as a whole, and `chapter`. */
        val scopes: Set<String>,
        /** Whether replies are asked for one comment at a time, with [Request.parent]. */
        val lazyReplies: Boolean = false,
    ) {
        fun toNovelCommentFeed() = NovelCommentFeed(
            key = key,
            label = label,
            capabilities = NovelCommentCapabilities(
                scopes = buildSet {
                    if ("manga" in scopes) add(NovelCommentScope.NOVEL)
                    if ("chapter" in scopes) add(NovelCommentScope.CHAPTER)
                },
                maxDepth = NovelCommentCapabilities.UNLIMITED,
                lazyReplies = lazyReplies,
                scored = true,
                avatars = true,
            ),
        )
    }

    @Serializable
    private class Request(
        val feed: String,
        val manga: Entry,
        val chapter: Entry?,
        /** One-based. */
        val page: Int,
        /** [Page.nextCursor] of the page before, for a site that pages by cursor. */
        val cursor: String?,
        /** The id of the comment whose replies are wanted, or null for the top level. */
        val parent: String?,
    )

    @Serializable
    private class Entry(val url: String, val title: String, val memo: JsonObject)

    @Serializable
    private class Page(
        val comments: List<Comment>,
        val hasNextPage: Boolean = false,
        val nextCursor: String? = null,
        val total: Int? = null,
    )

    @Serializable
    private class Comment(
        val id: String,
        /** An HTML fragment. */
        val body: String,
        val author: String,
        val avatarUrl: String? = null,
        val badge: String? = null,
        /** Epoch milliseconds, or 0 when the site does not say. */
        val postedAt: Long = 0L,
        val likes: Int? = null,
        val dislikes: Int? = null,
        val rating: Rating? = null,
        val replyCount: Int = 0,
        val replies: List<Comment> = emptyList(),
        val pinned: Boolean = false,
        val deleted: Boolean = false,
        /** The comment's own page on the site. */
        val url: String? = null,
    ) {
        @Serializable
        class Rating(val value: Double, val maximum: Double)

        fun toNovelComment(): NovelComment = NovelComment(
            id = id,
            body = body,
            author = author,
            avatarUrl = avatarUrl,
            badge = badge,
            postedAt = postedAt,
            score = likes?.minus(dislikes ?: 0),
            replyCount = replyCount,
            replies = replies.map { it.toNovelComment() },
            pinned = pinned,
            deleted = deleted,
            permalink = url,
        )
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        private fun SManga.toEntry() = Entry(url, title, memo)

        private fun SChapter.toEntry() = Entry(url, name, memo)

        /** [source] as a comment source, or null when it has no comments to give. */
        fun of(source: Source): NovelCommentSource? {
            if (source is NovelCommentSource) return source
            return try {
                val type = source.javaClass
                val feeds = type.getMethod("getCommentFeeds").invoke(source) as String
                val getComments = type.getMethod("getComments", String::class.java, Continuation::class.java)
                ExtensionComments(
                    extension = source,
                    getComments = getComments,
                    commentFeeds = json.decodeFromString<List<Feed>>(feeds).map { it.toNovelCommentFeed() },
                )
            } catch (_: NoSuchMethodException) {
                null
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not read the comment feeds of ${source.name}" }
                null
            }
        }
    }
}
