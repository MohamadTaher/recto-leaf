package leaf.novel.ui.reader

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import leaf.novel.api.NovelChapterContent
import leaf.novel.ui.reader.setting.NovelImageSize
import leaf.novel.ui.reader.setting.NovelLinkColor
import leaf.novel.ui.reader.setting.NovelReaderColors
import leaf.novel.ui.reader.setting.NovelReaderFont
import leaf.novel.ui.reader.setting.NovelReaderStyle
import leaf.novel.ui.reader.setting.NovelSpeechDivision
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test

private const val WHITE = 0xFFFFFFFF.toInt()
private const val BLACK = 0xFF000000.toInt()
private const val MIHON_GRAY = 0xFF2B2B2B.toInt()

/** What the screen resolves before calling: a background and a text colour that reads on it. */
private fun colors(background: Int) = NovelReaderColors(
    background = background,
    foreground = if (NovelReaderCss.isDark(background)) 0xFFDEDEDE.toInt() else 0xFF1A1A1A.toInt(),
)

private fun style(
    fontSizePx: Int = 18,
    font: NovelReaderFont = NovelReaderFont.SYSTEM,
    bold: Boolean = false,
    italic: Boolean = false,
    underline: Boolean = false,
    shadow: Boolean = false,
    antialias: Boolean = true,
    justified: Boolean = false,
    hyphenation: Boolean = false,
    paragraphSpacing: Int = 100,
    lineSpacing: Int = 4,
    fontSpacing: Int = 0,
    fontScale: Int = 0,
    marginLeft: Int = 14,
    marginRight: Int = 10,
    marginTop: Int = 3,
    marginBottom: Int = 3,
    highlightFirstWord: Boolean = false,
    highlightInitialChars: Boolean = false,
    paragraphIndent: Int = 100,
    trimBlankLines: Boolean = false,
    linkColor: NovelLinkColor = NovelLinkColor.DEFAULT,
    noteColor: NovelLinkColor = NovelLinkColor.DEFAULT,
    disableBookCss: Boolean = true,
    useBookFonts: Boolean = false,
    inlineFootnotes: Boolean = true,
    printPageNumbers: Boolean = false,
    imageSize: NovelImageSize = NovelImageSize.FIT_WIDTH,
    centerImages: Boolean = true,
    paged: Boolean = false,
    dualPageLayout: Boolean = false,
    trimTopBlankLines: Boolean = false,
    textReplacements: String = "",
) = NovelReaderStyle(
    fontSizePx = fontSizePx,
    font = font,
    bold = bold,
    italic = italic,
    underline = underline,
    shadow = shadow,
    antialias = antialias,
    justified = justified,
    hyphenation = hyphenation,
    paragraphSpacing = paragraphSpacing,
    lineSpacing = lineSpacing,
    fontSpacing = fontSpacing,
    fontScale = fontScale,
    marginLeft = marginLeft,
    marginRight = marginRight,
    marginTop = marginTop,
    marginBottom = marginBottom,
    highlightFirstWord = highlightFirstWord,
    highlightInitialChars = highlightInitialChars,
    paragraphIndent = paragraphIndent,
    trimBlankLines = trimBlankLines,
    linkColor = linkColor,
    noteColor = noteColor,
    disableBookCss = disableBookCss,
    useBookFonts = useBookFonts,
    inlineFootnotes = inlineFootnotes,
    printPageNumbers = printPageNumbers,
    imageSize = imageSize,
    centerImages = centerImages,
    paged = paged,
    dualPageLayout = dualPageLayout,
    trimTopBlankLines = trimTopBlankLines,
    textReplacements = textReplacements,
)

/**
 * The reader's stylesheet has to win the cascade against whatever the book brought with it without
 * discarding it, and pick a foreground its text stays legible against. Both are ordering and
 * arithmetic rather than layout, so they are checked here instead of on screen.
 */
class NovelReaderCssTest {

    private val content = NovelChapterContent(html = "<p>text</p>", head = "", baseUrl = null)

    private val styledContent = NovelChapterContent(
        html = "<p>text</p>",
        head = "<style>body { background: #fff; color: #000 }</style>",
        baseUrl = null,
    )

    @Test
    fun `treats black as dark`() {
        NovelReaderCss.isDark(BLACK) shouldBe true
    }

    @Test
    fun `treats white as light`() {
        NovelReaderCss.isDark(WHITE) shouldBe false
    }

    @Test
    fun `treats the reader gray as dark`() {
        NovelReaderCss.isDark(MIHON_GRAY) shouldBe true
    }

    /**
     * The reader swaps a theme into the open page by rewriting one element's text, so what
     * [NovelReaderCss.stylesheet] returns has to be exactly what the document was built with.
     * Were they to drift, a theme change would repaint the page into something it never was.
     */
    @Test
    fun `the document carries the stylesheet the reader can swap`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(BLACK))

        document.contains(NovelReaderCss.stylesheet(style(), colors(BLACK))) shouldBe true
    }

    /** And the only difference two themes make to a document is inside that element. */
    @Test
    fun `colours change nothing outside the stylesheet`() {
        val light = NovelReaderCss.document(content, style(), colors = colors(WHITE))
        val dark = NovelReaderCss.document(content, style(), colors = colors(BLACK))

        light.replace(NovelReaderCss.stylesheet(style(), colors(WHITE)), "") shouldBe
            dark.replace(NovelReaderCss.stylesheet(style(), colors(BLACK)), "")
    }

    /**
     * Regression test. `body *` used to be written as `body, body *`, which at equal specificity
     * came after the `body` rule and so cancelled the reader's own background with
     * `background-color: transparent`.
     */
    @Test
    fun `the descendant reset does not target body itself`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(BLACK))

        document.contains("body, body *") shouldBe false
        document.contains("body * { color:") shouldBe true
    }

    @Test
    fun `body keeps a background declared after the book's own head styles`() {
        val document = NovelReaderCss.document(
            styledContent,
            style(disableBookCss = false),
            colors = colors(BLACK),
        )

        // The book's stylesheet must survive, but ours has to come after it to win the cascade.
        (document.indexOf(styledContent.head) > 0) shouldBe true
        (document.indexOf(styledContent.head) < document.indexOf("-webkit-text-size-adjust")) shouldBe true
    }

    @Test
    fun `drops the book's own head when its CSS is disabled`() {
        val document = NovelReaderCss.document(styledContent, style(), colors = colors(BLACK))

        document.contains(styledContent.head) shouldBe false
        // Ours is still there; only the book's went.
        document.contains("-webkit-text-size-adjust") shouldBe true
        Jsoup.parse(document).select("p").single().text() shouldBe "text"
    }

    /**
     * A book's rules land on `p`, which beats ours on `body` on specificity alone — so a chosen
     * face only actually wins if it says so.
     */
    @Test
    fun `forces a chosen face over whatever the book asks for`() {
        val document = NovelReaderCss.document(
            content,
            style(font = NovelReaderFont.SERIF),
            colors = colors(WHITE),
        )

        document.contains("font-family: serif !important;") shouldBe true
    }

    @Test
    fun `has no opinion on the face when the book's fonts are wanted`() {
        val document = NovelReaderCss.document(
            content,
            style(font = NovelReaderFont.SERIF, useBookFonts = true),
            colors = colors(WHITE),
        )

        document.contains("font-family:") shouldBe false
    }

    /**
     * The preview keeps the book's head whatever the CSS setting says, and drops the descendant
     * colour reset — that reset is exactly what hides the publisher's own colours.
     */
    @Test
    fun `the publisher preview keeps the book's formatting and drops ours`() {
        val document = NovelReaderCss.document(
            styledContent,
            style(marginLeft = 99, justified = true),
            colors = colors(WHITE),
            publisherFormatting = true,
        )

        document.contains(styledContent.head) shouldBe true
        document.contains("body * { color:") shouldBe false
        document.contains("padding: 3px") shouldBe false
        document.contains("text-align: justify") shouldBe false
        Jsoup.parse(document).select("p").single().text() shouldBe "text"
    }

    @Test
    fun `the publisher preview still forces the reader's background`() {
        val document = NovelReaderCss.document(
            styledContent,
            style(),
            colors = colors(BLACK),
            publisherFormatting = true,
        )

        document.contains("background: rgba(0, 0, 0, 1.0) !important") shouldBe true
        // Not important, unlike everywhere else: a book showing its own colours is the point.
        document.contains("color: rgba(222, 222, 222, 1.0);") shouldBe true
    }

    @Test
    fun `styles a folded-in note in its own colour`() {
        val document = NovelReaderCss.document(
            content,
            style(noteColor = NovelLinkColor.AMBER),
            colors = colors(WHITE),
        )

        document.contains("aside.${NovelEpubMarkup.NOTE_CLASS}") shouldBe true
        document.contains("color: rgba(214, 158, 46, 1.0) !important") shouldBe true
    }

    @Test
    fun `renders the requested font size`() {
        val document = NovelReaderCss.document(content, style(fontSizePx = 22), colors = colors(WHITE))
        document.contains("font-size: 22px") shouldBe true
    }

    @Test
    fun `leaves the book font alone by default`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(WHITE))

        document.contains("font-family:") shouldBe false
    }

    /**
     * Regression test, and the one that would have caught paged mode shipping broken.
     *
     * The reader runs no JavaScript, so a page turn is the WebView's own `scrollBy` over the
     * document. Hiding overflow anywhere leaves nothing for it to scroll: the range collapses to
     * the viewport, `maxScroll` reads zero, and the chapter reports itself finished on sight.
     */
    @Test
    fun `never hides the overflow a page turn scrolls through`() {
        val document = NovelReaderCss.document(content, style(paged = true), colors = colors(WHITE))

        document.contains("overflow: hidden") shouldBe false
    }

    @Test
    fun `lays the chapter out in columns only when paged`() {
        val scrolling = NovelReaderCss.document(content, style(), colors = colors(WHITE))
        val paged = NovelReaderCss.document(content, style(paged = true), colors = colors(WHITE))

        scrolling.contains("column-count") shouldBe false
        // A capped height is what turns the text sideways instead of letting the page grow down.
        paged.contains("column-count: 1") shouldBe true
        paged.contains("height: 100vh") shouldBe true
    }

    @Test
    fun `puts two columns on a page when dual page is on`() {
        val document = NovelReaderCss.document(
            content,
            style(paged = true, dualPageLayout = true),
            colors = colors(WHITE),
        )

        document.contains("column-count: 2") shouldBe true
    }

    /** The gutter is the two side margins, because the body's padding only edges the whole strip. */
    @Test
    fun `gutters the pages with the margins the reader chose`() {
        val document = NovelReaderCss.document(
            content,
            style(paged = true, marginLeft = 20, marginRight = 10),
            colors = colors(WHITE),
        )

        document.contains("column-gap: 15.0px") shouldBe true
    }

    @Test
    fun `trims the top of a page only while paged`() {
        val blank = NovelChapterContent(html = "<p></p><p>text</p>", head = "", baseUrl = null)

        val scrolling = NovelReaderCss.document(blank, style(trimTopBlankLines = true), colors = colors(WHITE))
        val paged = NovelReaderCss.document(
            blank,
            style(paged = true, trimTopBlankLines = true),
            colors = colors(WHITE),
        )

        scrolling.contains("<p></p>") shouldBe true
        paged.contains("<p></p>") shouldBe false
    }

    @Test
    fun `keeps wide content from scrolling the page sideways`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(WHITE))
        document.contains("max-width: 100%") shouldBe true
        document.contains("overflow-x: auto") shouldBe true
    }

    @Test
    fun `embeds the chapter body`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(WHITE))
        Jsoup.parse(document).select("p").single().text() shouldBe "text"
    }

    /**
     * The chapter bridge injects its policy and its script by replacing this exact tag, so that the
     * charset stays inside the thousand bytes a parser sniffs it in. Nothing announces a
     * `replaceFirst` that found nothing: reword the tag and scripting is left on with no policy and
     * no bridge behind it.
     */
    @Test
    fun `every document carries the charset the chapter bridge is injected at`() {
        val charset = """<meta charset="utf-8">"""

        NovelReaderCss.document(content, style(), colors(WHITE)).contains(charset) shouldBe true
        NovelReaderCss.document(
            content,
            style(),
            colors(WHITE),
            publisherFormatting = true,
        ).contains(charset) shouldBe true
    }

    @Test
    fun `speech anchors survive blank line trimming and text emphasis`() {
        val html = "<p></p><p>Yes. Yes.</p><p>Yes.</p>"
        val document = NovelReaderCss.document(
            NovelChapterContent(html = html),
            style(trimBlankLines = true, highlightFirstWord = true, highlightInitialChars = true),
            colors(WHITE),
        )
        val blocks = Jsoup.parse(document).select("[${NovelSpeech.BLOCK_ATTRIBUTE}]")
        blocks.map { it.attr(NovelSpeech.BLOCK_ATTRIBUTE) } shouldBe listOf("0", "1")
        blocks.map { it.text() } shouldBe listOf("Yes. Yes.", "Yes.")
    }

    @Test
    fun `emits every text styling flag when it is on`() {
        val document = NovelReaderCss.document(
            content,
            style(
                bold = true,
                italic = true,
                underline = true,
                shadow = true,
                justified = true,
                hyphenation = true,
            ),
            colors = colors(WHITE),
        )

        document.contains("font-weight: bold") shouldBe true
        document.contains("font-style: italic") shouldBe true
        document.contains("text-decoration: underline") shouldBe true
        document.contains("text-shadow: 0 1px 2px") shouldBe true
        document.contains("text-align: justify") shouldBe true
        document.contains("hyphens: auto") shouldBe true
    }

    @Test
    fun `emits the off value for every text styling flag by default`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(WHITE))

        document.contains("font-weight: normal") shouldBe true
        document.contains("font-style: normal") shouldBe true
        document.contains("text-decoration: none") shouldBe true
        document.contains("text-shadow: none") shouldBe true
        document.contains("text-align: start") shouldBe true
        document.contains("hyphens: manual") shouldBe true
    }

    @Test
    fun `smooths text by default and stops when asked`() {
        NovelReaderCss.document(content, style(), colors = colors(WHITE))
            .contains("-webkit-font-smoothing: antialiased") shouldBe true

        NovelReaderCss.document(content, style(antialias = false), colors = colors(WHITE))
            .contains("-webkit-font-smoothing: auto") shouldBe true
    }

    /** Justifying the body must not reach the headings, which the stylesheet aligns itself. */
    @Test
    fun `headings keep their own alignment when the body is justified`() {
        val doc = NovelReaderCss.document(content, style(justified = true), colors = colors(WHITE))

        doc.contains("text-align: justify") shouldBe true
        doc.contains("h1, h2, h3, h4, h5, h6 { text-align: start") shouldBe true
    }

    @Test
    fun `maps line spacing across its range`() {
        fun doc(v: Int) = NovelReaderCss.document(content, style(lineSpacing = v), colors = colors(WHITE))

        doc(-5).contains("line-height: 0.7") shouldBe true
        doc(4).contains("line-height: 1.6") shouldBe true
        doc(20).contains("line-height: 3.2") shouldBe true
    }

    @Test
    fun `maps paragraph spacing across its range`() {
        fun doc(v: Int) = NovelReaderCss.document(content, style(paragraphSpacing = v), colors = colors(WHITE))

        doc(0).contains("margin: 0 0 0.00em") shouldBe true
        doc(60).contains("margin: 0 0 0.90em") shouldBe true
        doc(200).contains("margin: 0 0 3.00em") shouldBe true
    }

    /** Font spacing goes below zero to tighten, so the sign has to survive the formatting. */
    @Test
    fun `maps font spacing across its range, negatives included`() {
        fun doc(v: Int) = NovelReaderCss.document(content, style(fontSpacing = v), colors = colors(WHITE))

        doc(-4).contains("letter-spacing: -0.04em") shouldBe true
        doc(0).contains("letter-spacing: 0.00em") shouldBe true
        doc(20).contains("letter-spacing: 0.20em") shouldBe true
    }

    @Test
    fun `font scale nudges the chosen size and at zero leaves it alone`() {
        fun doc(scale: Int) =
            NovelReaderCss.document(content, style(fontScale = scale), colors = colors(WHITE))

        doc(0).contains("font-size: 18px") shouldBe true
        doc(-4).contains("font-size: 16px") shouldBe true
        doc(20).contains("font-size: 27px") shouldBe true
    }

    /** Horizontal margins belong to the document; vertical margins frame the WebView viewport. */
    @Test
    fun `scales horizontal and vertical margins in their respective layers`() {
        val document = NovelReaderCss.document(
            content,
            style(marginLeft = 1, marginRight = 2, marginTop = 3, marginBottom = 4),
            colors = colors(WHITE),
        )

        document.contains("padding: 0 1.0px 0 0.5px !important") shouldBe true
        NovelReaderCss.marginDp(3) shouldBe 1.5f
        NovelReaderCss.marginDp(4) shouldBe 2f
    }

    @Test
    fun `defaults to the imported asymmetric margins`() {
        val document = NovelReaderCss.document(content, style(), colors = colors(WHITE))

        document.contains("padding: 0 5.0px 0 7.0px !important") shouldBe true
    }

    @Test
    fun `allows a margin of zero on every side`() {
        val document = NovelReaderCss.document(
            content,
            style(marginLeft = 0, marginRight = 0, marginTop = 0, marginBottom = 0),
            colors = colors(WHITE),
        )

        document.contains("padding: 0 0.0px 0 0.0px !important") shouldBe true
    }

    /**
     * The slider cannot reach here, but a preference restored from a backup can, and the tenths
     * formatting would otherwise emit "0.-8" and take the whole declaration down with it.
     */
    @Test
    fun `clamps a line spacing from below the slider range`() {
        val document = NovelReaderCss.document(content, style(lineSpacing = -40), colors = colors(WHITE))

        document.contains("line-height: 0.7") shouldBe true
        document.contains("line-height: 0.-") shouldBe false
    }

    /**
     * The default link colour is the muted foreground the reader used before it was a setting, and
     * it has to keep following the theme.
     */
    @Test
    fun `leaves links to the theme by default`() {
        val onWhite = NovelReaderCss.document(content, style(), colors = colors(WHITE))
        val onBlack = NovelReaderCss.document(content, style(), colors = colors(BLACK))

        onWhite.contains("a { color: rgba(26, 26, 26, ") shouldBe true
        onBlack.contains("a { color: rgba(222, 222, 222, ") shouldBe true
    }

    @Test
    fun `draws links in a chosen colour, whatever the theme`() {
        val onWhite = NovelReaderCss.document(content, style(linkColor = NovelLinkColor.TEAL), colors = colors(WHITE))
        val onBlack = NovelReaderCss.document(content, style(linkColor = NovelLinkColor.TEAL), colors = colors(BLACK))

        onWhite.contains("a { color: rgba(38, 166, 154, 1.0) !important; }") shouldBe true
        onBlack.contains("a { color: rgba(38, 166, 154, 1.0) !important; }") shouldBe true
    }

    @Test
    fun `keeps page furniture themed and highlights selections in blue`() {
        val document = NovelReaderCss.document(content, style(linkColor = NovelLinkColor.RED), colors = colors(WHITE))

        document.contains("border-top: 1px solid rgba(26, 26, 26, ") shouldBe true
        document.contains("::selection { background: #5ac8f5; }") shouldBe true
        document.contains("::search-text { background: #5ac8f5; }") shouldBe true
    }

    @Test
    fun `continuous document keeps each chapter as an ordered titled section`() {
        val chapters = listOf(
            NovelDocumentChapter(10, "Chapter ten", NovelChapterContent(html = "<p>ten</p>")),
            NovelDocumentChapter(11, "Chapter eleven", NovelChapterContent(html = "<p>eleven</p>")),
        )

        val document = NovelReaderCss.continuousDocument(chapters, style(), colors(WHITE))

        Regex("data-leaf-chapter=").findAll(document).count() shouldBe 2
        document.contains("data-leaf-chapter=\"10\"") shouldBe true
        document.contains("data-leaf-chapter=\"11\"") shouldBe true
        (document.indexOf("Chapter ten") < document.indexOf("Chapter eleven")) shouldBe true
        val sections = Jsoup.parse(document).select("[data-leaf-chapter]")
        sections.map { it.select("p").text() } shouldBe listOf("ten", "eleven")
        sections.forEach {
            it.select("[${NovelSpeech.BLOCK_ATTRIBUTE}=0]").single().text() shouldBe it.select("p").text()
        }
    }

    @Test
    fun `continuous chapters meet without a viewport-sized spacer`() {
        val chapters = listOf(
            NovelDocumentChapter(10, "Chapter ten", NovelChapterContent(html = "<p>ten</p>")),
            NovelDocumentChapter(11, "Chapter eleven", NovelChapterContent(html = "<p>eleven</p>")),
        )

        val document = NovelReaderCss.continuousDocument(chapters, style(), colors(WHITE))

        document.contains(".leaf-novel-chapter { min-height") shouldBe false
        document.contains("</section>\n<section") shouldBe true
    }

    @Test
    fun `continuous chapters keep title markers with publisher formatting`() {
        val document = NovelReaderCss.continuousDocument(
            listOf(NovelDocumentChapter(10, "Chapter ten", content)),
            style(),
            colors(WHITE),
            publisherFormatting = true,
        )

        document.contains("leaf-chapter-title") shouldBe true
        document.contains("Chapter ten") shouldBe true
    }

    @Test
    fun `continuous section resolves resources and namespaces fragment links`() {
        val chapter = NovelDocumentChapter(
            id = 42,
            title = "Chapter",
            content = NovelChapterContent(
                html = "<p id='note'><a href='#note'>note</a><img src='../images/a.jpg'></p>",
                head = "",
                baseUrl = "https://novel.rectoleaf.invalid/text/chapter.xhtml",
            ),
        )

        val section = NovelReaderCss.chapterSection(chapter, style(), colors(WHITE))

        section.contains("id=\"leaf-42-note\"") shouldBe true
        section.contains("href=\"#leaf-42-note\"") shouldBe true
        section.contains("src=\"https://novel.rectoleaf.invalid/images/a.jpg\"") shouldBe true
    }

    private fun heading(title: String) = NovelReaderCss.document(content, style(), colors(WHITE), chapterTitle = title)

    @Test
    fun `chapter heading sets the number apart from the name`() {
        val document = heading("Vol. 2 Chapter 12: The Return")

        document shouldContain """<span class="leaf-chapter-number">Vol. 2 Chapter 12</span> """ +
            """<span class="leaf-chapter-name">The Return</span>"""
    }

    @Test
    fun `chapter heading with only a number shows it as the name`() {
        val document = heading("Chapter 12")

        document shouldContain """<span class="leaf-chapter-name">Chapter 12</span>"""
        document shouldNotContain "leaf-chapter-number\">"
    }

    @Test
    fun `chapter heading it cannot split is shown whole`() {
        val document = heading("The Long Night")

        document shouldContain
            """<div class="leaf-chapter-title"><span class="leaf-chapter-name">The Long Night</span></div>"""
    }

    /** Speech numbers blocks from the chapter as sent; dropping its title must not renumber the page. */
    @Test
    fun `dropping a repeated title keeps the page's blocks numbered as speech numbers them`() {
        val html = "<h1>Chapter 12: The Return</h1><p>One.</p><p>Two.</p>"
        val document = Jsoup.parse(
            NovelReaderCss.document(
                NovelChapterContent(html, "", null),
                style(),
                colors(WHITE),
                chapterTitle = "Chapter 12: The Return",
            ),
        )

        document.select("h1").isEmpty() shouldBe true
        NovelSpeech.positions(html, NovelSpeechDivision.PARAGRAPH, chapterId = 1).drop(1).forEach { position ->
            document.select("[${NovelSpeech.BLOCK_ATTRIBUTE}=${position.block}]").single().text() shouldBe position.text
        }
    }

    @Test
    fun `a chapter's name drops its number however the title spells it`() {
        NovelReaderCss.chapterName("Chapter 1: Nightmare Begins") shouldBe "Nightmare Begins"
        NovelReaderCss.chapterName("Chapter 3188 Lost Soul") shouldBe "Lost Soul"
        NovelReaderCss.chapterName("Ch. 12 - The Return") shouldBe "The Return"
        NovelReaderCss.chapterName("Volume 2 Chapter 5: Ash") shouldBe "Ash"
    }

    @Test
    fun `a title that is only its number or has none is left whole`() {
        NovelReaderCss.chapterName("Chapter 12") shouldBe "Chapter 12"
        NovelReaderCss.chapterName("Prologue") shouldBe "Prologue"
    }

    @Test
    fun `the word chapter goes from before a number and nowhere else`() {
        NovelReaderCss.withoutChapterWord("Chapter 13: Moment of Truth") shouldBe "13: Moment of Truth"
        NovelReaderCss.withoutChapterWord("Ch. 7 Ash") shouldBe "7 Ash"
        NovelReaderCss.withoutChapterWord("Chapter 12") shouldBe "12"
        NovelReaderCss.withoutChapterWord("Chapter of Shadows") shouldBe "Chapter of Shadows"
        NovelReaderCss.withoutChapterWord("Prologue: Chapter 1") shouldBe "Prologue: Chapter 1"
    }
}
