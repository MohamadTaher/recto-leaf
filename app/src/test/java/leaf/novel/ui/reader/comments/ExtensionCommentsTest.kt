package leaf.novel.ui.reader.comments

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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

    /** What an extension looks like from here: a plain source with two functions no interface names. */
    @Suppress("unused")
    private class Extension(
        private val feeds: String = FEEDS,
        private val respond: suspend (String) -> String = { """{"comments":[]}""" },
    ) : Source by FakeCommentSource(id = 7L, name = "site", respond = { error("not asked") }) {
        fun getCommentFeeds() = feeds
        suspend fun getComments(request: String): String = respond(request)
    }

    private val manga = SManga.create().apply {
        url = "/series/a"
        title = "A"
        memo = JsonObject(mapOf("slug" to JsonPrimitive("a-1")))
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

    @Test
    fun `reads the feeds and keeps the extension's identity`() {
        val source = ExtensionComments.of(Extension()).shouldNotBeNull() as NovelCommentFeedSource

        source.id shouldBe 7L
        source.name shouldBe "site"
        source.commentFeeds.map { it.key to it.capabilities.scopes } shouldBe listOf(
            "comments" to setOf(NovelCommentScope.NOVEL, NovelCommentScope.CHAPTER),
            "reviews" to setOf(NovelCommentScope.NOVEL),
        )
        source.commentFeeds.map { it.capabilities.lazyReplies } shouldBe listOf(true, false)
        NovelCommentConformance.check(source).filter { "commentCapabilities" !in it } shouldBe emptyList()
    }

    @Test
    fun `a source without the functions or with unreadable feeds has no comments`() {
        val plain = object : Source by Extension() {}
        ExtensionComments.of(plain).shouldBeNull()
        ExtensionComments.of(Extension(feeds = "nonsense")).shouldBeNull()
    }

    @Test
    fun `a source that implements the interface is used as it is`() {
        val native = FakeCommentSource(respond = { error("not asked") })
        ExtensionComments.of(native) shouldBe native
    }

    @Test
    fun `asks for what was requested`() = runBlocking<Unit> {
        val asked = mutableListOf<JsonObject>()
        val source = ExtensionComments.of(
            Extension {
                asked += Json.parseToJsonElement(it).jsonObject
                """{"comments":[]}"""
            },
        ) as NovelCommentFeedSource

        source.getComments(request(chapter, page = 3, cursor = "next", parent = "9"), source.commentFeeds[0])
        source.getComments(request(), source.commentFeeds[1])

        asked[0]["feed"] shouldBe JsonPrimitive("comments")
        asked[0]["manga"]!!.jsonObject["url"] shouldBe JsonPrimitive("/series/a")
        asked[0]["manga"]!!.jsonObject["memo"] shouldBe manga.memo
        asked[0]["chapter"]!!.jsonObject["url"] shouldBe JsonPrimitive("/series/a/chapter/2")
        asked[0]["page"] shouldBe JsonPrimitive(3)
        asked[0]["cursor"] shouldBe JsonPrimitive("next")
        asked[0]["parent"] shouldBe JsonPrimitive("9")
        asked[1]["feed"] shouldBe JsonPrimitive("reviews")
        asked[1]["chapter"] shouldBe JsonNull
        asked[1]["parent"] shouldBe JsonNull
    }

    @Test
    fun `reads comments, replies and feedback from a function that suspends`() = runBlocking<Unit> {
        val source = ExtensionComments.of(
            Extension {
                delay(5)
                """
                {"hasNextPage":true,"nextCursor":"c","total":40,"added":"later","comments":[
                  {"id":"1","body":"<b>hi</b>","author":"Ann","postedAt":5,"likes":7,"dislikes":2,
                   "rating":{"value":9.0,"maximum":10.0},"replyCount":3,"url":"https://site/1",
                   "replies":[{"id":"2","body":"yo","author":"Bo","likes":1}]}]}
                """
            },
        ) as NovelCommentFeedSource

        val page = source.getComments(request(), source.commentFeeds[0])

        Triple(page.hasNextPage, page.nextCursor, page.total) shouldBe Triple(true, "c", 40)
        val comment = page.comments.single()
        comment shouldBe NovelComment(
            id = "1",
            body = "<b>hi</b>",
            author = "Ann",
            postedAt = 5L,
            score = 5,
            replyCount = 3,
            permalink = "https://site/1",
            replies = listOf(NovelComment(id = "2", body = "yo", author = "Bo", score = 1)),
        )
        val feedback = source as NovelCommentFeedbackSource
        feedback.getCommentFeedback(comment) shouldBe
            NovelCommentFeedback(rating = NovelCommentRating(9.0, 10.0), likes = 7, dislikes = 2)
        feedback.getCommentFeedback(comment.replies.single()).likes shouldBe 1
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

    private companion object {
        const val FEEDS = """[
            {"key":"comments","label":"Comments","scopes":["manga","chapter"],"lazyReplies":true},
            {"key":"reviews","label":"Reviews","scopes":["manga"]}
        ]"""
    }
}
