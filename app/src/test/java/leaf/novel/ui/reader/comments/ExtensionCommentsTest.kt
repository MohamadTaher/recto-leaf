package leaf.novel.ui.reader.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Comment
import eu.kanade.tachiyomi.source.model.CommentsPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import leaf.novel.api.NovelComment
import leaf.novel.api.NovelCommentConformance
import leaf.novel.api.NovelCommentFeedSource
import leaf.novel.api.NovelCommentFeedback
import leaf.novel.api.NovelCommentFeedbackSource
import leaf.novel.api.NovelCommentRating
import leaf.novel.api.NovelCommentRequest
import leaf.novel.api.NovelCommentScope
import leaf.novel.api.NovelCommentSort
import leaf.novel.api.NovelCommentTarget
import org.junit.jupiter.api.Test
import java.io.IOException

/** The functions are found by name in code this app never compiles against, so only a test holds them. */
class ExtensionCommentsTest {

    /** What an extension looks like from here: a plain source with functions no interface names. */
    @Suppress("unused")
    private class Extension(
        val supportsComments: Boolean = true,
        val supportsReviews: Boolean = true,
        private val respond: suspend (List<Any?>) -> CommentsPage = { CommentsPage(emptyList(), null) },
    ) : Source by FakeCommentSource(id = 7L, name = "site", respond = { error("not asked") }) {
        suspend fun fetchCommentList(manga: SManga, chapter: SChapter?, page: String?): CommentsPage =
            respond(listOf("comments", manga, chapter, page))

        suspend fun fetchReviewList(manga: SManga, page: String?): CommentsPage =
            respond(listOf("reviews", manga, page))

        suspend fun fetchReplyList(
            manga: SManga,
            chapter: SChapter?,
            commentId: String,
            page: String?,
        ): CommentsPage = respond(listOf("replies", manga, chapter, commentId, page))
    }

    private val manga = SManga.create().apply {
        url = "/series/a"
        title = "A"
    }
    private val chapter = SChapter.create().apply {
        url = "/series/a/chapter/2"
        name = "Chapter 2"
    }

    private fun request(chapter: SChapter? = null, page: Int = 1, cursor: String? = null, parent: String? = null) =
        NovelCommentRequest(
            target = NovelCommentTarget(manga, chapter),
            sort = NovelCommentSort("", ""),
            page = page,
            cursor = cursor,
            parent = parent?.let { NovelComment(id = it, body = "", author = "") },
        )

    private suspend fun bodyOf(markdown: String): String {
        val page = CommentsPage(listOf(Comment("1", "Ann", markdown)), null)
        return ExtensionComments.of(Extension { page })!!.getComments(request()).comments.single().body
    }

    @Test
    fun `an extension read by name counts as offering comments`() = runBlocking<Unit> {
        val matcher = NovelCommentMatcher { emptyList() }
        matcher.offers(Extension(), NovelCommentScope.CHAPTER) shouldBe true
        matcher.offers(Extension(supportsComments = false), NovelCommentScope.CHAPTER) shouldBe false
        matcher.offers(Extension(supportsComments = false), NovelCommentScope.NOVEL) shouldBe true
    }

    @Test
    fun `offers what the extension supports and keeps its identity`() {
        val source = ExtensionComments.of(Extension()).shouldNotBeNull() as NovelCommentFeedSource

        source.id shouldBe 7L
        source.name shouldBe "site"
        source.commentFeeds.map { it.key to it.capabilities.scopes } shouldBe listOf(
            "comments" to setOf(NovelCommentScope.NOVEL, NovelCommentScope.CHAPTER),
            "reviews" to setOf(NovelCommentScope.NOVEL),
        )
        NovelCommentConformance.check(source).filter { "commentCapabilities" !in it } shouldBe emptyList()

        val commentsOnly = ExtensionComments.of(Extension(supportsReviews = false)) as NovelCommentFeedSource
        commentsOnly.commentFeeds.map { it.key } shouldBe listOf("comments")
    }

    @Test
    fun `a source without the functions or that supports neither has no comments`() {
        val plain = object : Source by Extension() {}
        ExtensionComments.of(plain).shouldBeNull()
        ExtensionComments.of(Extension(supportsComments = false, supportsReviews = false)).shouldBeNull()
    }

    @Test
    fun `a source that implements the interface is used as it is`() {
        val native = FakeCommentSource(respond = { error("not asked") })
        ExtensionComments.of(native) shouldBe native
    }

    @Test
    fun `asks for what was requested`() = runBlocking<Unit> {
        val asked = mutableListOf<List<Any?>>()
        val source = ExtensionComments.of(
            Extension {
                asked += it
                CommentsPage(emptyList(), null)
            },
        ) as NovelCommentFeedSource
        val (comments, reviews) = source.commentFeeds

        source.getComments(request(chapter), comments)
        source.getComments(request(page = 2, cursor = "20"), comments)
        source.getComments(request(page = 2, cursor = "20"), reviews)
        source.getComments(request(chapter, parent = "9"), comments)
        source.getComments(request(page = 2, cursor = "next", parent = "9"), reviews)

        asked shouldBe listOf(
            listOf("comments", manga, chapter, null),
            listOf("comments", manga, null, "20"),
            listOf("reviews", manga, "20"),
            listOf("replies", manga, chapter, "9", null),
            listOf("replies", manga, null, "9", "next"),
        )
    }

    @Test
    fun `reads comments, nested replies and feedback from a function that suspends`() = runBlocking<Unit> {
        val nested = Comment("3", "Cy", "deep")
        val reply = Comment("2", "Bo", "yo", likes = 1, replies = listOf(nested))
        val first = Comment(
            id = "1",
            author = "Ann",
            body = "hi",
            postedAt = 5,
            likes = 7,
            dislikes = 2,
            rating = 85,
            replies = listOf(reply),
            replyCount = 3,
        )
        val source = ExtensionComments.of(
            Extension {
                delay(5)
                CommentsPage(listOf(first), nextPage = "20")
            },
        ) as NovelCommentFeedSource

        val page = source.getComments(request(), source.commentFeeds[0])

        (page.hasNextPage to page.nextCursor) shouldBe (true to "20")
        val comment = page.comments.single()
        comment shouldBe NovelComment(
            id = "1",
            body = "<p>hi</p>",
            author = "Ann",
            postedAt = 5L,
            score = 5,
            replyCount = 3,
            replies = listOf(
                NovelComment(
                    id = "2",
                    body = "<p>yo</p>",
                    author = "Bo",
                    score = 1,
                    replyCount = 1,
                    replies = listOf(NovelComment(id = "3", body = "<p>deep</p>", author = "Cy")),
                ),
            ),
        )
        val feedback = source as NovelCommentFeedbackSource
        feedback.getCommentFeedback(comment) shouldBe
            NovelCommentFeedback(rating = NovelCommentRating(8.5, 10.0), likes = 7, dislikes = 2)
        feedback.getCommentFeedback(comment.replies.single()).likes shouldBe 1
    }

    @Test
    fun `a body's Markdown becomes HTML, and its escaped text stays text`() = runBlocking<Unit> {
        bodyOf("one\ntwo") shouldBe "<p>one<br />two</p>"
        bodyOf("**bold** ![](https://site/a.gif?w=1&h=2)") shouldBe
            "<p><strong>bold</strong> <img src=\"https://site/a.gif?w=1&amp;h=2\" alt=\"\" /></p>"
        bodyOf("""\<b> 2 \* 3 \_x\_""") shouldBe "<p>&lt;b&gt; 2 * 3 _x_</p>"
    }

    @Test
    fun `the extension's own error reaches the reader`() = runBlocking<Unit> {
        listOf<suspend () -> Unit>({}, { delay(5) }).forEach { before ->
            val source = ExtensionComments.of(
                Extension {
                    before()
                    throw IOException("HTTP 503")
                },
            )!!
            shouldThrow<IOException> { source.getComments(request()) }.message shouldBe "HTTP 503"
        }
    }
}
