package leaf.novel.ui.reader.comments

import io.kotest.matchers.shouldBe
import leaf.novel.api.NovelComment
import org.junit.jupiter.api.Test

class NovelCommentPreviewTest {

    @Test
    fun `a sticker linked by path resolves against the comment's site`() {
        val comment = NovelComment(
            id = "1",
            body = """nice <img src="/engine/data/emoticons/smile.gif"> one""",
            author = "Reader",
        )

        NovelCommentPreview.spans(comment, "https://ranobes.top/").mapNotNull { it.image } shouldBe
            listOf("https://ranobes.top/engine/data/emoticons/smile.gif")
    }
}
