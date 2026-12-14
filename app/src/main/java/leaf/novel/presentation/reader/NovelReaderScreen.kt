package leaf.novel.presentation.reader

import android.media.AudioManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import eu.kanade.presentation.components.RadioMenuItem
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import leaf.novel.presentation.reader.appbars.NovelBarButtons
import leaf.novel.presentation.reader.appbars.NovelReaderAppBars
import leaf.novel.presentation.reader.comments.NovelCommentsSheet
import leaf.novel.presentation.reader.comments.commentCountLabel
import leaf.novel.presentation.reader.comments.prefetchCommentMedia
import leaf.novel.presentation.reader.components.NovelChapterWebView
import leaf.novel.presentation.reader.components.NovelImageDialog
import leaf.novel.presentation.reader.components.NovelScrollIndicator
import leaf.novel.presentation.reader.components.NovelStatusBar
import leaf.novel.presentation.reader.components.NovelStatusBarHeight
import leaf.novel.presentation.reader.components.NovelTiltPageTurns
import leaf.novel.presentation.reader.components.NovelWebViewController
import leaf.novel.presentation.reader.settings.NovelReaderSettingsDialog
import leaf.novel.presentation.reader.settings.NovelReaderSettingsTab
import leaf.novel.presentation.reader.settings.NovelTextReplacementDialog
import leaf.novel.ui.reader.NovelDocumentChapter
import leaf.novel.ui.reader.NovelReaderCss
import leaf.novel.ui.reader.NovelReaderError
import leaf.novel.ui.reader.NovelReaderViewModel
import leaf.novel.ui.reader.NovelReadingTime
import leaf.novel.ui.reader.NovelSearchResult
import leaf.novel.ui.reader.NovelTextReplacements
import leaf.novel.ui.reader.comments.NovelCommentPreview
import leaf.novel.ui.reader.setting.NovelCustomTheme
import leaf.novel.ui.reader.setting.NovelReaderAction
import leaf.novel.ui.reader.setting.NovelReaderColors
import leaf.novel.ui.reader.setting.NovelReaderKey
import leaf.novel.ui.reader.setting.NovelReaderPreferences
import leaf.novel.ui.reader.setting.NovelReaderStyle
import leaf.novel.ui.reader.setting.NovelReaderSwipe
import leaf.novel.ui.reader.setting.NovelStatusBarTap
import leaf.novel.ui.reader.setting.NovelStatusPlacement
import leaf.novel.ui.reader.setting.NovelTapGrid
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.preference.toggle
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.clickableNoIndication
import tachiyomi.presentation.core.util.collectAsState
import kotlin.math.roundToInt

/**
 * The reader screen: a rolling chapter document in one WebView, with menu-on-tap chrome over it.
 *
 * Scrolling keeps one chapter behind and three ready ahead. Paged mode remains one chapter at a
 * time, because CSS columns and a vertically continuous document are mutually exclusive layouts.
 */
@Composable
fun NovelReaderScreen(
    viewModel: NovelReaderViewModel,
    onBack: () -> Unit,
    onOpenEntry: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    val novelTheme by viewModel.novelReaderPreferences.theme.collectAsState()
    val style = novelReaderStyle(
        preferences = viewModel.novelReaderPreferences,
        novelTextReplacements = viewModel.novelTextReplacements(),
    )
    // Resolved once and handed to the stylesheet, the WebView, the page behind it and the status
    // bar alike, so none of them can disagree about what colour the page is.
    val customColors = viewModel.novelReaderPreferences.customThemes.map { slot ->
        val background by slot.background.collectAsState()
        val foreground by slot.foreground.collectAsState()
        // Collected rather than read so that dragging a slider redraws the page under the dialog,
        // which is what makes the editor its own preview.
        if (background == NovelCustomTheme.UNSET) null else NovelReaderColors(background, foreground)
    }
    val colors = remember(novelTheme, customColors) { novelTheme.colors(customColors) }

    var settingsTab by remember { mutableStateOf<NovelReaderSettingsTab?>(null) }

    var additionalOptionsExpanded by remember { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    // The result last jumped to, while the reader can still step from it to the next.
    var searchResult by remember { mutableStateOf<NovelSearchResult?>(null) }
    var showComments by rememberSaveable { mutableStateOf(false) }
    // A look, not a mode: it lasts until it is turned off again and stores nothing.
    var publisherFormatting by remember { mutableStateOf(false) }
    var openImage by remember { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf<Uri?>(null) }
    var showSpeechControls by remember { mutableStateOf(false) }
    var showSpeechOptions by remember { mutableStateOf(false) }
    var confirmSpeech by remember { mutableStateOf(false) }
    var showTextReplacements by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Read here rather than in the coroutines below, which are not composable. A restore that
    // quietly did nothing would be the worst possible outcome right after a dialog promising to
    // replace every setting.
    val settingsSaved = stringResource(MR.strings.leaf_novel_reader_settings_saved)
    val settingsRestored = stringResource(MR.strings.leaf_novel_reader_settings_restored)
    val settingsFailed = stringResource(MR.strings.leaf_novel_reader_settings_failed)
    val speechUnavailable = stringResource(MR.strings.leaf_novel_reader_speech_unavailable)

    // Mihon's own document picker, so the file lands wherever the reader keeps things and no
    // storage permission is involved.
    val exportSettings = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SETTINGS_MIME_TYPE),
    ) { uri ->
        uri?.let {
            scope.launch {
                val saved = viewModel.exportSettings(it)
                snackbarHostState.showSnackbar(if (saved) settingsSaved else settingsFailed)
            }
        }
    }

    val pickSettings = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> confirmRestore = uri }
    val webViewController = remember { NovelWebViewController() }

    val chapter = state.currentChapter
    var documentStartChapterId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(state.isLoading) {
        if (!state.isLoading && documentStartChapterId == null) {
            documentStartChapterId = state.currentChapter?.id
        }
    }

    fun openChapter(index: Int, fromStart: Boolean = false) {
        val target = state.chapters.getOrNull(index) ?: return
        // A chapter asked for by name is the reader's own navigation: the speech this stops must
        // not pull the page back to the place it stopped.
        webViewController.trackManualProgress()
        // A document that already starts there is not rebuilt, so nothing else would move it.
        if (fromStart && !viewModel.novelReaderPreferences.paged.get() && target.id == documentStartChapterId) {
            webViewController.scrollToChapter(target.id)
        }
        documentStartChapterId = target.id
        viewModel.setCurrentChapter(index, fromStart = fromStart)
    }

    /** The chapter buttons: the next chapter from its title, which the bars would otherwise cover. */
    fun stepChapter(by: Int) {
        if (state.menuVisible) viewModel.toggleMenu()
        openChapter(state.currentIndex + by, fromStart = true)
    }

    fun hideSpeechControls() {
        showSpeechControls = false
        showSpeechOptions = false
        confirmSpeech = false
    }

    fun closeSpeechControls() {
        viewModel.stopSpeaking()
        hideSpeechControls()
    }

    fun openResult(result: NovelSearchResult) {
        val index = state.chapters.indexOfFirst { it.id == result.position.chapterId }
        if (index < 0) return
        searchResult = result
        viewModel.search.select(result)
        // Speech would take the page straight back to the line it is saying.
        closeSpeechControls()
        if (state.menuVisible) viewModel.toggleMenu()
        // Opening another chapter rebuilds the document unless it already starts there.
        val reload = index != state.currentIndex && result.position.chapterId != documentStartChapterId
        if (index != state.currentIndex) openChapter(index)
        webViewController.showMatch(result.position, afterLoad = reload)
    }

    // Manual reading and TTS both update the chapter's single tracked position in the ViewModel.
    val livePercent = chapter?.lastPageRead?.toInt()?.coerceIn(0, 100) ?: 0
    // Geometry is only used to seek speech when its explicit page-turn buttons are pressed.
    var visiblePercent by remember(chapter?.id) {
        mutableIntStateOf(chapter?.lastPageRead?.toInt()?.coerceIn(0, 100) ?: 0)
    }

    fun openSpeechControls() {
        showSpeechControls = true
        if (state.menuVisible) viewModel.toggleMenu()
    }

    fun requestSpeechStart() {
        openSpeechControls()
        if (viewModel.novelReaderPreferences.speechConfirmBeforeSpeak.get()) {
            confirmSpeech = true
        } else {
            viewModel.startSpeaking()
        }
    }

    fun turnSpeechPage(forward: Boolean) {
        val from = visiblePercent
        if (forward) webViewController.pageDown() else webViewController.pageUp()
        if (!state.speaking) return
        scope.launch {
            // A continuous document reports where it landed back through the page a frame later,
            // rather than from the scroll itself, so the restart waits for the page it turned to
            // instead of speaking the one it left.
            withTimeoutOrNull(SPEECH_PAGE_SETTLE_MS) {
                snapshotFlow { visiblePercent }.first { it != from }
            }
            viewModel.restartSpeaking(visiblePercent, state.speechPaused, webViewController.visibleSpeechAnchor)
        }
    }

    /**
     * What a tap on the page means while read-aloud is running.
     *
     * The deck covers the bottom of the page, so the first tap takes it away and leaves the voice
     * running over the text it was hiding. The second stops the voice being read over and brings
     * the deck back, which is where every other control is. Reports whether it took the tap, so
     * the reader's own tap zones go on working the moment speech is off.
     */
    fun performSpeechTap(): Boolean {
        if (!state.speaking) return false
        if (showSpeechControls) {
            showSpeechControls = false
        } else {
            if (!state.speechPaused) viewModel.toggleSpeechPlayback()
            showSpeechControls = true
        }
        return true
    }

    // Whether this novel's source serves comments, and whether the reader wants them offered.
    // Collected as the one flag rather than as the whole comment state: the sheet's own
    // recompositions have no business reaching the chapter behind it. Read before the dispatcher
    // below, which is the thing that has to honour it.
    val commentsAllowed by viewModel.novelReaderPreferences.commentsEnabled.collectAsState()
    val commentsSupported by remember(viewModel) {
        viewModel.comments.state
            .map { it.capabilities != null }
            .distinctUntilChanged()
    }.collectAsState(initial = false)
    val commentsOffered = commentsAllowed && commentsSupported
    val commentsPreview by viewModel.novelReaderPreferences.commentsPreview.collectAsState()

    // The one place an action becomes an effect. Taps bind to it here; keys and swipes follow.
    fun performAction(action: NovelReaderAction) {
        when (action) {
            NovelReaderAction.NONE -> Unit
            NovelReaderAction.OPTIONS_MENU -> viewModel.toggleMenu()
            NovelReaderAction.PAGE_UP -> webViewController.pageUp()
            NovelReaderAction.PAGE_DOWN -> webViewController.pageDown()
            NovelReaderAction.AUTO_SCROLL -> {
                val enabled = !state.autoScrolling
                if (enabled) {
                    closeSpeechControls()
                    if (state.menuVisible) viewModel.toggleMenu()
                }
                viewModel.setAutoScrolling(enabled)
            }
            NovelReaderAction.READING_RULER -> viewModel.novelReaderPreferences.readingRuler.toggle()
            NovelReaderAction.SHOW_CHAPTERS -> {
                // The whole height for the list, the page's bars out of its way.
                if (state.menuVisible) viewModel.toggleMenu()
                showChapters = true
            }
            // Gated here and not only where the button is drawn: the same action is also a tap
            // zone, a key, a swipe and a status-bar binding, and a sheet whose source serves no
            // comments draws nothing at all — leaving the reader with a tap that did nothing
            // visible and a flag that nothing would ever put back.
            NovelReaderAction.COMMENTS -> if (commentsOffered) {
                viewModel.comments.open()
                showComments = true
            }
            NovelReaderAction.BOOK_INFORMATION -> onOpenEntry()
            NovelReaderAction.SEARCH -> showSearch = true
            NovelReaderAction.DAY_NIGHT_MODE -> viewModel.toggleDayNightMode()
            NovelReaderAction.SCREEN_ORIENTATION -> viewModel.cycleOrientation()
            NovelReaderAction.CHANGE_THEME -> viewModel.cycleTheme()
            NovelReaderAction.PUBLISHER_FORMATTING -> publisherFormatting = !publisherFormatting
            NovelReaderAction.START_SPEAKING -> {
                openSpeechControls()
                if (!state.speaking) requestSpeechStart() else viewModel.resumeSpeaking()
            }
            NovelReaderAction.PAUSE_SPEAKING -> {
                viewModel.pauseSpeaking()
            }
            NovelReaderAction.TOGGLE_SPEECH -> {
                openSpeechControls()
                if (state.speaking) viewModel.toggleSpeechPlayback() else requestSpeechStart()
            }
            NovelReaderAction.STOP_SPEAKING -> closeSpeechControls()
            NovelReaderAction.PREVIOUS_SPEECH -> viewModel.seekSpeech(-1)
            NovelReaderAction.NEXT_SPEECH -> viewModel.seekSpeech(1)
            NovelReaderAction.VOLUME_UP, NovelReaderAction.VOLUME_DOWN -> context.getSystemService<AudioManager>()
                ?.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (action == NovelReaderAction.VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI,
                )
            NovelReaderAction.SPEED_READ -> {
                if (!state.speedReading) {
                    closeSpeechControls()
                    if (state.menuVisible) viewModel.toggleMenu()
                }
                viewModel.toggleSpeedReading(livePercent)
            }
            // The WebView starts selection on long press itself, so choosing it here means
            // leaving that gesture alone rather than doing something of our own with it.
            NovelReaderAction.TEXT_SELECTION -> Unit
            // The brightness slider lives on the visual page, so the action opens that page.
            NovelReaderAction.BRIGHTNESS, NovelReaderAction.VISUAL_OPTIONS ->
                settingsTab = NovelReaderSettingsTab.VISUAL
            NovelReaderAction.CONTROL_OPTIONS -> settingsTab = NovelReaderSettingsTab.CONTROL
            NovelReaderAction.MISCELLANEOUS -> settingsTab = NovelReaderSettingsTab.MISCELLANEOUS
            NovelReaderAction.ADVANCED_OPTIONS -> settingsTab = NovelReaderSettingsTab.ADVANCED
            NovelReaderAction.ADDITIONAL_OPTIONS -> {
                // The menu hangs off the bottom bar, so the bar has to be up for it to anchor to.
                viewModel.showMenu()
                additionalOptionsExpanded = true
            }
            NovelReaderAction.CLOSE -> onBack()
        }
    }

    // Bindings are read when the gesture happens rather than collected. Nothing on screen displays
    // one, so subscribing to all fourteen would be a dozen subscriptions with nothing to show.

    /** Runs a bound action, reporting whether it claimed the gesture. */
    fun performBinding(action: NovelReaderAction): Boolean {
        if (action == NovelReaderAction.NONE) return false
        performAction(action)
        return true
    }

    fun performLongPress(): Boolean {
        val action = viewModel.novelReaderPreferences.longTap.get()
        // Choosing text selection means leaving the WebView's own long press alone.
        if (action == NovelReaderAction.TEXT_SELECTION) return false
        return performBinding(action)
    }

    fun performEdgeDrag(edge: NovelTapGrid.Edge, steps: Int): Boolean {
        val preferences = viewModel.novelReaderPreferences
        val enabled = when (edge) {
            NovelTapGrid.Edge.LEFT -> preferences.edgeSwipeBrightness.get()
            NovelTapGrid.Edge.RIGHT -> preferences.edgeSwipeFontSize.get()
        }
        if (enabled && steps != 0) {
            when (edge) {
                NovelTapGrid.Edge.LEFT -> adjustBrightness(viewModel.readerPreferences, steps)
                NovelTapGrid.Edge.RIGHT -> adjustFontSize(preferences, steps)
            }
        }
        return enabled
    }

    /** Runs whatever one section of the mini status bar is bound to, for a tap or a long tap. */
    fun performStatusBarPress(placement: NovelStatusPlacement, longPress: Boolean) {
        val binding = NovelStatusBarTap.of(placement, longPress) ?: return
        performAction(viewModel.novelReaderPreferences.statusTaps.getValue(binding).get())
    }

    fun performPinch(scale: Float) {
        viewModel.novelReaderPreferences.fontSize.getAndSet {
            (it * scale).roundToInt().coerceIn(
                NovelReaderPreferences.MIN_FONT_SIZE,
                NovelReaderPreferences.MAX_FONT_SIZE,
            )
        }
    }

    // Keys are dispatched by the activity, which cannot reach the composition, so they arrive as
    // requests and are performed here alongside the taps.
    val currentAction by rememberUpdatedState<(NovelReaderAction) -> Unit>(::performAction)
    LaunchedEffect(viewModel) {
        viewModel.actions.collect { currentAction(it) }
    }

    // The expanded menu hangs off the chrome, so when it goes it goes with it; left set it would pop
    // open on its own the next time the bar came back. The tap that brings the bar back is also the
    // reader being done with the search result they jumped to.
    LaunchedEffect(state.menuVisible) {
        if (state.menuVisible) {
            webViewController.clearMatch()
            searchResult = null
        } else {
            additionalOptionsExpanded = false
        }
    }

    LaunchedEffect(state.speechUnavailable) {
        if (state.speechUnavailable) {
            hideSpeechControls()
            snackbarHostState.showSnackbar(speechUnavailable)
        }
    }

    // Notification, headset, timer and on-screen Stop all end the same speech state. Observe that
    // state instead of depending on the activity being resumed when an external command arrives.
    LaunchedEffect(state.speaking) {
        if (!state.speaking) hideSpeechControls()
    }

    BackHandler(enabled = showSpeechControls) {
        closeSpeechControls()
    }

    val autoScrollSpeed by viewModel.novelReaderPreferences.autoScrollSpeed.collectAsState()
    val readingRuler by viewModel.novelReaderPreferences.readingRuler.collectAsState()
    val publisherPreview by viewModel.novelReaderPreferences.publisherPreview.collectAsState()
    val showStatusBar by viewModel.novelReaderPreferences.showStatusBar.collectAsState()
    val speechPanelHeight = (
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp *
            SPEECH_PANEL_HEIGHT_FRACTION
        ).dp.coerceIn(MIN_SPEECH_PANEL_HEIGHT, MAX_SPEECH_PANEL_HEIGHT)
    val bottomPanelHeight = when {
        showSpeechControls -> speechPanelHeight
        state.speedReading -> SPEED_READ_PANEL_HEIGHT
        state.autoScrolling -> AUTO_SCROLL_PANEL_HEIGHT
        else -> 0.dp
    }
    val statusPlacements = viewModel.novelReaderPreferences.statusSlots
        .mapValues { (_, preference) -> preference.collectAsState().value }
    val disableTouchEdge by viewModel.novelReaderPreferences.disableTouchEdge.collectAsState()
    val pinchFontSize by viewModel.novelReaderPreferences.pinchFontSize.collectAsState()
    val tapImageToOpen by viewModel.novelReaderPreferences.tapImageToOpen.collectAsState()

    // Whichever buttons the reader has put on the bottom bar, resolved from their slots. A comments
    // button is dropped rather than disabled on a source that has none: the bar has six slots and
    // one that does nothing on this novel is worth more as the button beside it.
    val barButtons = NovelBarButtons.resolve(
        chosen = viewModel.novelReaderPreferences.barButtons.map { it.collectAsState().value },
        unavailable = if (commentsOffered) emptySet() else setOf(NovelReaderAction.COMMENTS),
    )

    // The paging settings stage 17 stored and left inert. The three that only mean anything to a
    // paged layout are gated on it below; keeping a line and the page-turn sound apply to page up
    // and page down in either mode, and are offered in either mode to match.
    val paged by viewModel.novelReaderPreferences.paged.collectAsState()
    val continuousChapters = !paged
    var documentPaged by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(paged) {
        if (documentPaged != null && documentPaged != paged) {
            documentStartChapterId = state.currentChapter?.id
        }
        documentPaged = paged
    }
    // Speech carries on into the next chapter by itself. A continuous document already holds that
    // chapter; a paged one holds only its own, so it is opened where the voice has gone.
    LaunchedEffect(paged, chapter?.id) {
        if (paged && documentStartChapterId != null && chapter != null && chapter.id != documentStartChapterId) {
            documentStartChapterId = chapter.id
        }
    }
    val keepOneLine by viewModel.novelReaderPreferences.keepOneLineWhenPaging.collectAsState()
    val pageTurnSound by viewModel.novelReaderPreferences.pageTurnSound.collectAsState()
    val disableVerticalScroll by viewModel.novelReaderPreferences.disableVerticalScroll.collectAsState()
    val flingToTurnPage by viewModel.novelReaderPreferences.flingHorizontallyToTurnPage.collectAsState()
    val tiltToTurnPage by viewModel.novelReaderPreferences.tiltToTurnPage.collectAsState()

    // One line of the page, in pixels, for the page turn to leave behind. The stylesheet's own
    // arithmetic, done here because only the view can turn it into a scroll distance.
    val density = LocalDensity.current.density
    val pageOverlapPx = if (keepOneLine) {
        (NovelReaderCss.lineHeightDp(style) * density).roundToInt()
    } else {
        0
    }

    // A tilt is a page turn only while paged mode and the setting are both on, so the sensor is
    // registered on exactly that condition and torn down with it.
    NovelTiltPageTurns(enabled = paged && tiltToTurnPage) { forward ->
        if (forward) webViewController.pageDown() else webViewController.pageUp()
    }

    // A short tick with a fractional step, carried between ticks, so even the slowest speed creeps
    // instead of jumping a whole pixel at a time. Scrolling through the view keeps progress
    // recording, because it reports position from the same callback a finger drives.
    LaunchedEffect(state.autoScrolling, autoScrollSpeed) {
        if (!state.autoScrolling) return@LaunchedEffect

        val perTick = autoScrollSpeed * AUTO_SCROLL_PX_PER_STEP * AUTO_SCROLL_TICK_MS / 1000f
        var carry = 0f
        while (true) {
            delay(AUTO_SCROLL_TICK_MS)
            if (!webViewController.canScrollDown) {
                viewModel.setAutoScrolling(false)
                break
            }
            carry += perTick
            val step = carry.toInt()
            if (step > 0) {
                webViewController.scrollBy(step)
                carry -= step
            }
        }
    }

    val seekRequests = remember {
        MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    // Follow the location queued with the voice, independently of the visible chapter.
    LaunchedEffect(state.speaking, state.speechPosition) {
        val position = state.speechPosition
        if (state.speaking && position != null) {
            webViewController.highlightSpeech(position)
        } else {
            webViewController.clearSpeechHighlight(stoppedAt = position)
        }
    }

    // The same shape as auto scroll: one tick, one step. The page follows underneath so that
    // leaving the mode leaves the reader at the phrase they stopped on rather than where they
    // started, which is what makes the position it records honest.
    val speedReadWpm by viewModel.novelReaderPreferences.speedReadWpm.collectAsState()
    val speedReadChunk by viewModel.novelReaderPreferences.speedReadChunk.collectAsState()
    LaunchedEffect(state.speedReading, speedReadWpm, speedReadChunk) {
        if (!state.speedReading) return@LaunchedEffect

        val perPhrase = MILLIS_PER_MINUTE * speedReadChunk / speedReadWpm.coerceAtLeast(1)
        while (true) {
            delay(perPhrase.toLong())
            viewModel.advanceSpeedReading()
            val percent = (viewModel.speedReadFraction() * 100).roundToInt()
            if (continuousChapters) {
                state.currentChapter?.id?.let { webViewController.scrollToChapter(it, percent) }
            } else {
                seekRequests.tryEmit(percent)
            }
        }
    }

    // The page's own measurement while it is of the open chapter. Speech moves the page with it,
    // so the two only part where the page has not reported yet.
    fun chapterFraction(chapterId: Long): Float = webViewController.progress
        ?.takeIf { it.chapterId == null || it.chapterId == chapterId }
        ?.fraction
        ?: (livePercent / 100f)

    val statusBar: @Composable (NovelReaderColors) -> Unit = { barColors ->
        if (chapter != null) {
            NovelStatusBar(
                placements = statusPlacements,
                chapterName = chapter.name,
                chapterNumber = state.currentIndex + 1,
                chapterCount = state.chapters.size,
                chapterPercent = livePercent,
                chapterFraction = { chapterFraction(chapter.id) },
                screens = webViewController.screens,
                minutesRemaining = NovelReadingTime.minutesRemaining(state.chapterWords, livePercent),
                colors = barColors,
                onTap = { performStatusBarPress(it, longPress = false) },
                onLongTap = { performStatusBarPress(it, longPress = true) },
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(colors.background)),
    ) {
        when {
            state.isLoading -> {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
            state.error != null -> {
                NovelReaderErrorMessage(
                    error = state.error!!,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(MaterialTheme.padding.large),
                )
            }
            else -> {
                val startIndex = state.chapters.indexOfFirst { it.id == documentStartChapterId }
                if (chapter != null && startIndex >= 0) {
                    val contentInset = bottomPanelHeight.takeIf { it > 0.dp }
                        ?: NovelStatusBarHeight.takeIf { showStatusBar }
                        ?: 0.dp
                    key(documentStartChapterId, paged) {
                        ChapterContent(
                            viewModel = viewModel,
                            startIndex = startIndex,
                            // The bar is permanent where the indicators it replaced were a floating
                            // label, so the page gives up the space rather than running underneath it.
                            bottomInset = contentInset,
                            publisherFormatting = publisherFormatting,
                            style = style,
                            colors = colors,
                            commentPreview = commentsOffered && commentsPreview,
                            percentRead = livePercent,
                            onPercentChange = { visiblePercent = it },
                            speechChapterId = state.speechPosition?.chapterId,
                            seekRequests = seekRequests,
                            controller = webViewController,
                            ignoreEdgeTaps = disableTouchEdge,
                            paged = paged,
                            pageOverlapPx = pageOverlapPx,
                            pageTurnSound = pageTurnSound,
                            // Paged-only, and gated here as well as hidden in the settings: a reader
                            // who turned dragging off while paged and then left paged mode would
                            // otherwise be stuck on a page they cannot scroll, with the checkbox that
                            // would undo it no longer on screen.
                            blockVerticalScroll = paged && disableVerticalScroll,
                            flingTurnsPage = paged && flingToTurnPage && !state.speaking,
                            tapImageEnabled = tapImageToOpen,
                            onImageTap = { openImage = it },
                            pinchEnabled = pinchFontSize,
                            onPinch = ::performPinch,
                            onEdgeDrag = ::performEdgeDrag,
                            // A continuous document already carries on into the chapter on either
                            // side, so the drag scrolls into it. Only a paged one has to be opened.
                            onSpeechBeyondWindow = { documentStartChapterId = it },
                            onPastEdge = { forward ->
                                if (paged) openChapter(state.currentIndex + if (forward) 1 else -1)
                            },
                            onChapterChange = { index, percent ->
                                if (!state.speaking && webViewController.tracksScrollProgress &&
                                    state.currentIndex != index
                                ) {
                                    viewModel.setCurrentChapter(index, continuous = true)
                                }
                                visiblePercent = percent
                            },
                            onTapCell = { cell ->
                                val binding = viewModel.novelReaderPreferences.tapZones[cell]
                                if (binding.isSet() || !performSpeechTap()) {
                                    performAction(binding.get())
                                }
                            },
                            onSwipe = { swipe ->
                                val binding = viewModel.novelReaderPreferences.swipes.getValue(swipe)
                                val horizontal = swipe == NovelReaderSwipe.LEFT_TO_RIGHT ||
                                    swipe == NovelReaderSwipe.RIGHT_TO_LEFT
                                // Speech's stop gesture takes precedence over ordinary swipe bindings.
                                if (horizontal && state.speaking) {
                                    closeSpeechControls()
                                    true
                                } else {
                                    performBinding(binding.get())
                                }
                            },
                            onLongPress = ::performLongPress,
                            onInternalLink = { entry ->
                                if (entry == NovelCommentPreview.ENTRY) {
                                    performAction(NovelReaderAction.COMMENTS)
                                } else {
                                    viewModel.chapterIndexByEntry(entry)?.let(::openChapter)
                                }
                            },
                            onExternalLink = { uriHandler.openUri(it) },
                        )
                    }
                    NovelScrollIndicator(
                        scrolls = { webViewController.dragScrolls },
                        fraction = { chapterFraction(chapter.id) },
                        screens = { webViewController.screens.total },
                        color = Color(colors.foreground),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .fillMaxHeight()
                            .padding(bottom = contentInset),
                    )
                }
            }
        }

        // The chrome takes this space when it is up, so the bar follows the same rule the floating
        // indicators it replaced did and stays out of the way of the bottom bar. There has to be a
        // chapter as well: every item but the clock and the battery would read as zero without one,
        // under a spinner or an error message.
        if (
            showStatusBar &&
            !state.menuVisible &&
            bottomPanelHeight == 0.dp &&
            chapter != null
        ) {
            Box(modifier = Modifier.align(Alignment.BottomCenter)) { statusBar(colors) }
        }

        ContentOverlay(
            state = state,
            novelReaderPreferences = viewModel.novelReaderPreferences,
            readerPreferences = viewModel.readerPreferences,
        )

        // Over the page rather than rewriting it, so leaving the mode puts the chapter back
        // untouched. Any tap leaves: a mode that takes the whole screen has to be escapable
        // without remembering how it was entered.
        viewModel.speedReadPhrase?.let { phrase ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(colors.background))
                    .clickableNoIndication { viewModel.stopSpeedReading() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = phrase,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color(colors.foreground),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.large),
                )
            }
        }

        // Decoration only. It takes no pointer input, so scrolling, tapping and long-press
        // selection all carry on underneath the band.
        if (readingRuler) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(READING_RULER_HEIGHT)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = READING_RULER_ALPHA)),
            )
        }

        if (showSpeechControls) {
            val panelColors = NovelReaderColors(
                background = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb(),
                foreground = MaterialTheme.colorScheme.onSurface.toArgb(),
            )
            NovelSpeechPanel(
                speaking = state.speaking,
                paused = state.speechPaused,
                index = state.speechIndex,
                count = state.speechCount,
                // A continuous document runs out at the ends of the loaded window rather than at
                // the ends of the chapter, which is what the screen count measures.
                previousPageEnabled = if (continuousChapters) {
                    webViewController.canScrollUp
                } else {
                    webViewController.screens.current > 1
                },
                nextPageEnabled = if (continuousChapters) {
                    webViewController.canScrollDown
                } else {
                    webViewController.screens.current < webViewController.screens.total
                },
                preferences = viewModel.novelReaderPreferences,
                onPlayPause = { performAction(NovelReaderAction.TOGGLE_SPEECH) },
                onPrevious = { performAction(NovelReaderAction.PREVIOUS_SPEECH) },
                onNext = { performAction(NovelReaderAction.NEXT_SPEECH) },
                onPreviousPage = { turnSpeechPage(forward = false) },
                onNextPage = { turnSpeechPage(forward = true) },
                onStop = { performAction(NovelReaderAction.STOP_SPEAKING) },
                onSettings = { showSpeechOptions = true },
                onSettingsChanged = viewModel::applySpeechSettings,
                // Drawn as part of the panel rather than the page, so the two read as one deck.
                footer = if (showStatusBar && chapter != null) {
                    { statusBar(panelColors) }
                } else {
                    null
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(speechPanelHeight),
            )
        }

        if (state.autoScrolling) {
            NovelAutoScrollPanel(
                preferences = viewModel.novelReaderPreferences,
                onStop = { viewModel.setAutoScrolling(false) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(AUTO_SCROLL_PANEL_HEIGHT),
            )
        }

        if (state.speedReading) {
            NovelSpeedReadPanel(
                preferences = viewModel.novelReaderPreferences,
                onStop = viewModel::stopSpeedReading,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(SPEED_READ_PANEL_HEIGHT),
            )
        }

        NovelReaderAppBars(
            visible = state.menuVisible && !showSpeechControls,
            novelTitle = state.manga?.title,
            chapterTitle = chapter?.name,
            navigateUp = onBack,
            onClickTopAppBar = onOpenEntry,
            bookmarked = chapter?.bookmark == true,
            onToggleBookmarked = viewModel::toggleBookmark,
            onPreviousChapter = { stepChapter(-1) },
            enabledPrevious = state.currentIndex > 0,
            onNextChapter = { stepChapter(1) },
            enabledNext = state.currentIndex < state.chapters.lastIndex,
            percentRead = livePercent,
            onPercentChange = { percent ->
                if (continuousChapters) {
                    chapter?.id?.let { webViewController.scrollToChapter(it, percent) }
                } else {
                    seekRequests.tryEmit(percent)
                }
            },
            barButtons = barButtons,
            onAction = ::performAction,
            additionalOptionsExpanded = additionalOptionsExpanded,
            onAdditionalOptionsExpandedChange = { additionalOptionsExpanded = it },
            additionalOptions = { dismiss ->
                AdditionalOptions(
                    commentsOffered = commentsOffered,
                    autoScrolling = state.autoScrolling,
                    readingRuler = readingRuler,
                    publisherPreview = publisherPreview,
                    publisherFormatting = publisherFormatting,
                    speaking = state.speaking,
                    speechUnavailable = state.speechUnavailable,
                    speedReading = state.speedReading,
                    onEditTextReplacements = {
                        dismiss()
                        showTextReplacements = true
                    },
                    onSelect = { action ->
                        dismiss()
                        performAction(action)
                    },
                )
            },
            between = {
                NovelChapterDrawer(
                    visible = showChapters,
                    manga = state.manga,
                    chapters = state.chapters,
                    currentIndex = state.currentIndex,
                    colors = colors,
                    onSelectChapter = { index ->
                        // Straight into the text, as the chapter buttons go, rather than under the bars.
                        if (state.menuVisible) viewModel.toggleMenu()
                        openChapter(index)
                    },
                    onDismissRequest = { showChapters = false },
                )
            },
        )

        searchResult?.let { shown ->
            val results by viewModel.search.state.collectAsState()
            NovelSearchNavigator(
                results = results.results,
                current = shown,
                onOpen = ::openResult,
                onShowList = { showSearch = true },
                onClose = {
                    searchResult = null
                    webViewController.clearMatch()
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPanelHeight + NovelStatusBarHeight + 12.dp)
                    .navigationBarsPadding(),
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = bottomPanelHeight)
                .navigationBarsPadding(),
        )
    }

    settingsTab?.let { tab ->
        NovelReaderSettingsDialog(
            initialTab = tab,
            novelReaderPreferences = viewModel.novelReaderPreferences,
            readerPreferences = viewModel.readerPreferences,
            resolvedColors = colors,
            onExportSettings = {
                settingsTab = null
                exportSettings.launch(SETTINGS_FILE_NAME)
            },
            onImportSettings = {
                settingsTab = null
                pickSettings.launch(arrayOf(SETTINGS_MIME_TYPE))
            },
            onDismissRequest = { settingsTab = null },
        )
    }

    if (showSpeechOptions) {
        NovelSpeechOptionsDialog(
            preferences = viewModel.novelReaderPreferences,
            onSettingsChanged = viewModel::applySpeechSettings,
            onTimerChanged = viewModel::applySpeechTimer,
            onDivisionChanged = {
                if (state.speaking) viewModel.restartSpeaking(livePercent, state.speechPaused)
            },
            onDismissRequest = { showSpeechOptions = false },
        )
    }

    if (showTextReplacements) {
        val chapterText by produceState<String?>(null) { value = viewModel.currentChapterText() }
        NovelTextReplacementDialog(
            chapterText = chapterText,
            appWideRules = viewModel.novelReaderPreferences.textReplacements.get(),
            novelRules = viewModel.novelTextReplacements(),
            onDismissRequest = { showTextReplacements = false },
            onSaveAppWide = viewModel.novelReaderPreferences.textReplacements::set,
            onSaveNovel = viewModel::setNovelTextReplacements,
        )
    }

    if (confirmSpeech) {
        AlertDialog(
            onDismissRequest = { confirmSpeech = false },
            text = { Text(stringResource(MR.strings.leaf_novel_reader_speech_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSpeech = false
                        viewModel.startSpeaking()
                    },
                ) {
                    Text(stringResource(MR.strings.leaf_novel_action_speak))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSpeech = false }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    // Restoring overwrites every reader setting at once, which is the one irreversible thing on
    // this menu — so it asks first.
    confirmRestore?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text(stringResource(MR.strings.leaf_novel_action_import_settings)) },
            text = { Text(stringResource(MR.strings.leaf_novel_reader_import_settings_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRestore = null
                        scope.launch {
                            val restored = viewModel.importSettings(uri)
                            snackbarHostState.showSnackbar(if (restored) settingsRestored else settingsFailed)
                        }
                    },
                ) {
                    Text(stringResource(MR.strings.action_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestore = null }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    openImage?.let { url ->
        NovelImageDialog(
            url = url,
            loadBytes = viewModel::imageBytes,
            onDismissRequest = { openImage = null },
        )
    }

    if (showComments) {
        NovelCommentsSheet(
            comments = viewModel.comments,
            preferences = viewModel.novelReaderPreferences,
            onDismissRequest = { showComments = false },
        )
    }

    if (showSearch) {
        val downloading by viewModel.searchDownloads.collectAsState()
        NovelSearchSheet(
            search = viewModel.search,
            currentIndex = state.currentIndex,
            downloading = downloading,
            onDownload = viewModel::downloadForSearch,
            onSelect = { result ->
                showSearch = false
                openResult(result)
            },
            onDismissRequest = { showSearch = false },
        )
    }
}

@Composable
private fun ChapterContent(
    viewModel: NovelReaderViewModel,
    startIndex: Int,
    bottomInset: Dp,
    publisherFormatting: Boolean,
    style: NovelReaderStyle,
    colors: NovelReaderColors,
    /** Whether the chapter's top comments go under its last line. */
    commentPreview: Boolean,
    percentRead: Int,
    onPercentChange: (Int) -> Unit,
    speechChapterId: Long?,
    seekRequests: Flow<Int>,
    controller: NovelWebViewController,
    ignoreEdgeTaps: Boolean,
    paged: Boolean,
    pageOverlapPx: Int,
    pageTurnSound: Boolean,
    blockVerticalScroll: Boolean,
    flingTurnsPage: Boolean,
    tapImageEnabled: Boolean,
    onImageTap: (String) -> Unit,
    pinchEnabled: Boolean,
    onPinch: (Float) -> Unit,
    onEdgeDrag: (NovelTapGrid.Edge, Int) -> Boolean,
    onPastEdge: (forward: Boolean) -> Unit,
    onSpeechBeyondWindow: (chapterId: Long) -> Unit,
    onChapterChange: (index: Int, percent: Int) -> Unit,
    onTapCell: (Int) -> Unit,
    onLongPress: () -> Boolean,
    onSwipe: (NovelReaderSwipe) -> Boolean,
    onInternalLink: (String) -> Unit,
    onExternalLink: (String) -> Unit,
) {
    val assetServer = remember(viewModel) { viewModel.assetServer() }
    val continuous = !paged
    // Mihon's own setting, read once per viewer the way its webtoon viewer reads it.
    val hideThreshold = remember(viewModel) { viewModel.readerPreferences.readerHideThreshold.get().threshold }

    // Bumped by Retry. Choosing the same chapter again leaves the key alone, so nothing else would
    // fetch a chapter that failed.
    var attempt by remember(startIndex) { mutableIntStateOf(0) }
    val loaded by produceState<NovelReaderViewModel.LoadedChapter?>(initialValue = null, startIndex, attempt) {
        value = null
        value = viewModel.loadedChapter(startIndex)
    }

    val result = loaded?.content
    val chapterContent = result?.getOrNull()
    when {
        loaded == null -> {
            Box(modifier = Modifier.fillMaxSize()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }
        chapterContent == null -> {
            // The page is what a tap opens the menu from, and there is no page: the error takes
            // the tap instead, or the only way out would be Back.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickableNoIndication(onClick = viewModel::toggleMenu),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(MaterialTheme.padding.large),
                ) {
                    NovelReaderErrorMessage(error = NovelReaderError.CHAPTER_MISSING)
                    TextButton(onClick = { attempt++ }) {
                        Text(stringResource(MR.strings.action_retry))
                    }
                }
            }
        }
        else -> {
            val first = loaded!!
            val firstPage = remember(first.chapter.id, chapterContent) {
                NovelDocumentChapter(first.chapter.id, first.chapter.name, chapterContent)
            }
            val loadedPages = remember(startIndex) { mutableListOf(firstPage) }
            // The sections in the document, for the comments written under each.
            val sections = remember(startIndex) { MutableStateFlow(listOf(firstPage.id)) }
            var activeIndex by remember(startIndex) { mutableIntStateOf(startIndex) }
            // Not keyed on the colours: a theme change is swapped into the open page below,
            // where rebuilding the document would reload it.
            val document = remember(firstPage, style, publisherFormatting, continuous) {
                if (continuous) {
                    NovelReaderCss.continuousDocument(
                        loadedPages.toList(),
                        style,
                        colors,
                        publisherFormatting,
                    )
                } else {
                    NovelReaderCss.document(
                        chapterContent,
                        style,
                        colors,
                        publisherFormatting,
                        first.chapter.name,
                    )
                }
            }

            // The two colours are all a theme is, and the stylesheet is the only place they live,
            // so rewriting it repaints the page where a reload would blank it and seek back. This is
            // the text reader's version of Mihon recolouring its container and being done.
            LaunchedEffect(colors, style, publisherFormatting) {
                controller.applyStylesheet(NovelReaderCss.stylesheet(style, colors, publisherFormatting))
            }

            // While speech owns the location, the window is centred on speech rather than on the
            // page, whose reports would drag it back to where the page was left. The page follows
            // speech only while the reader is composed, so speech that ran on with the screen off
            // can be many chapters past the window: rolling the window there would fetch every
            // chapter in between first, so the document is opened at speech's chapter instead, as
            // a paged one is.
            LaunchedEffect(speechChapterId, continuous) {
                if (!continuous || speechChapterId == null || controller.tracksScrollProgress) return@LaunchedEffect
                if (loadedPages.none { it.id == speechChapterId }) {
                    onSpeechBeyondWindow(speechChapterId)
                    return@LaunchedEffect
                }
                val index = viewModel.state.value.chapters.indexOfFirst { it.id == speechChapterId }
                if (index >= 0) activeIndex = index
            }

            // As soon as the active section changes, the window of loaded chapters moves with it.
            // Both ends change the DOM in place and correct the scroll offset by however far they
            // moved it, so the words on screen stay where they are. A section is built off the main
            // thread: parsing a whole chapter there froze the page for half a second at every
            // chapter boundary, and the finger's travel meanwhile landed as one jump.
            LaunchedEffect(activeIndex, continuous, style, publisherFormatting) {
                if (!continuous) return@LaunchedEffect
                val chapters = viewModel.state.value.chapters
                val first = (activeIndex - CHAPTERS_BEHIND).coerceAtLeast(0)
                val last = (activeIndex + NovelReaderViewModel.PRELOAD_CHAPTER_COUNT)
                    .coerceAtMost(chapters.lastIndex)

                for (index in chapters.indexOfFirst { it.id == loadedPages.last().id } + 1..last) {
                    val page = viewModel.documentChapter(index) ?: break
                    val section = withContext(Dispatchers.Default) {
                        NovelReaderCss.chapterSection(page, style, colors, publisherFormatting)
                    }
                    loadedPages += page
                    controller.appendChapter(section)
                    sections.value = loadedPages.map { it.id }
                }
                // Downwards, so the chapter the reader is about to scroll back into is the first
                // to arrive. Without one above, reading back off the top has nothing to read.
                for (index in chapters.indexOfFirst { it.id == loadedPages.first().id } - 1 downTo first) {
                    val page = viewModel.documentChapter(index) ?: break
                    val section = withContext(Dispatchers.Default) {
                        NovelReaderCss.chapterSection(page, style, colors, publisherFormatting)
                    }
                    loadedPages.add(0, page)
                    controller.prependChapter(section)
                    sections.value = loadedPages.map { it.id }
                }

                val window = chapters.subList(first, last + 1).mapTo(mutableSetOf()) { it.id }
                if (loadedPages.any { it.id !in window }) {
                    loadedPages.removeAll { it.id !in window }
                    controller.keepChapters(loadedPages.map { it.id })
                    sections.value = loadedPages.map { it.id }
                    viewModel.trimChapterCache(activeIndex)
                }
            }

            // Each chapter's top comments under its last line, as Webnovel sets them, written in as
            // soon as that chapter's comments arrive: the same fetch the sheet draws from. Collected
            // rather than read as state, so a page of comments landing writes into the document and
            // never recomposes it. Again for every document: a rebuilt one has lost what was written.
            val context = LocalContext.current
            val commentLabels = NovelCommentPreview.Labels(
                title = stringResource(MR.strings.leaf_novel_comments),
                count = { commentCountLabel(context, it) },
                viewAll = stringResource(MR.strings.leaf_novel_comments_view_all),
                load = stringResource(MR.strings.leaf_novel_comments_load),
                spoiler = stringResource(MR.strings.leaf_novel_comments_spoiler),
                replies = { count ->
                    if (count == 1) {
                        context.stringResource(MR.strings.leaf_novel_comments_one_reply, count)
                    } else {
                        context.stringResource(MR.strings.leaf_novel_comments_replies, count)
                    }
                },
            )
            val showAvatars by viewModel.novelReaderPreferences.commentsShowAvatars.collectAsState()
            // Every picture and avatar fetched as its page of comments lands, preview or not, so the
            // sheet and the preview draw from the cache rather than each starting its own fetch. Off
            // the main thread: finding them parses every comment, and doing that there each time a
            // chapter's comments changed froze the page for most of a second at every chapter turn.
            LaunchedEffect(showAvatars) {
                val seen = HashSet<String>()
                withContext(Dispatchers.Default) {
                    viewModel.comments.chapters.collect { threads ->
                        threads.values.forEach {
                            prefetchCommentMedia(context, it.roots, showAvatars, viewModel.comments::referer, seen)
                        }
                    }
                }
            }
            LaunchedEffect(document, continuous, commentPreview, showAvatars) {
                if (!continuous) return@LaunchedEffect
                if (!commentPreview) {
                    loadedPages.forEach { controller.showComments(it.id, "") }
                    return@LaunchedEffect
                }
                val spoilerGuard = viewModel.novelReaderPreferences.commentsSpoilerGuard
                // What each section was last given, so a page landing in one chapter rewrites only that one.
                val written = HashMap<Long, String>()
                combine(viewModel.comments.chapters, sections) { threads, ids ->
                    ids to ids.mapNotNull { id ->
                        threads[id]?.let {
                            NovelCommentPreview.html(
                                it,
                                commentLabels,
                                spoilerGuard.get(),
                                showAvatars,
                                viewModel.comments::referer,
                                viewModel.comments::siteName,
                            ) { comment -> viewModel.comments.previewCounts(id, comment) }
                        }
                            ?.let { id to it }
                    }
                }
                    .flowOn(Dispatchers.Default)
                    .collect { (ids, previews) ->
                        // A section that left the document took its preview with it.
                        written.keys.retainAll(ids.toSet())
                        previews.forEach { (id, html) ->
                            if (written.put(id, html) != html) controller.showComments(id, html)
                        }
                    }
            }

            NovelChapterWebView(
                document = document,
                baseUrl = chapterContent.baseUrl.orEmpty(),
                initialPercent = percentRead,
                continuous = continuous,
                initialChapterId = viewModel.state.value.chapters.getOrNull(activeIndex)?.id
                    ?: first.chapter.id,
                onChapterProgress = { chapterId, percent ->
                    val index = viewModel.state.value.chapters.indexOfFirst { it.id == chapterId }
                    if (index < 0) return@NovelChapterWebView
                    if (controller.tracksScrollProgress || speechChapterId == null) activeIndex = index
                    onChapterChange(index, percent)
                    if (controller.tracksScrollProgress) viewModel.reportProgress(chapterId, percent)
                },
                onReadingPosition = viewModel::reportVisiblePosition,
                seekRequests = seekRequests,
                assetServer = assetServer,
                backgroundColor = colors.background,
                onProgress = {
                    onPercentChange(it)
                    if (controller.tracksScrollProgress) viewModel.reportProgress(first.chapter.id, it)
                },
                controller = controller,
                ignoreEdgeTaps = ignoreEdgeTaps,
                paged = paged,
                pageOverlapPx = pageOverlapPx,
                pageTurnSound = pageTurnSound,
                blockVerticalScroll = blockVerticalScroll,
                flingTurnsPage = flingTurnsPage,
                tapImageEnabled = tapImageEnabled,
                onImageTap = onImageTap,
                pinchEnabled = pinchEnabled,
                onPinch = onPinch,
                onEdgeDrag = onEdgeDrag,
                onPastEdge = onPastEdge,
                onTapCell = onTapCell,
                onLongPress = onLongPress,
                onSwipe = onSwipe,
                onInternalLink = onInternalLink,
                onExternalLink = onExternalLink,
                // A drag past the threshold puts the chrome away, as in Mihon's webtoon viewer.
                onDrag = { distance ->
                    if (distance > hideThreshold && viewModel.state.value.menuVisible) viewModel.toggleMenu()
                },
                // System insets keep the chapter out of the device bars. Vertical reader margins
                // live here instead of on the HTML body so they remain visible throughout a
                // scrolling chapter, not only at its first and last line.
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(
                        top = NovelReaderCss.marginDp(style.marginTop).dp,
                        bottom = bottomInset + NovelReaderCss.marginDp(style.marginBottom).dp,
                    ),
            )
        }
    }
}

/**
 * One fetched chapter as a section of the rolling document, or null if it could not be fetched.
 *
 * A chapter that will not load ends the window rather than leaving a hole in it: the section it
 * would have filled is where the reader would otherwise scroll straight from one chapter into
 * another that is not the next one.
 */
private suspend fun NovelReaderViewModel.documentChapter(index: Int): NovelDocumentChapter? {
    val loaded = loadedChapter(index) ?: return null
    val content = loaded.content.getOrNull() ?: return null
    return NovelDocumentChapter(loaded.chapter.id, loaded.chapter.name, content)
}

@Composable
private fun ContentOverlay(
    state: NovelReaderViewModel.State,
    novelReaderPreferences: NovelReaderPreferences,
    readerPreferences: ReaderPreferences,
) {
    val bluelight by novelReaderPreferences.bluelight.collectAsState()
    val bluelightIntensity by novelReaderPreferences.bluelightIntensity.collectAsState()

    val colorOverlayEnabled by readerPreferences.colorFilter.collectAsState()
    val colorOverlay by readerPreferences.colorFilterValue.collectAsState()
    val colorOverlayMode by readerPreferences.colorFilterMode.collectAsState()
    val colorOverlayBlendMode: BlendMode? = remember(colorOverlayMode) {
        ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
    }

    // A new input to the overlay the reader already draws, not a second one stacked on it. The
    // warm filter takes the colour when it is on; brightness is a separate input and keeps
    // working underneath either, which is what stops the two settings fighting.
    ReaderContentOverlay(
        brightness = state.brightnessOverlayValue,
        color = when {
            bluelight -> bluelightColor(bluelightIntensity)
            colorOverlayEnabled -> colorOverlay
            else -> null
        },
        colorBlendMode = if (bluelight) null else colorOverlayBlendMode,
    )
}

/** A warm amber laid over the page. Only its strength changes with the intensity chosen. */
private fun bluelightColor(intensity: Int): Int {
    val alpha = intensity.coerceIn(0, 100) * BLUELIGHT_MAX_ALPHA / 100
    return (alpha shl 24) or BLUELIGHT_AMBER
}

@Composable
private fun NovelReaderErrorMessage(error: NovelReaderError, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(
            when (error) {
                NovelReaderError.MANGA_NOT_FOUND -> MR.strings.leaf_novel_reader_error_not_found
                NovelReaderError.SOURCE_MISSING -> MR.strings.leaf_novel_reader_error_source_missing
                NovelReaderError.BOOK_MISSING -> MR.strings.leaf_novel_reader_error_book_missing
                NovelReaderError.BOOK_UNREADABLE -> MR.strings.leaf_novel_reader_error_book_unreadable
                NovelReaderError.NO_CHAPTERS -> MR.strings.leaf_novel_reader_error_no_chapters
                NovelReaderError.CHAPTER_MISSING -> MR.strings.leaf_novel_reader_error_chapter_missing
            },
        ),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier,
    )
}

/**
 * Collects the settings the stylesheet needs into one value.
 *
 * The typography stages add a preference here and a field to [NovelReaderStyle], which has no
 * defaults, so a field left unwired fails to compile. No remember: the style compares by content,
 * so the document below it re-keys only when a value actually changed.
 */
@Composable
private fun novelReaderStyle(
    preferences: NovelReaderPreferences,
    novelTextReplacements: String,
): NovelReaderStyle {
    val fontSize by preferences.fontSize.collectAsState()
    val font by preferences.font.collectAsState()
    val bold by preferences.bold.collectAsState()
    val italic by preferences.italic.collectAsState()
    val underline by preferences.underline.collectAsState()
    val shadow by preferences.shadow.collectAsState()
    val antialias by preferences.antialias.collectAsState()
    val justified by preferences.justified.collectAsState()
    val hyphenation by preferences.hyphenation.collectAsState()
    val paragraphSpacing by preferences.paragraphSpacing.collectAsState()
    val lineSpacing by preferences.lineSpacing.collectAsState()
    val fontSpacing by preferences.fontSpacing.collectAsState()
    val fontScale by preferences.fontScale.collectAsState()
    val marginLeft by preferences.marginLeft.collectAsState()
    val marginRight by preferences.marginRight.collectAsState()
    val marginTop by preferences.marginTop.collectAsState()
    val marginBottom by preferences.marginBottom.collectAsState()
    val highlightFirstWord by preferences.highlightFirstWord.collectAsState()
    val highlightInitialChars by preferences.highlightInitialChars.collectAsState()
    val paragraphIndent by preferences.paragraphIndent.collectAsState()
    val trimBlankLines by preferences.trimBlankLines.collectAsState()
    val trimTopBlankLines by preferences.trimTopBlankLines.collectAsState()
    val textReplacements by preferences.textReplacements.collectAsState()
    val linkColor by preferences.linkColor.collectAsState()
    val noteColor by preferences.noteColor.collectAsState()
    val disableBookCss by preferences.disableBookCss.collectAsState()
    val useBookFonts by preferences.useBookFonts.collectAsState()
    val inlineFootnotes by preferences.inlineFootnotes.collectAsState()
    val printPageNumbers by preferences.printPageNumbers.collectAsState()
    val imageSize by preferences.imageSize.collectAsState()
    val centerImages by preferences.centerImages.collectAsState()
    val paged by preferences.paged.collectAsState()
    val dualPageLayout by preferences.dualPageLayout.collectAsState()

    return NovelReaderStyle(
        fontSizePx = fontSize,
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
        trimTopBlankLines = trimTopBlankLines,
        textReplacements = NovelTextReplacements.combine(textReplacements, novelTextReplacements),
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
    )
}

/** What a settings export is called and what it is. Both only reach the document picker. */
private const val SETTINGS_FILE_NAME = "recto-leaf-reader-settings.json"
private const val SETTINGS_MIME_TYPE = "application/json"

/**
 * How many chapters stay loaded above the one being read.
 *
 * One is enough to read back into: by the time its first page is reached the window has moved and
 * the chapter before it has been prepended in turn.
 */
private const val CHAPTERS_BEHIND = 1

/** How long the speech page buttons wait for the page to report where it landed. */
private const val SPEECH_PAGE_SETTLE_MS = 500L

/** Speed reading counts phrases a minute, where the timer counts milliseconds. */
private const val MILLIS_PER_MINUTE = 60_000

/** One frame, so the creep is smooth rather than a series of visible jumps. */
private const val AUTO_SCROLL_TICK_MS = 16L

/** Six pixels a second per speed step, so the default of 5 is roughly a line a second. */
private const val AUTO_SCROLL_PX_PER_STEP = 6

/** The supplied Moon+ panel occupies just under a quarter of its portrait screen. */
private const val SPEECH_PANEL_HEIGHT_FRACTION = 0.225f
private val MIN_SPEECH_PANEL_HEIGHT = 176.dp
private val MAX_SPEECH_PANEL_HEIGHT = 240.dp
private val AUTO_SCROLL_PANEL_HEIGHT = 112.dp
private val SPEED_READ_PANEL_HEIGHT = 176.dp

/** Tall enough to sit under a line of text at any size the reader offers. */
private val READING_RULER_HEIGHT = 28.dp

/** Visible as a band without washing out the words it sits behind. */
private const val READING_RULER_ALPHA = 0.18f

/** The amber the warm filter lays over the page; the intensity supplies its alpha. */
private const val BLUELIGHT_AMBER = 0x00FF9632
private const val BLUELIGHT_MAX_ALPHA = 180

/**
 * Nudges the brightness the image reader own key holds.
 *
 * Switching custom brightness on is part of it: the value does nothing while it is off, and a drag
 * that visibly does nothing is worse than one that turns a setting on to obey.
 */
private fun adjustBrightness(preferences: ReaderPreferences, steps: Int) {
    preferences.customBrightness.set(true)
    preferences.customBrightnessValue.getAndSet {
        (it + steps).coerceIn(NovelReaderPreferences.BRIGHTNESS_RANGE)
    }
}

private fun adjustFontSize(preferences: NovelReaderPreferences, steps: Int) {
    preferences.fontSize.getAndSet {
        (it + steps).coerceIn(
            NovelReaderPreferences.MIN_FONT_SIZE,
            NovelReaderPreferences.MAX_FONT_SIZE,
        )
    }
}

/**
 * The items in the additional options menu.
 *
 * Each runs an action the tap grid, a key or a swipe could equally be bound to, so a menu entry and
 * a binding reach the same effect down the same path rather than down two that have to agree.
 */
@Composable
private fun ColumnScope.AdditionalOptions(
    commentsOffered: Boolean,
    autoScrolling: Boolean,
    readingRuler: Boolean,
    publisherPreview: Boolean,
    publisherFormatting: Boolean,
    speaking: Boolean,
    speechUnavailable: Boolean,
    speedReading: Boolean,
    onEditTextReplacements: () -> Unit,
    onSelect: (NovelReaderAction) -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(MR.strings.chapters)) },
        onClick = { onSelect(NovelReaderAction.SHOW_CHAPTERS) },
    )

    // Withdrawn on a source with no comments, for the same reason the bar button is.
    if (commentsOffered) {
        DropdownMenuItem(
            text = { Text(stringResource(MR.strings.leaf_novel_comments)) },
            onClick = { onSelect(NovelReaderAction.COMMENTS) },
        )
    }

    DropdownMenuItem(
        text = { Text(stringResource(MR.strings.leaf_novel_action_book_information)) },
        onClick = { onSelect(NovelReaderAction.BOOK_INFORMATION) },
    )

    DropdownMenuItem(
        text = { Text(stringResource(MR.strings.action_search)) },
        onClick = { onSelect(NovelReaderAction.SEARCH) },
    )

    DropdownMenuItem(
        text = { Text(stringResource(MR.strings.leaf_novel_reader_heading_replacements)) },
        onClick = onEditTextReplacements,
    )

    RadioMenuItem(
        text = { Text(stringResource(MR.strings.leaf_novel_reader_reading_ruler)) },
        isChecked = readingRuler,
        onClick = { onSelect(NovelReaderAction.READING_RULER) },
    )

    // Withdrawn once the engine has bound and reported that the phone has no voice at all. Until
    // then it is offered: binding is asynchronous, and an item that flickered in on the first tap
    // would be stranger than one that turns out to have nothing behind it.
    if (!speechUnavailable) {
        DropdownMenuItem(
            text = {
                Text(
                    stringResource(
                        if (speaking) {
                            MR.strings.leaf_novel_reader_speech_controls
                        } else {
                            MR.strings.leaf_novel_action_speak
                        },
                    ),
                )
            },
            onClick = { onSelect(NovelReaderAction.START_SPEAKING) },
        )
    }

    DropdownMenuItem(
        text = {
            Text(
                stringResource(
                    if (speedReading) {
                        MR.strings.leaf_novel_action_stop_speed_read
                    } else {
                        MR.strings.leaf_novel_action_speed_read
                    },
                ),
            )
        },
        onClick = { onSelect(NovelReaderAction.SPEED_READ) },
    )

    DropdownMenuItem(
        text = {
            Text(
                stringResource(
                    if (autoScrolling) {
                        MR.strings.leaf_novel_action_stop_auto_scroll
                    } else {
                        MR.strings.leaf_novel_action_auto_scroll
                    },
                ),
            )
        },
        onClick = { onSelect(NovelReaderAction.AUTO_SCROLL) },
    )

    DropdownMenuItem(
        text = { Text(stringResource(MR.strings.leaf_novel_reader_day_night_mode)) },
        onClick = { onSelect(NovelReaderAction.DAY_NIGHT_MODE) },
    )

    // Off by default, per the imported configuration, so it is not clutter for anyone who has not
    // asked for it. Moon+ puts it on the top bar; that bar is upstream and takes no extra action,
    // and this menu is where the fork keeps the things you start.
    if (publisherPreview) {
        RadioMenuItem(
            text = { Text(stringResource(MR.strings.leaf_novel_action_publisher_formatting)) },
            isChecked = publisherFormatting,
            onClick = { onSelect(NovelReaderAction.PUBLISHER_FORMATTING) },
        )
    }
}
