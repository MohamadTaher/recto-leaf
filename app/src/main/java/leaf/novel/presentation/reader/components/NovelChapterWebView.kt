package leaf.novel.presentation.reader.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.ActionMode
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SoundEffectConstants
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import leaf.novel.presentation.reader.comments.commentMediaResponse
import leaf.novel.ui.reader.NovelReaderCss
import leaf.novel.ui.reader.NovelSpeech
import leaf.novel.ui.reader.NovelStatusLine
import leaf.novel.ui.reader.comments.NovelCommentPreview
import leaf.novel.ui.reader.loader.NovelEpubAssetServer
import leaf.novel.ui.reader.loader.VIRTUAL_ORIGIN
import leaf.novel.ui.reader.setting.NovelReaderSwipe
import leaf.novel.ui.reader.setting.NovelTapGrid
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A WebView that reports its own scroll position, exposes its scroll range, and knows when text is
 * selected.
 *
 * `computeVerticalScrollRange` is protected on `View` and the restore logic needs it to turn a
 * stored percent back into a pixel offset. Selection state has no accessor at all, and a bound
 * swipe has to stay out of the way of a reader dragging a selection handle, so the subclass widens
 * both.
 */
@SuppressLint("ViewConstructor")
private class NovelWebView(context: Context) : WebView(context) {

    var onScroll: ((offset: Int, range: Int) -> Unit)? = null
    var onManualNavigation: (() -> Unit)? = null

    /** When a finger last moved the page, so a scroll can be told from the document moving it. */
    var lastDrag = 0L
        private set

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            lastDrag = SystemClock.uptimeMillis()
            onManualNavigation?.invoke()
        }
        return super.onTouchEvent(event)
    }

    /**
     * Whether the chapter is laid out as a row of pages rather than one long column.
     *
     * Every measurement below then reads the horizontal axis instead of the vertical one. The
     * arithmetic is identical either way, so the axis is the only thing that differs — which is
     * what lets a stored position go on meaning the same in both modes.
     */
    var paged: Boolean = false

    private var selectionMode: ActionMode? = null
    private var chapterBridge: ChapterBridge? = null
    private var chapterBridgeReady = false
    private var chapterLoadGeneration = 0
    private val pendingChapterCommands = ArrayDeque<String>()

    /** Selection runs in an action mode, which is the only signal the view offers that it is on. */
    val isSelecting: Boolean get() = selectionMode != null

    /** The whole extent of the content along whichever axis it is laid out on. */
    val scrollRange: Int
        get() = if (paged) computeHorizontalScrollRange() else computeVerticalScrollRange()

    /** How much of that axis one screenful covers. */
    val viewportExtent: Int get() = if (paged) width else height

    /** Where the content currently sits along it. */
    val scrollOffset: Int get() = if (paged) scrollX else scrollY

    /** The furthest the content can scroll, which is what a stored percent is a fraction of. */
    val maxScroll: Int get() = (scrollRange - viewportExtent).coerceAtLeast(0)

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        onScroll?.invoke(scrollOffset, scrollRange)
    }

    /** Measures titled sections through the one script owned by the generated reader document. */
    fun attachChapterBridge(
        onAnchor: (NovelSpeech.Anchor) -> Unit,
        onPosition: (Long, Int, Float, NovelStatusLine.Screens) -> Unit,
    ) {
        val bridge = ChapterBridge(this) { message ->
            runCatching {
                val value = JSONObject(message)
                if (value.optInt("generation", -1) != chapterLoadGeneration) return@runCatching
                chapterBridgeReady = true
                flushChapterCommands()
                if (value.optString("type") == "anchor") {
                    onAnchor(
                        NovelSpeech.Anchor(
                            value.getString("chapterId").toLong(),
                            value.getInt("block"),
                            value.getInt("start"),
                        ),
                    )
                }
                if (value.optString("type") == "position") {
                    onPosition(
                        value.getString("id").toLong(),
                        value.getInt("percent"),
                        value.getDouble("fraction").toFloat(),
                        NovelStatusLine.screens(
                            value.getInt("offset"),
                            value.getInt("range"),
                            value.getInt("viewport"),
                        ),
                    )
                }
            }
        }
        chapterBridge = bridge
        addJavascriptInterface(bridge, CHAPTER_INTERFACE)
    }

    /**
     * Swaps the reader's own rules into the document that is already open.
     *
     * A theme is only ever two colours, and the only place they live is that one stylesheet — so
     * rewriting its text repaints the page in the frame it arrives. Rebuilding the document
     * instead would blank the WebView, wait for its height to settle and seek back to the line the
     * reader never left, which is the delay this removes.
     *
     * Not a chapter bridge command: it has to land on a page whose bridge may not have reported in
     * yet, and there is nothing to queue — a reload already carries the current colours.
     */
    fun applyStylesheet(css: String) {
        evaluateJavascript(
            "(function(){var s=document.getElementById('${NovelReaderCss.STYLE_ID}');" +
                "if(s)s.textContent=${JSONObject.quote(css)};})();",
            null,
        )
    }

    fun appendChapter(section: String) {
        chapterCommand(JSONObject().put("type", "append").put("html", section).toString())
    }

    fun prependChapter(section: String) {
        chapterCommand(JSONObject().put("type", "prepend").put("html", section).toString())
    }

    fun scrollToChapter(chapterId: Long, percent: Int) {
        chapterCommand(
            JSONObject()
                .put("type", "scroll")
                .put("id", chapterId.toString())
                .put("percent", percent.coerceIn(0, 100))
                .toString(),
        )
    }

    /** Highlights [position], or with [reveal] only scrolls to it and leaves nothing highlighted. */
    fun highlightSpeech(position: NovelSpeech.Position?, reveal: Boolean) {
        val value = position?.let {
            JSONObject().put("chapterId", it.chapterId.toString())
                .put("block", it.block).put("start", it.start).put("text", it.text)
        } ?: JSONObject.NULL
        pendingChapterCommands.removeAll { JSONObject(it).optString("type") == "speech" }
        chapterCommand(JSONObject().put("type", "speech").put("position", value).put("reveal", reveal).toString())
    }

    /** Puts [html] under a chapter's last line in place of whatever was there; empty takes it away. */
    fun showComments(chapterId: Long, html: String) {
        chapterCommand(
            JSONObject().put("type", "comments").put("id", chapterId.toString()).put("html", html).toString(),
        )
    }

    fun keepChapters(chapterIds: List<Long>) {
        val ids = JSONArray().apply { chapterIds.forEach { put(it.toString()) } }
        chapterCommand(JSONObject().put("type", "keep").put("ids", ids).toString())
    }

    fun beginChapterLoad(): Int {
        chapterLoadGeneration++
        chapterBridgeReady = false
        return chapterLoadGeneration
    }

    private fun chapterCommand(command: String) {
        pendingChapterCommands.addLast(command)
        flushChapterCommands()
    }

    private fun flushChapterCommands() {
        if (!chapterBridgeReady) return
        while (pendingChapterCommands.isNotEmpty()) {
            val command = JSONObject.quote(pendingChapterCommands.removeFirst())
            evaluateJavascript(
                "window.rectoLeafChapters && window.rectoLeafChapters.command($command);",
                null,
            )
        }
    }

    fun detachChapterBridge() {
        removeJavascriptInterface(CHAPTER_INTERFACE)
        chapterBridge = null
        chapterBridgeReady = false
        pendingChapterCommands.clear()
    }

    private class ChapterBridge(
        private val view: NovelWebView,
        private val onMessage: (String) -> Unit,
    ) {
        @JavascriptInterface
        fun postMessage(message: String) {
            view.post { onMessage(message) }
        }
    }

    /**
     * Moves by whole screenfuls along the reading axis, which is what a page turn is.
     *
     * [overlap] is how much of the current page to leave showing on the next one. Columns cannot
     * overlap, so the caller passes zero while paged.
     */
    fun turnPage(pages: Int, overlap: Int, sound: Boolean) {
        onManualNavigation?.invoke()
        // Columns cannot overlap, so keeping a line only means anything while scrolling.
        val step = (viewportExtent - if (paged) 0 else overlap).coerceAtLeast(1) * pages
        if (paged) scrollBy(step, 0) else scrollBy(0, step)
        if (sound) playSoundEffect(SoundEffectConstants.CLICK)
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        val mode = super.startActionMode(callback?.let(::TrackedCallback), type)
        selectionMode = mode
        return mode
    }

    /**
     * Delegates all of it but the end, which is the part that clears [isSelecting].
     *
     * A [ActionMode.Callback2] rather than the narrower [ActionMode.Callback], because the
     * selection callback the WebView hands us is one, and `onGetContentRect` is what puts the
     * floating toolbar beside the selected text instead of over the whole page. Wrapping it in the
     * plain interface would drop that override on the floor and the toolbar would lose its place.
     */
    private inner class TrackedCallback(
        private val delegate: ActionMode.Callback,
    ) : ActionMode.Callback2() {

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean =
            delegate.onCreateActionMode(mode, menu)

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean =
            delegate.onPrepareActionMode(mode, menu)

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
            delegate.onActionItemClicked(mode, item)

        override fun onDestroyActionMode(mode: ActionMode) {
            selectionMode = null
            delegate.onDestroyActionMode(mode)
        }

        // The view is nullable here: the default implementation null-checks it before measuring.
        override fun onGetContentRect(mode: ActionMode, view: View?, outRect: Rect) {
            if (delegate is ActionMode.Callback2) {
                delegate.onGetContentRect(mode, view, outRect)
            } else {
                super.onGetContentRect(mode, view, outRect)
            }
        }
    }
}

/**
 * Renders one chapter and keeps its scroll position in sync with the database.
 *
 * The document is handed over inline with the virtual origin as its base URL, so every relative
 * reference inside it — images, the book's own stylesheet, fonts — comes back through
 * [NovelEpubAssetServer] and out of the zip. Nothing is written to disk.
 *
 * Everything the WebView's own callbacks touch is deliberately `remember`ed *without* a key and read
 * through [rememberUpdatedState]. The view is built once by `AndroidView`'s factory, so a callback
 * that closed over a keyed `remember` would keep reading the value from the composition that created
 * it — which silently breaks the reload path when the font size or theme changes.
 *
 * [seekRequests] is a stream of events rather than a percent parameter on purpose. The view reports
 * its own position back through [onProgress], so a state parameter would feed every scroll straight
 * back in as a seek and pin the reader in place.
 */
@Composable
fun NovelChapterWebView(
    document: String,
    baseUrl: String,
    initialPercent: Int,
    seekRequests: Flow<Int>,
    assetServer: NovelEpubAssetServer?,
    controller: NovelWebViewController,
    backgroundColor: Int,
    onProgress: (Int) -> Unit,
    continuous: Boolean = false,
    initialChapterId: Long? = null,
    onChapterProgress: (Long, Int) -> Unit = { _, _ -> },
    onReadingPosition: (NovelSpeech.Anchor) -> Unit = {},
    onTapCell: (Int) -> Unit,
    onLongPress: () -> Boolean,
    onSwipe: (NovelReaderSwipe) -> Boolean,
    paged: Boolean,
    pageOverlapPx: Int,
    pageTurnSound: Boolean,
    blockVerticalScroll: Boolean,
    flingTurnsPage: Boolean,
    ignoreEdgeTaps: Boolean,
    tapImageEnabled: Boolean,
    onImageTap: (String) -> Unit,
    pinchEnabled: Boolean,
    onPinch: (Float) -> Unit,
    onPastEdge: (forward: Boolean) -> Unit,
    onEdgeDrag: (NovelTapGrid.Edge, Int) -> Boolean,
    onInternalLink: (String) -> Unit,
    onExternalLink: (String) -> Unit,
    modifier: Modifier = Modifier,
    onDrag: (distance: Float) -> Unit = {},
) {
    var webView by remember { mutableStateOf<NovelWebView?>(null) }

    // Stable for the life of the composable; both are reset by the load effect, not by a key.
    val pageFinished = remember { MutableStateFlow(false) }
    val restored = remember { mutableStateOf(false) }

    val currentAssetServer by rememberUpdatedState(assetServer)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnChapterProgress by rememberUpdatedState(onChapterProgress)
    val currentOnReadingPosition by rememberUpdatedState(onReadingPosition)
    val currentOnTapCell by rememberUpdatedState(onTapCell)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    val currentPageOverlapPx by rememberUpdatedState(pageOverlapPx)
    val currentPageTurnSound by rememberUpdatedState(pageTurnSound)
    val currentBlockVerticalScroll by rememberUpdatedState(blockVerticalScroll)
    val currentFlingTurnsPage by rememberUpdatedState(flingTurnsPage)
    val currentIgnoreEdgeTaps by rememberUpdatedState(ignoreEdgeTaps)
    val currentTapImageEnabled by rememberUpdatedState(tapImageEnabled)
    val currentOnImageTap by rememberUpdatedState(onImageTap)
    val currentPinchEnabled by rememberUpdatedState(pinchEnabled)
    val currentOnPinch by rememberUpdatedState(onPinch)
    val currentOnEdgeDrag by rememberUpdatedState(onEdgeDrag)
    val currentOnPastEdge by rememberUpdatedState(onPastEdge)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnInternalLink by rememberUpdatedState(onInternalLink)
    val currentOnExternalLink by rememberUpdatedState(onExternalLink)

    AndroidView(
        modifier = modifier,
        factory = { context ->
            NovelWebView(context).apply {
                onManualNavigation = controller::trackManualProgress
                configure(backgroundColor)
                attachChapterBridge(onAnchor = {
                    controller.visibleSpeechAnchor = it
                    if (controller.tracksScrollProgress) currentOnReadingPosition(it)
                }) { id, percent, fraction, screens ->
                    if (continuous) {
                        controller.screens = screens
                        controller.progress = NovelWebViewController.ChapterFraction(id, fraction)
                        // The script reports from the first frame, before the restore has scrolled
                        // anywhere, and that 0% would be saved over the real position. The restore
                        // is itself a command, so a report follows it either way.
                        if (restored.value) currentOnChapterProgress(id, percent)
                    }
                }
                webViewClient = novelWebViewClient(
                    assetServer = { currentAssetServer },
                    onPageFinished = { pageFinished.value = true },
                    onInternalLink = { currentOnInternalLink(it) },
                    onExternalLink = { currentOnExternalLink(it) },
                )
                attachTapDetector(
                    onTapCell = { currentOnTapCell(it) },
                    onLongPress = { currentOnLongPress() },
                    onSwipe = { currentOnSwipe(it) },
                    ignoreEdgeTaps = { currentIgnoreEdgeTaps },
                    blockVerticalScroll = { currentBlockVerticalScroll },
                    flingTurnsPage = { currentFlingTurnsPage },
                    turnPage = { pages -> turnPage(pages, currentPageOverlapPx, currentPageTurnSound) },
                    tapImageEnabled = { currentTapImageEnabled },
                    onImageTap = { currentOnImageTap(it) },
                    pinchEnabled = { currentPinchEnabled },
                    onPinch = { currentOnPinch(it) },
                    onEdgeDrag = { edge, steps -> currentOnEdgeDrag(edge, steps) },
                    onPastEdge = { forward -> currentOnPastEdge(forward) },
                    onDrag = { currentOnDrag(it) },
                )
                controller.attach(
                    view = this,
                    turnPages = { pages -> turnPage(pages, currentPageOverlapPx, currentPageTurnSound) },
                    appendChapter = ::appendChapter,
                    prependChapter = ::prependChapter,
                    scrollToChapter = ::scrollToChapter,
                    keepChapters = ::keepChapters,
                    showComments = ::showComments,
                    highlightSpeech = ::highlightSpeech,
                    applyStylesheet = ::applyStylesheet,
                )
                onScroll = { offset, range ->
                    // A drag or the fling after it. Chapters and comments added above the reader
                    // move the page too, to keep the words still, and are not the reader scrolling.
                    if (SystemClock.uptimeMillis() - lastDrag < FLING_MS) controller.dragScrolls++
                    if (!continuous) {
                        controller.screens = NovelStatusLine.screens(offset, range, viewportExtent)
                        controller.progress = NovelWebViewController.ChapterFraction(
                            chapterId = null,
                            fraction = fractionOf(offset, range, viewportExtent),
                        )
                        if (restored.value) currentOnProgress(percentOf(offset, range, viewportExtent))
                    }
                }
                webView = this
            }
        },
        update = { view ->
            // Set before the document that depends on it loads, so the very first measurement of a
            // paged chapter already reads the horizontal axis.
            view.paged = paged
            view.setBackgroundColor(backgroundColor)
        },
        onRelease = { view ->
            controller.detach()
            view.detachChapterBridge()
            view.onScroll = null
            view.onManualNavigation = null
            view.stopLoading()
            view.destroy()
        },
    )

    LaunchedEffect(webView, document) {
        val view = webView ?: return@LaunchedEffect

        restored.value = false
        pageFinished.value = false
        // The document being replaced measured some other chapter, or the same one at another size.
        controller.progress = null
        val chapterGeneration = view.beginChapterLoad()
        view.loadDataWithBaseURL(
            baseUrl,
            document.withChapterBridge(chapterGeneration, initialChapterId),
            "text/html",
            "utf-8",
            null,
        )

        pageFinished.first { it }

        // Content height is not final at onPageFinished — images and the book's own stylesheet are
        // still settling — so restoring there lands in the wrong place on a long chapter.
        val maxScroll = view.awaitStableMaxScroll()
        if (continuous && initialChapterId != null) {
            view.scrollToChapter(initialChapterId, initialPercent)
        } else if (maxScroll > 0 && initialPercent > 0) {
            view.seekTo(initialPercent)
        }
        restored.value = true
        // onScrollChanged only fires on a change, so a chapter opened at the top would leave the
        // status bar reading 1/1 until the first drag. Seed it from the settled measurement.
        controller.screens = NovelStatusLine.screens(view.scrollOffset, view.scrollRange, view.viewportExtent)
        if (!continuous) {
            controller.progress = NovelWebViewController.ChapterFraction(
                chapterId = null,
                fraction = fractionOf(view.scrollOffset, view.scrollRange, view.viewportExtent),
            )
        }
        // The reload dropped any highlighting, and a search result may be waiting for this chapter.
        controller.reapplyHighlight()

        // A chapter shorter than the viewport can never be scrolled, so it is complete on sight.
        if (maxScroll <= 0 && !continuous) currentOnProgress(100)
    }

    LaunchedEffect(webView, seekRequests) {
        val view = webView ?: return@LaunchedEffect
        seekRequests.collect { percent ->
            controller.trackManualProgress()
            if (view.maxScroll > 0) view.seekTo(percent)
        }
    }
}

/** Turns a percent through the chapter into the pixel offset that shows it. */
private fun NovelWebView.scrollTargetOf(percent: Int): Int =
    (maxScroll * percent / 100f).roundToInt().coerceIn(0, maxScroll)

/**
 * Jumps to a percent through the chapter, along whichever axis it is laid out on.
 *
 * A percent rather than a page index even while paged: the stored position then means the same in
 * both modes, so switching between them lands on the same words and no column of the database has
 * to change meaning.
 */
private fun NovelWebView.seekTo(percent: Int) {
    val target = scrollTargetOf(percent)
    if (paged) scrollTo(target, 0) else scrollTo(0, target)
}

/** Scroll position as a percent, guarding the division for content shorter than the viewport. */
internal fun percentOf(scrollY: Int, range: Int, viewportHeight: Int): Int =
    (fractionOf(scrollY, range, viewportHeight) * 100).roundToInt()

private fun fractionOf(scrollY: Int, range: Int, viewportHeight: Int): Float {
    val maxScroll = range - viewportHeight
    if (maxScroll <= 0) return 1f
    return (scrollY.toFloat() / maxScroll).coerceIn(0f, 1f)
}

/**
 * Waits for two consecutive identical measurements before trusting the scroll range, then returns
 * the furthest the content can scroll.
 */
private suspend fun NovelWebView.awaitStableMaxScroll(): Int {
    var previous = -1
    repeat(MAX_HEIGHT_POLLS) {
        val range = scrollRange
        if (range > 0 && range == previous) return maxScroll
        previous = range
        delay(HEIGHT_POLL_INTERVAL_MS)
    }
    return maxScroll
}

/**
 * The one place the reader steps outside Kotlin, and the terms it does so on.
 *
 * Two things cannot be had from Kotlin at any sane price: which titled section the viewport is in
 * while several share one document, and where in the DOM a queued utterance is. WebView's own
 * find-in-page was the script-free answer to the second and got it wrong — it searches the whole
 * document asynchronously, so a line of dialogue the book repeats highlighted whichever copy the
 * find cursor reached first. Naming the chapter and the block instead needs the DOM.
 *
 * So scripting is on in every mode, and the generated document's CSP is what makes that safe: it
 * admits one nonce-bearing script, which is ours, and refuses every script a book brings —
 * including the head the publisher-formatting document keeps verbatim.
 */
@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configure(backgroundColor: Int) {
    with(settings) {
        javaScriptEnabled = true
        domStorageEnabled = false
        // Everything the page may load comes through shouldInterceptRequest.
        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        blockNetworkLoads = true
        cacheMode = WebSettings.LOAD_NO_CACHE
        mediaPlaybackRequiresUserGesture = true
        // Font size is the zoom control.
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        textZoom = 100
    }
    setBackgroundColor(backgroundColor)
    overScrollMode = View.OVER_SCROLL_NEVER
    isHorizontalScrollBarEnabled = false
    // The view's own bar measures every chapter loaded around this one; NovelScrollIndicator
    // measures the chapter being read.
    isVerticalScrollBarEnabled = false
}

@SuppressLint("ClickableViewAccessibility")
private fun NovelWebView.attachTapDetector(
    onTapCell: (Int) -> Unit,
    onLongPress: () -> Boolean,
    onSwipe: (NovelReaderSwipe) -> Boolean,
    ignoreEdgeTaps: () -> Boolean,
    blockVerticalScroll: () -> Boolean,
    flingTurnsPage: () -> Boolean,
    turnPage: (pages: Int) -> Unit,
    tapImageEnabled: () -> Boolean,
    onImageTap: (String) -> Unit,
    pinchEnabled: () -> Boolean,
    onPinch: (Float) -> Unit,
    onEdgeDrag: (NovelTapGrid.Edge, Int) -> Boolean,
    onPastEdge: (forward: Boolean) -> Unit,
    onDrag: (distance: Float) -> Unit,
) {
    val density = resources.displayMetrics.density
    val minSwipeDistancePx = NovelReaderSwipe.MIN_DISTANCE_DP * density
    val edgeMarginPx = NovelTapGrid.EDGE_MARGIN_DP * density
    val edgeSwipeMarginPx = NovelTapGrid.EDGE_SWIPE_MARGIN_DP * density
    val edgeStepPx = NovelTapGrid.EDGE_SWIPE_STEP_DP * density
    val pastEdgePx = PAST_EDGE_DP * density

    val detector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {

            /** Travel not yet worth a whole step, carried on so a slow drag still moves evenly. */
            private var edgeCarry = 0f

            /** Travel spent scrolling once there is no page left to scroll. */
            private var pastEdgeCarry = 0f

            /** One chapter per gesture: the drag continues over the document that replaces this one. */
            private var pastEdgeSpent = false

            override fun onDown(e: MotionEvent): Boolean {
                edgeCarry = 0f
                pastEdgeCarry = 0f
                pastEdgeSpent = false
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                // The hit test reports whatever the last touch landed on, so an illustration can
                // claim its own tap before the grid underneath is ever consulted.
                val hit = hitTestResult
                // A picture in a chapter's comments is part of the card that opens the sheet, and
                // the viewer can only open the book's own pictures anyway.
                val commentMedia = hit.extra?.contains(NovelCommentPreview.MEDIA) == true
                if (tapImageEnabled() && !commentMedia) {
                    val onImage = hit.type == WebView.HitTestResult.IMAGE_TYPE ||
                        hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                    if (onImage) {
                        hit.extra?.let(onImageTap)
                        return false
                    }
                }
                // A link is the WebView's to follow. Turning the page or opening the menu as well
                // would land the reader somewhere other than where the link went.
                if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                ) {
                    return false
                }

                // An edge tap on a gesture-navigation phone is as likely to have been a missed
                // swipe, so a reader who asks for them to be ignored gets them ignored.
                if (ignoreEdgeTaps() && NovelTapGrid.isNearEdge(e.x, e.y, width, height, edgeMarginPx)) {
                    return false
                }
                onTapCell(NovelTapGrid.cellOf(e.x, e.y, width, height))
                return false
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (e1 == null || isSelecting) return false
                onDrag(max(abs(distanceX), abs(distanceY)))

                // Scrolling on when the page has run out carries on into the next chapter. Nothing
                // is consumed and nothing resists: it is an ordinary scroll that reached the end,
                // and the small carry is only there so resting against the end does not count.
                if (!pastEdgeSpent && abs(distanceY) > abs(distanceX)) {
                    val forward = distanceY > 0
                    val atEdge = if (forward) scrollOffset >= maxScroll else scrollOffset <= 0
                    if (!atEdge) {
                        pastEdgeCarry = 0f
                    } else {
                        pastEdgeCarry += distanceY
                        if (abs(pastEdgeCarry) >= pastEdgePx) {
                            pastEdgeSpent = true
                            onPastEdge(forward)
                        }
                    }
                }

                // Only a drag that began at an edge and is travelling mostly up or down. Anything
                // else is an ordinary scroll and is left entirely to the page.
                val edge = NovelTapGrid.edgeOf(e1.x, width, edgeSwipeMarginPx) ?: return false
                if (abs(distanceY) <= abs(distanceX)) return false

                edgeCarry += distanceY
                val steps = (edgeCarry / edgeStepPx).toInt()
                if (steps != 0) edgeCarry -= steps * edgeStepPx

                // Reported even when the travel was not yet a whole step, so that a drag the reader
                // has turned on keeps the page still for its whole length rather than only part.
                return onEdgeDrag(edge, steps)
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                // A selection handle being dragged across the page is a fling like any other, so
                // selection wins outright while it is up.
                if (e1 == null || isSelecting) return false
                val swipe = NovelReaderSwipe.of(e2.x - e1.x, e2.y - e1.y, minSwipeDistancePx)
                    ?: return false

                // A fling asked to turn the page claims the gesture outright. Running the swipe
                // binding as well would make one gesture do two things, and the reader has said
                // which of the two they meant.
                if (flingTurnsPage()) {
                    when (swipe) {
                        NovelReaderSwipe.RIGHT_TO_LEFT -> return true.also { turnPage(1) }
                        NovelReaderSwipe.LEFT_TO_RIGHT -> return true.also { turnPage(-1) }
                        else -> Unit
                    }
                }
                return onSwipe(swipe)
            }
        },
    )

    // A pinch commits once, when the fingers lift. A font size change rebuilds the document, so
    // acting on every step of the gesture would stutter the page the whole way through it.
    val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {

            private var scale = 1f

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!pinchEnabled()) return false
                scale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale *= detector.scaleFactor
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                onPinch(scale)
            }
        },
    )

    setOnTouchListener { _, event ->
        scaleDetector.onTouchEvent(event)
        val handled = detector.onTouchEvent(event)
        // A reader who has turned dragging off still has to be able to drag a selection handle, so
        // only the plain page drag is swallowed.
        val dragBlocked = blockVerticalScroll() &&
            !isSelecting &&
            event.actionMasked == MotionEvent.ACTION_MOVE
        // A pinch in progress must not also scroll the page. Everything else reports false and
        // leaves the WebView scrolling exactly as it did before.
        scaleDetector.isInProgress || handled || dragBlocked
    }
    // Consuming the long click is what suppresses the WebView's own text selection, so a binding
    // that means "leave selection alone" reports false and lets the default behaviour run.
    setOnLongClickListener { onLongPress() }
}

private fun novelWebViewClient(
    assetServer: () -> NovelEpubAssetServer?,
    onPageFinished: () -> Unit,
    onInternalLink: (String) -> Unit,
    onExternalLink: (String) -> Unit,
) = object : WebViewClient() {

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        return commentMediaResponse(view.context, request.url) ?: assetServer()?.handle(request.url)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        // A note the continuous document renamed is already on the page. Taken as an entry below,
        // it would name no chapter but the document's first, and reload there.
        request.url.fragment?.takeIf { it.startsWith(NovelReaderCss.FRAGMENT_PREFIX) }?.let { id ->
            view.evaluateJavascript("document.getElementById(${JSONObject.quote(id)})?.scrollIntoView();", null)
            return true
        }
        val url = request.url.toString()
        when {
            url.startsWith(VIRTUAL_ORIGIN) -> onInternalLink(url.removePrefix(VIRTUAL_ORIGIN))
            url.startsWith("http://") || url.startsWith("https://") -> onExternalLink(url)
            // Anything else — intents, file, javascript — is refused outright.
            else -> Unit
        }
        return true
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        onPageFinished()
    }
}

/**
 * Puts the reader's policy and its one script at the top of the generated document's head.
 *
 * Anchored on the charset rather than on the head tag itself, so the declaration stays inside
 * the thousand bytes a parser sniffs it in and the policy still lands ahead of the book’s own
 * head — which the publisher-formatting document keeps verbatim, and which the policy is what
 * makes safe.
 */
private fun String.withChapterBridge(generation: Int, chapterId: Long?): String = replaceFirst(
    CHARSET_META,
    "$CHARSET_META$CHAPTER_SECURITY\n<script nonce=\"$CHAPTER_SCRIPT_NONCE\">" +
        "const rectoLeafGeneration = $generation;\n" +
        "const rectoLeafChapterId = ${JSONObject.quote(chapterId?.toString().orEmpty())};\n" +
        "$NOVEL_SPEECH_SCRIPT\n$CHAPTER_OBSERVER_SCRIPT</script>\n",
)

private const val CHARSET_META = """<meta charset="utf-8">"""

private const val CHAPTER_INTERFACE = "RectoLeafChapterBridge"
private const val CHAPTER_SCRIPT_NONCE = "recto-leaf-reader"
private const val CHAPTER_SECURITY = """
    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data: https://novel.rectoleaf.invalid; media-src data: https://novel.rectoleaf.invalid; font-src https://novel.rectoleaf.invalid; style-src 'unsafe-inline' https://novel.rectoleaf.invalid; script-src 'nonce-recto-leaf-reader'">
"""

/**
 * Reports the titled section being read and accepts the commands that move the
 * window of loaded chapters around it: append, prepend, seek, keep and the comments under each. The
 * generated document's CSP permits this nonce-bearing script and refuses every script from book
 * content, so the bridge stays app-owned without depending on a recent WebView feature.
 */
private const val CHAPTER_OBSERVER_SCRIPT = """
    (() => {
      const chapters = () => Array.from(document.querySelectorAll('[data-leaf-chapter]'));
      let scheduled = false;

      /**
       * Which section is being read, which every measurement is relative to: the last one whose
       * title has reached the middle of the viewport. The top edge would only change chapters once
       * the whole title had scrolled away, long after the reader started on the new one.
       */
      const activeIn = all => {
        const probe = window.scrollY + window.innerHeight / 2;
        let position = 0;
        for (let i = 1; i < all.length && all[i].offsetTop <= probe; i++) position = i;
        return position;
      };

      /**
       * Changes the document and puts the page back over the same words.
       *
       * Adding or dropping a section above the reader moves everything below it by that section's
       * height, so the scroll offset is corrected by however far the anchor actually travelled.
       */
      const keepingPlace = (anchor, change) => {
        if (!anchor) { change(); return; }
        const before = anchor.getBoundingClientRect().top;
        change();
        window.scrollBy(0, anchor.getBoundingClientRect().top - before);
      };

      /**
       * Where a section's text ends: the next section, or its own comments where it has them. The
       * comments are not part of reading the chapter, so its progress is measured to just above them.
       */
      const endOf = (all, position) => {
        const chapter = all[position];
        const comments = chapter.querySelector(':scope > [data-leaf-comments]');
        if (comments) return comments.offsetTop;
        return position + 1 < all.length ? all[position + 1].offsetTop : chapter.offsetTop + chapter.offsetHeight;
      };

      const sectionOf = html => {
        const template = document.createElement('template');
        template.innerHTML = html.trim();
        const section = template.content.firstElementChild;
        if (!section) return null;
        const id = section.dataset.leafChapter;
        return chapters().some(it => it.dataset.leafChapter === id) ? null : section;
      };

      const report = () => {
        scheduled = false;
        const anchor = window.rectoLeafSpeech.firstVisible();
        if (anchor) RectoLeafChapterBridge.postMessage(JSON.stringify({
          type: 'anchor', generation: rectoLeafGeneration, ...anchor,
        }));
        const all = chapters();
        if (all.length === 0) return;
        const active = activeIn(all);
        // A last section shorter than the screen never reaches the top, so it would never be the
        // one reported. At the end of the document every section from the active one down has
        // been seen whole, so each is reported finished, the last one last.
        const atEnd = window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 1;
        const last = atEnd ? all.length - 1 : active;
        for (let position = active; position <= last; position++) {
          const chapter = all[position];
          const end = endOf(all, position);
          const travel = Math.max(1, end - chapter.offsetTop - window.innerHeight);
          const fraction = atEnd ? 1 : Math.max(0, Math.min(1, (window.scrollY - chapter.offsetTop) / travel));
          const range = Math.max(1, end - chapter.offsetTop);
          RectoLeafChapterBridge.postMessage(JSON.stringify({
            type: 'position',
            generation: rectoLeafGeneration,
            id: chapter.dataset.leafChapter,
            percent: Math.round(fraction * 100),
            fraction: fraction,
            offset: Math.max(0, Math.round(window.scrollY - chapter.offsetTop)),
            range: Math.round(range),
            viewport: Math.round(window.innerHeight),
          }));
        }
      };

      const scheduleReport = () => {
        if (scheduled) return;
        scheduled = true;
        window.requestAnimationFrame(report);
      };

      window.rectoLeafChapters = {
        command: value => {
          const command = JSON.parse(value);
          if (command.type === 'speech') {
            if (command.reveal) window.rectoLeafSpeech.reveal(command.position);
            else window.rectoLeafSpeech.highlight(command.position);
          } else if (command.type === 'append') {
            const section = sectionOf(command.html);
            if (section) document.body.appendChild(section);
            window.rectoLeafSpeech.retry();
          } else if (command.type === 'prepend') {
            const section = sectionOf(command.html);
            const all = chapters();
            if (section) {
              keepingPlace(all[activeIn(all)], () => {
                document.body.insertBefore(section, document.body.firstChild);
              });
            }
            window.rectoLeafSpeech.retry();
          } else if (command.type === 'scroll') {
            const all = chapters();
            const position = all.findIndex(it => it.dataset.leafChapter === command.id);
            if (position >= 0) {
              const chapter = all[position];
              const end = endOf(all, position);
              const travel = Math.max(0, end - chapter.offsetTop - window.innerHeight);
              window.scrollTo(0, chapter.offsetTop + travel * command.percent / 100);
            }
          } else if (command.type === 'comments') {
            // Any chapter's, as soon as its comments arrive, so one above the reader can grow: the
            // words on screen are held where they are, as they are when a chapter is added above.
            const all = chapters();
            const chapter = all.find(it => it.dataset.leafChapter === command.id);
            if (chapter) {
              keepingPlace(all[activeIn(all)], () => {
                chapter.querySelector(':scope > [data-leaf-comments]')?.remove();
                if (command.html) chapter.insertAdjacentHTML('beforeend', command.html);
              });
            }
          } else if (command.type === 'keep') {
            const all = chapters();
            const doomed = all.filter(it => !command.ids.includes(it.dataset.leafChapter));
            if (doomed.length > 0) {
              // The anchor has to be one of the survivors, so a window that has moved off the
              // section under the reader still measures against something that stays.
              const anchor = all.slice(activeIn(all)).find(it => !doomed.includes(it));
              keepingPlace(anchor, () => doomed.forEach(it => it.remove()));
            }
          }
          scheduleReport();
        },
      };

      // The script is injected into the head, so the body it observes and measures does not exist
      // yet. Starting before it does throws, and the first report never reaches the reader.
      const start = () => {
        RectoLeafChapterBridge.postMessage(JSON.stringify({type: 'ready', generation: rectoLeafGeneration}));
        window.addEventListener('scroll', scheduleReport, { passive: true });
        new ResizeObserver(scheduleReport).observe(document.body);
        report();
      };
      if (document.body) start(); else document.addEventListener('DOMContentLoaded', start);
    })();
"""

private const val MAX_HEIGHT_POLLS = 40
private const val HEIGHT_POLL_INTERVAL_MS = 50L

/**
 * Scrolling past the end of the text that carries on into the next chapter.
 *
 * Small on purpose: it is there so that resting against the end of a chapter is not mistaken for
 * asking for the next one, not to make the reader work for the page turn.
 */
private const val PAST_EDGE_DP = 24f

/** Longer than a fling runs on after the finger lifts. */
private const val FLING_MS = 2_000L
