package leaf.novel.ui.reader

import androidx.annotation.ColorInt
import leaf.novel.api.NovelChapterContent
import leaf.novel.ui.reader.comments.NovelCommentPreview
import leaf.novel.ui.reader.setting.NovelReaderColors
import leaf.novel.ui.reader.setting.NovelReaderStyle
import org.jsoup.Jsoup

/** One titled section in the rolling WebView document. */
data class NovelDocumentChapter(
    val id: Long,
    val title: String,
    val content: NovelChapterContent,
)

/**
 * The reader's injected stylesheet.
 *
 * What the reader lets you change arrives as a [NovelReaderStyle]; what it does not lives here as a
 * named constant, so promoting one to a preference later is "expose this", not "find this".
 *
 * Every mapping from a preference value to a declaration is integer arithmetic. Preference values
 * are whole numbers and the steps are exact fractions of one, so doing it in doubles would put
 * `1.6000000000000001` in the stylesheet for no gain.
 */
object NovelReaderCss {

    /** Builds the initial current-plus-three document used by continuous scrolling. */
    fun continuousDocument(
        chapters: List<NovelDocumentChapter>,
        style: NovelReaderStyle,
        colors: NovelReaderColors,
        publisherFormatting: Boolean = false,
    ): String {
        val first = chapters.firstOrNull() ?: return ""
        val shell = document(first.content, style, colors, publisherFormatting, chapterTitle = null)
        val bodyStart = shell.indexOf(BODY_OPEN).takeIf { it >= 0 } ?: return shell
        val bodyEnd = shell.lastIndexOf(BODY_CLOSE).takeIf { it > bodyStart } ?: return shell
        val sections = chapters.joinToString("\n") {
            chapterSection(it, style, colors, publisherFormatting)
        }
        return shell.replaceRange(bodyStart + BODY_OPEN.length, bodyEnd, "\n$sections\n")
    }

    /** A prepared chapter that can be appended without rebuilding or moving the open document. */
    fun chapterSection(
        chapter: NovelDocumentChapter,
        style: NovelReaderStyle,
        colors: NovelReaderColors,
        publisherFormatting: Boolean = false,
    ): String {
        val rendered = document(
            chapter.content,
            style,
            colors,
            publisherFormatting,
            chapter.title,
        )
        val renderedBody = rendered.substringAfter(BODY_OPEN).substringBeforeLast(BODY_CLOSE)
        val body = if (publisherFormatting) {
            chapterHeading(chapter.title.ifBlank { chapter.content.title.orEmpty() }) + renderedBody
        } else {
            renderedBody
        }
        val resolved = resolveChapterReferences(body, chapter.content.baseUrl, chapter.id)
        return """<section class="$CHAPTER_SECTION_CLASS" data-leaf-chapter="${chapter.id}">$resolved</section>"""
    }

    /**
     * The reader's own rules, on their own.
     *
     * Colours are the one setting that changes nothing else about the document, so a theme change
     * swaps this text into the page that is already open rather than rebuilding and reloading it.
     * Mihon's reader recolours its container and is done; this is the text equivalent.
     */
    fun stylesheet(
        style: NovelReaderStyle,
        colors: NovelReaderColors,
        publisherFormatting: Boolean = false,
    ): String {
        if (publisherFormatting) return publisherStylesheet(colors, style.paged)

        val background = colors.background.toCssColor()
        val foreground = colors.foreground.toCssColor()
        val muted = colors.foreground.withAlpha(ACCENT_ALPHA).toCssColor()
        // A chosen colour is a fixed one; the default keeps following whatever the theme reads as.
        val link = style.linkColor.argb?.toCssColor() ?: muted
        val note = style.noteColor.argb?.toCssColor() ?: muted
        // Asking for the book's fonts means having no opinion of our own, so the declaration is
        // dropped rather than overridden — and when we do have one it has to beat the book's rules
        // on `p`, which are more specific than ours on `body`.
        val fontFamily = style.font.cssFamily
            ?.takeUnless { style.useBookFonts }
            ?.let { "font-family: $it !important;" }
            .orEmpty()
        // Centring makes an image a block, which would break the line of an inline one — a furigana
        // glyph, a drop cap, an emoji. So the sizing goes on every image and the centring only on
        // images that are already the whole of what contains them.
        val centredImages = if (style.centerImages) CENTRED_IMAGES else ""

        val fontSizePx = scaledFontSizePx(style)
        val lineHeight = tenths(lineHeightTenths(style))
        val letterSpacing = hundredths(style.fontSpacing)
        val paragraphSpacing = scaledEm(style.paragraphSpacing)
        val firstLineIndent = scaledEm(style.paragraphIndent)
        val marginLeft = halfPixels(style.marginLeft)
        val marginRight = halfPixels(style.marginRight)

        return """
        :root { color-scheme: ${if (isDark(colors.background)) "dark" else "light"}; }
        html { -webkit-text-size-adjust: 100%; background: none !important; ${if (style.paged) PAGED_HTML else ""} }
        ${if (style.paged) pagedBody(style) else ""}
        body {
          background: $background !important;
          color: $foreground !important;
          font-size: ${fontSizePx}px;
          $fontFamily
          font-weight: ${if (style.bold) "bold" else "normal"};
          font-style: ${if (style.italic) "italic" else "normal"};
          text-decoration: ${if (style.underline) "underline" else "none"};
          text-shadow: ${if (style.shadow) TEXT_SHADOW else "none"};
          -webkit-font-smoothing: ${if (style.antialias) "antialiased" else "auto"};
          letter-spacing: ${letterSpacing}em;
          line-height: $lineHeight;
          margin: 0;
          box-sizing: border-box;
          min-height: 100vh;
          padding: 0 ${marginRight}px 0 ${marginLeft}px !important;
          text-align: ${if (style.justified) "justify" else "start"};
          hyphens: ${if (style.hyphenation) "auto" else "manual"};
          word-break: break-word;
          overflow-wrap: break-word;
        }
        /* Descendants only: including `body` here would beat its own background above. */
        body * { color: $foreground !important; background-color: transparent !important; }
        p { margin: 0 0 ${paragraphSpacing}em; text-indent: ${firstLineIndent}em; }
        h1, h2, h3, h4, h5, h6 { text-align: start; line-height: 1.3; }
        img, svg, video { ${style.imageSize.css} }
        $centredImages
        pre, table { overflow-x: auto; display: block; max-width: 100%; }
        hr { border: none; border-top: 1px solid $muted; }
        a { color: $link !important; }
        aside.${NovelEpubMarkup.NOTE_CLASS} {
          color: $note !important;
          font-size: 0.9em;
          margin: 0 0 ${paragraphSpacing}em;
          padding-left: 0.9em;
          border-left: 2px solid $note;
          text-indent: 0;
        }
        .${NovelEpubMarkup.PAGE_CLASS} { color: $muted !important; font-size: 0.7em; vertical-align: super; }
        .$CHAPTER_TITLE_CLASS {
          text-align: center;
          text-indent: 0;
          hyphens: manual;
          line-height: 1.3;
          margin: 2.5em 0 2.2em;
        }
        /* Running chapters together needs the boundary to read as one from a scroll away. */
        .$CHAPTER_SECTION_CLASS + .$CHAPTER_SECTION_CLASS .$CHAPTER_TITLE_CLASS { margin-top: 5em; }
        .$CHAPTER_NUMBER_CLASS {
          display: block;
          color: $muted !important;
          font-size: 0.75em;
          font-weight: normal;
          letter-spacing: 0.18em;
          text-transform: uppercase;
          margin-bottom: 0.7em;
        }
        .$CHAPTER_NAME_CLASS {
          display: block;
          font-size: 1.35em;
          font-weight: 600;
          text-wrap: balance;
        }
        /* The ornament: a diamond between two short rules, drawn on one pseudo-element. */
        .$CHAPTER_TITLE_CLASS::after {
          content: "\25C6";
          display: block;
          width: 10em;
          margin: 1.6em auto 0;
          color: $muted !important;
          font-size: 0.6em;
          line-height: 1;
          letter-spacing: 0;
          background:
            linear-gradient($muted, $muted) left center / 38% 1px no-repeat,
            linear-gradient($muted, $muted) right center / 38% 1px no-repeat;
        }
        ${highlightRules(colors)}
        ::search-text { background: ${speechHighlight(colors)}; }
        ${commentRules(colors, style.paged)}
        """.trimIndent()
    }

    /**
     * Builds the document the WebView actually loads.
     *
     * The book's own `<head>` styles come first so its structure and emphasis survive; ours comes
     * after and marks colour `!important`, because a book that hardcodes black text is otherwise
     * unreadable on a black reader theme, and there is no per-book override to fix it with.
     */
    fun document(
        content: NovelChapterContent,
        style: NovelReaderStyle,
        colors: NovelReaderColors,
        publisherFormatting: Boolean = false,
        chapterTitle: String? = null,
    ): String {
        if (publisherFormatting) return publisherDocument(content, colors, style.paged)

        val bookHead = if (style.disableBookCss) "" else content.head
        // The reading aids rewrite the book's own markup, so they run before it is embedded.
        val heading = chapterTitle?.takeIf { it.isNotBlank() } ?: content.title
        val chapterHtml = content.html
            // First, so a rule matches what the book said rather than what the aids below have
            // since made of it.
            .let { NovelTextReplacements.apply(it, style.textReplacements) }
            .let(NovelSpeech::anchorBlocks)
            // The heading below already names the chapter, so the text need not say it again.
            // After anchoring: speech numbers the blocks from the chapter as sent, title included,
            // and removing it first would leave every highlight one block short of its text.
            .let { NovelHtmlSanitizer.dropRepeatedTitle(it, listOfNotNull(heading, content.title)) }
            // Trimming the top of a page is the same pass as trimming the chapter — a column break
            // cannot be targeted separately — so the paged setting turns on the one that exists
            // rather than a second doing identical work.
            .let {
                val trim = style.trimBlankLines || (style.paged && style.trimTopBlankLines)
                if (trim) NovelHtmlSanitizer.trimBlankLines(it) else it
            }
            .let { if (style.inlineFootnotes) NovelEpubMarkup.inlineFootnotes(it) else it }
            .let { if (style.printPageNumbers) NovelEpubMarkup.showPageNumbers(it) else it }
            .let { if (style.highlightFirstWord) NovelTextEmphasis.firstWordOfSentence(it) else it }
            .let { if (style.highlightInitialChars) NovelTextEmphasis.initialCharsOfWord(it) else it }

        return """
            <!DOCTYPE html>
            <html>
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
            $bookHead
            <style id="$STYLE_ID">
            ${stylesheet(style, colors)}
            </style>
            </head>
            <body>
            ${chapterHeading(heading)}
            $chapterHtml
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * A line naming the chapter, above its text.
     *
     * Chapters now run into one another when read or scrolled through, so this is what says which
     * one you are in. A `div` rather than a heading: speech and the chapter's own outline are cut
     * from the book's markup, and a heading here would put a title into both that the book never
     * wrote.
     */
    private fun chapterHeading(title: String?): String {
        val text = title?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val match = numberedTitle(text)
        val number = match?.groupValues?.get(1)
            ?.let { """<span class="$CHAPTER_NUMBER_CLASS">${escapeHtml(it)}</span> """ }
            .orEmpty()
        val name = escapeHtml(match?.groupValues?.get(2) ?: text)
        // The space keeps the two apart where the publisher's styles, not ours, lay them out.
        return """<div class="$CHAPTER_TITLE_CLASS">$number<span class="$CHAPTER_NAME_CLASS">$name</span></div>"""
    }

    /**
     * A chapter's title without its number, as the heading above its text sets it apart: "Chapter
     * 12: The Return" is "The Return". A title that is only a number is left whole.
     */
    fun chapterName(title: String): String {
        val text = title.trim()
        return numberedTitle(text)?.groupValues?.get(2)?.trim() ?: text
    }

    /** A title without the word "Chapter" before its number: "Chapter 12: The Return" is "12: The Return". */
    fun withoutChapterWord(title: String): String = title.replace(CHAPTER_WORD, "")

    private fun numberedTitle(text: String): MatchResult? =
        CHAPTER_NUMBER.matchEntire(text)?.takeIf { it.groupValues[2].isNotBlank() }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    /**
     * Makes relative EPUB resources survive after several spine documents share one base URL.
     * Fragment ids are namespaced as well, so two chapters can both contain a note named `fn1`.
     */
    private fun resolveChapterReferences(html: String, baseUrl: String?, chapterId: Long): String {
        val document = Jsoup.parseBodyFragment(html, baseUrl.orEmpty())
        document.outputSettings().prettyPrint(false)
        val body = document.body()
        val prefix = "$FRAGMENT_PREFIX$chapterId-"

        body.select("[id]").forEach { it.attr("id", prefix + it.id()) }
        body.select("[name]").forEach { it.attr("name", prefix + it.attr("name")) }
        body.select("[href]").forEach { element ->
            val href = element.attr("href")
            if (href.startsWith('#')) {
                element.attr("href", "#$prefix${href.drop(1)}")
            } else {
                element.absUrl("href").takeIf { it.isNotEmpty() }?.let { element.attr("href", it) }
            }
        }
        body.select("[src]").forEach { element ->
            element.absUrl("src").takeIf { it.isNotEmpty() }?.let { element.attr("src", it) }
        }
        return body.html()
    }

    /**
     * The rules that turn one long scroll into a row of pages.
     *
     * CSS multi-column, with a column exactly a viewport wide, so the browser does the pagination
     * and the reader only has to scroll sideways by whole viewports. No layout engine of our own,
     * which is the reason this was left until last rather than done by measuring text.
     *
     * The gutter between pages is the two side margins added together, because the body's own
     * padding applies once around the whole strip rather than once per page — so it gives the
     * first page its left margin and the last its right, and the gap gives every other page both.
     *
     * Emitted before the main `body` rule so that rule still owns the padding and the colours; this
     * one sets only what it does not.
     *
     * Nothing here hides overflow, and nothing may. A page turn is the WebView's own `scrollBy` —
     * which moves the *document*, and only has anywhere to move it if the columns overflow the root
     * scroller visibly. Hiding overflow on `html` or `body` leaves
     * `computeHorizontalScrollRange()` equal to the viewport, which reads as a chapter with one page
     * that is already finished. Capping the height is what turns the text sideways; clipping it is
     * what would strand the reader on the first column.
     */
    private fun pagedBody(style: NovelReaderStyle): String {
        val columns = if (style.dualPageLayout) DUAL_COLUMNS else SINGLE_COLUMN
        return """
            body {
              height: 100vh;
              column-count: $columns;
              column-gap: ${halfPixels(style.marginLeft + style.marginRight)}px;
              column-fill: auto;
            }
            /* A heading or an image split across a column boundary is the characteristic defect. */
            h1, h2, h3, h4, h5, h6 { break-after: avoid; }
            img, svg, video, pre, table { break-inside: avoid; }
        """.trimIndent()
    }

    /**
     * The chapter as its publisher laid it out, for the preview.
     *
     * The book's own head is kept whatever the CSS setting says — that is the whole point — and the
     * reader's stylesheet shrinks to the two colours that keep the page from being white-on-white
     * against the reader's background. The text colour is deliberately *not* `!important` here,
     * where everywhere else it is: a book that sets its own colours is showing them.
     */
    private fun publisherDocument(content: NovelChapterContent, colors: NovelReaderColors, paged: Boolean): String {
        return """
            <!DOCTYPE html>
            <html>
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
            ${content.head}
            <style id="$STYLE_ID">
            ${publisherStylesheet(colors, paged)}
            </style>
            </head>
            <body>
            ${NovelSpeech.anchorBlocks(content.html)}
            </body>
            </html>
        """.trimIndent()
    }

    private fun publisherStylesheet(colors: NovelReaderColors, paged: Boolean): String {
        return """
            :root { color-scheme: ${if (isDark(colors.background)) "dark" else "light"}; }
            html { -webkit-text-size-adjust: 100%; background: none !important; }
            body { background: ${colors.background.toCssColor()} !important; color: ${colors.foreground.toCssColor()}; }
            img, svg, video { max-width: 100%; height: auto; }
            ${highlightRules(colors)}
            ${commentRules(colors, paged)}
        """.trimIndent()
    }

    /**
     * The chapter's top comments under its last line, drawn at the sheet's sizes in the page's colours.
     *
     * Every declaration is `!important` and scoped under the preview's own class: the rules above
     * restyle every descendant of the body, and a book's head can style anything, but none of either
     * was written for this. Nothing while paged, where the preview is never written: its clipped
     * text is the one thing in the stylesheet that hides overflow, and a page turn scrolls overflow.
     */
    private fun commentRules(colors: NovelReaderColors, paged: Boolean): String {
        if (paged) return ""
        val foreground = colors.foreground.toCssColor()
        val muted = colors.foreground.withAlpha(ACCENT_ALPHA).toCssColor()
        val faint = colors.foreground.withAlpha(FAINT_ALPHA).toCssColor()
        val card = colors.foreground.withAlpha(CARD_ALPHA).toCssColor()
        val pressed = colors.foreground.withAlpha(CARD_PRESSED_ALPHA).toCssColor()
        // The sheet's rule between comments: a hairline that fades out before either edge.
        val rule = "linear-gradient(to right, transparent, $faint 18%, $faint 82%, transparent) " +
            "top / 100% 1px no-repeat"
        val root = ".${NovelCommentPreview.ROOT}"
        return """
        $root {
          display: block !important; margin: 32px 0 8px !important; padding: 4px 12px !important;
          border-radius: 12px; background-color: $card !important; color: $foreground !important;
          font: normal normal 400 14px/20px sans-serif !important; letter-spacing: normal !important;
          text-align: start !important; text-indent: 0 !important; text-decoration: none !important;
          text-shadow: none !important; hyphens: manual !important;
          -webkit-user-select: none; user-select: none; -webkit-touch-callout: none;
          -webkit-tap-highlight-color: transparent; transition: background-color 120ms;
        }
        /* The whole card is the one button, so the whole card answers the press. */
        $root:active { background-color: $pressed !important; }
        $root * { color: $foreground !important; text-decoration: none !important; }
        $root .${NovelCommentPreview.HEAD} {
          display: flex !important; justify-content: space-between; align-items: center; gap: 12px;
          padding: 8px 0 0; font-weight: 500 !important;
        }
        $root .${NovelCommentPreview.ITEM} { display: flex !important; gap: 12px; padding: 12px 0 8px; }
        $root .${NovelCommentPreview.ITEM} + .${NovelCommentPreview.ITEM} { background: $rule; }
        $root .${NovelCommentPreview.AVATAR} {
          flex: none; width: 24px; height: 24px; border-radius: 50%; background-color: $faint !important;
          font-size: 11px !important; line-height: 24px !important; font-weight: 500 !important; text-align: center !important;
          position: relative; overflow: hidden;
        }
        $root .${NovelCommentPreview.AVATAR} img {
          position: absolute; inset: 0; width: 100% !important; height: 100% !important; max-width: none !important;
          margin: 0 !important; object-fit: cover;
        }
        $root .${NovelCommentPreview.IMAGES} {
          display: flex !important; flex-direction: column; align-items: flex-start; gap: 8px; padding-top: 8px;
        }
        $root .${NovelCommentPreview.IMAGES} + .${NovelCommentPreview.TEXT} { padding-top: 8px; }
        $root .${NovelCommentPreview.IMAGE} {
          display: block !important; width: auto !important; height: auto !important; margin: 0 !important;
          max-width: min(100%, 320px) !important; max-height: 240px !important; border-radius: 8px; object-fit: contain;
        }
        $root .${NovelCommentPreview.MAIN} { flex: 1; min-width: 0; }
        $root .${NovelCommentPreview.META} {
          display: flex !important; gap: 8px; font-size: 12px !important; line-height: 24px !important; white-space: nowrap;
        }
        $root .${NovelCommentPreview.BYLINE} { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; }
        $root .${NovelCommentPreview.SOURCE} { flex: none; }
        $root .${NovelCommentPreview.META} *, $root .${NovelCommentPreview.META}, $root .${NovelCommentPreview.LIKES},
        $root .${NovelCommentPreview.LIKES} *,
        $root .${NovelCommentPreview.SPOILER} { color: $muted !important; }
        $root .${NovelCommentPreview.TEXT} {
          white-space: pre-line; overflow: hidden; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 4;
        }
        $root .${NovelCommentPreview.SPOILER} { font-style: italic !important; }
        $root .${NovelCommentPreview.LIKES} {
          display: flex !important; align-items: center; gap: 16px; height: 32px; font-size: 12px !important; font-weight: 500 !important;
        }
        $root .${NovelCommentPreview.VOTE} { display: inline-flex !important; align-items: center; gap: 6px; }
        $root .${NovelCommentPreview.REPLIES} { margin-inline-start: auto; }
        $root svg {
          width: 18px !important; height: 18px !important; max-width: none !important; margin: 0 !important;
          color: inherit !important;
          fill: none; stroke: currentColor; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round;
        }
        $root .${NovelCommentPreview.ACTION} {
          display: flex !important; align-items: center; gap: 2px; flex: none;
          color: $muted !important; font-size: 12px !important; font-weight: 500 !important;
        }
        $root .${NovelCommentPreview.ACTION} svg { width: 16px !important; height: 16px !important; stroke-width: 2; }
        """.trimIndent()
    }

    /**
     * The speech highlight is drawn by the speech script as rounded pills behind the text, so the
     * CSS highlight itself stays clear; a selection is the fallback where that API is missing.
     */
    private fun highlightRules(colors: NovelReaderColors): String {
        val highlight = speechHighlight(colors)
        return "::selection { background: $highlight; } .recto-leaf-speech-mark { background: $highlight; }"
    }

    /** A deep teal under light text on a dark page; a pale blue under dark text on a light one. */
    private fun speechHighlight(colors: NovelReaderColors): String =
        if (isDark(colors.background)) SPEECH_HIGHLIGHT_DARK else SPEECH_HIGHLIGHT_LIGHT

    /**
     * One line of the page, in CSS pixels — which the viewport meta tag makes equal to dp.
     *
     * Public because a page turn that keeps a line has to know how tall a line is, and the
     * stylesheet is the one place that decides.
     */
    fun lineHeightDp(style: NovelReaderStyle): Int =
        scaledFontSizePx(style) * lineHeightTenths(style) / 10

    /** A margin setting rendered with its hidden 0.5 multiplier, in dp/CSS pixels. */
    fun marginDp(value: Int): Float = value / 2f

    private fun lineHeightTenths(style: NovelReaderStyle): Int =
        (LINE_HEIGHT_BASE_TENTHS + style.lineSpacing).coerceAtLeast(MIN_LINE_HEIGHT_TENTHS)

    fun isDark(@ColorInt color: Int): Boolean {
        val luminance = 0.299 * color.red() + 0.587 * color.green() + 0.114 * color.blue()
        return luminance < DARK_LUMINANCE_THRESHOLD
    }

    /**
     * The chosen size nudged by the fine scale, resolved to the one number the stylesheet needs.
     *
     * Done in per-mille so it stays integral, and rounded half-up. A scale of zero multiplies by
     * exactly one, so leaving the fine control alone leaves the chosen size alone.
     */
    private fun scaledFontSizePx(style: NovelReaderStyle): Int =
        (style.fontSizePx * (PER_MILLE + style.fontScale * FONT_SCALE_STEP) + PER_MILLE / 2) / PER_MILLE

    /**
     * Tenths as a plain decimal, for the unitless line height.
     *
     * Unitless rather than a percentage on purpose: a number is inherited as a number and recomputed
     * against each descendant's own font size, where a percentage would inherit one fixed length and
     * crowd any text the book sets larger.
     *
     * The caller clamps before calling, so this never sees a negative and never has to format one.
     */
    private fun tenths(value: Int): String = "${value / 10}.${value % 10}"

    /** Hundredths as a plain decimal, for the em lengths. Letter spacing may be negative. */
    private fun hundredths(value: Int): String {
        val magnitude = if (value < 0) -value else value
        val sign = if (value < 0) "-" else ""
        return "$sign${magnitude / 100}.${(magnitude % 100).toString().padStart(2, '0')}"
    }

    /** Paragraph values use a 1.5 multiplier while keeping the setting itself on a 0–200 scale. */
    private fun scaledEm(value: Int): String = hundredths(value * 3 / 2)

    /** Margin values use a 0.5 multiplier and retain halves for odd restored values. */
    private fun halfPixels(value: Int): String = marginDp(value).toString()

    // The same arithmetic android.graphics.Color performs, done here so the whole object stays
    // free of Android types and therefore testable on the JVM.
    private fun Int.alpha(): Int = (this ushr 24) and 0xFF
    private fun Int.red(): Int = (this shr 16) and 0xFF
    private fun Int.green(): Int = (this shr 8) and 0xFF
    private fun Int.blue(): Int = this and 0xFF

    private fun Int.withAlpha(alpha: Int): Int = (this and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    private fun Int.toCssColor(): String =
        "rgba(${red()}, ${green()}, ${blue()}, ${alpha() / 255f})"

    /** An image that is the whole of its paragraph is an illustration; one beside text is not. */
    private const val CENTRED_IMAGES =
        "p > img:only-child, div > img:only-child, figure > img " +
            "{ display: block; margin-left: auto; margin-right: auto; }"

    /** Caps the page so the text flows sideways into columns instead of downward. */
    private const val PAGED_HTML = "height: 100%;"

    private const val SINGLE_COLUMN = 1
    private const val DUAL_COLUMNS = 2

    /** Soft enough to lift text off the page without smearing it at small sizes. */
    private const val TEXT_SHADOW = "0 1px 2px rgba(0, 0, 0, 0.35)"

    /** A line spacing of 0 is single-spaced; the imported default of 4 lands on 1.6. */
    private const val LINE_HEIGHT_BASE_TENTHS = 12

    /**
     * The floor the line height is clamped to.
     *
     * The slider cannot go below it, but a preference restored from a backup or written by an
     * older range can, and an unclamped negative would format as "0.-8" and take the whole
     * declaration down with it.
     */
    private const val MIN_LINE_HEIGHT_TENTHS = 7

    /** One step of the fine font scale, in per-mille: 2.5% of the chosen size. */
    private const val FONT_SCALE_STEP = 25
    private const val PER_MILLE = 1000

    private const val ACCENT_ALPHA = 168

    /** A rule or a fill behind text: there, without being read as part of it. */
    private const val FAINT_ALPHA = 48

    /** A card on the page rather than a hole in it: a tint of the text, too light to read as a colour. */
    private const val CARD_ALPHA = 14

    /** The card under a finger: a shade deeper, the way a pressed surface answers in the sheet. */
    private const val CARD_PRESSED_ALPHA = 30

    /** What [stylesheet] is written into, so a theme change can find it in the open document. */
    const val STYLE_ID = "recto-leaf-style"

    /** What a continuous document puts before every id it renames, so notes stay apart. */
    const val FRAGMENT_PREFIX = "leaf-"

    private const val BODY_OPEN = "<body>"
    private const val BODY_CLOSE = "</body>"
    private const val CHAPTER_SECTION_CLASS = "leaf-novel-chapter"

    /** Marks the line naming the chapter, so the stylesheet can find it. */
    private const val CHAPTER_TITLE_CLASS = "leaf-chapter-title"
    private const val CHAPTER_NUMBER_CLASS = "leaf-chapter-number"
    private const val CHAPTER_NAME_CLASS = "leaf-chapter-name"

    /** "Chapter" or "Ch." where a number follows it, for [withoutChapterWord]. */
    private val CHAPTER_WORD = Regex("""^\s*(chapter|ch\.?)\s*(?=\d)""", RegexOption.IGNORE_CASE)

    /**
     * Splits "Vol. 2 Chapter 12: The Return" into its number and its name, so the number can sit
     * small above the name. A title it does not recognise is shown whole as the name.
     */
    private val CHAPTER_NUMBER = Regex(
        """((?:(?:vol(?:ume)?|book|part)\.?\s*\d+\s*[,:\-–—]?\s*)?(?:chapter|chap|ch|episode|ep)\.?\s*\d+(?:\.\d+)?)\s*[:\-–—.|]?\s*(.*)""",
        RegexOption.IGNORE_CASE,
    )

    private const val SPEECH_HIGHLIGHT_LIGHT = "#5ac8f5"
    private const val SPEECH_HIGHLIGHT_DARK = "#08739c"
    private const val DARK_LUMINANCE_THRESHOLD = 128
}
