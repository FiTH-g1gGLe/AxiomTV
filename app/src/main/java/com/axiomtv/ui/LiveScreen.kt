@file:OptIn(markerClass = [UnstableApi::class])

package com.axiomtv.ui

import androidx.compose.material.icons.rounded.AspectRatio
import com.axiomtv.player.AspectMemory
import com.axiomtv.player.videoAspect
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.media3.ui.compose.state.rememberPresentationState
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.produceState
import com.axiomtv.data.ProgrammeEntity
import com.axiomtv.sleepTimerLabel
import com.axiomtv.SleepTimerEffect
import com.axiomtv.SleepTimer
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.SubtitleView
import com.axiomtv.player.Engine
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import coil3.compose.AsyncImage
import com.axiomtv.data.AccountEntity
import com.axiomtv.data.ChannelEntity
import com.axiomtv.player.EngineChoice
import com.axiomtv.player.HybridPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Live TV: one screen with the channel always playing. The TV guide floats over the
 * video as a frosted glass layer (TiviMate-style); close it for full screen.
 *
 * Full screen, remote: Up/Down or Channel +/- zap, OK opens the channel drawer, Left/Back open the
 * guide, Right/Menu engine menu.
 * Full screen, touch: swipe up/down to zap, tap for the channel drawer, tap the engine pill for the engine menu.
 */
@Composable
fun LiveScreen(
    viewModel: AxiomViewModel,
    account: AccountEntity,
    onNavigate: (Section) -> Unit,
    onPlayCatchup: (ChannelEntity, com.axiomtv.data.ProgrammeEntity) -> Unit = { _, _ -> },
) {
    val channels by viewModel.channels.collectAsState()
    val favouriteIds by viewModel.favouriteChannelIds.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hybrid = remember { HybridPlayer(context, viewModel.engineMemory, scope) }
    DisposableEffect(hybrid) { onDispose { hybrid.release() } }
    // Minimised or another app opened: stop live TV / pause films, and pick up again when AxiomTV is back on screen
    @Suppress("DEPRECATION")
    val playbackLifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(playbackLifecycle, hybrid) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_STOP -> hybrid.onAppHidden()
                    androidx.lifecycle.Lifecycle.Event.ON_START -> hybrid.onAppShown()
                    else -> Unit
                }
            }
        playbackLifecycle.lifecycle.addObserver(observer)
        onDispose { playbackLifecycle.lifecycle.removeObserver(observer) }
    }

    val errorState = remember { ErrorCardState() }
    // When the provider refuses a stream, ask its account page why (expired, too many screens…)
    var shownError by remember { mutableStateOf<com.axiomtv.player.ErrorInfo?>(null) }
    LaunchedEffect(hybrid.errorInfo) {
        val raw = hybrid.errorInfo
        errorState.selected = 0
        errorState.showHelp = false
        shownError = raw
        if (raw != null && raw.checkAccount) shownError = viewModel.explainRefusal(account, raw, context)
    }
    val aspectMemory = remember { AspectMemory(context) }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var playing by remember { mutableStateOf<ChannelEntity?>(null) }
    // The group the playing channel was picked from, so the guide can always come back to it
    var playingGroup by remember { mutableStateOf(selectedCategory) }
    var sleeping by remember { mutableStateOf(false) }
    var guideOpen by remember { mutableStateOf(true) }
    var infoPulse by remember { mutableIntStateOf(0) }
    var showInfo by remember { mutableStateOf(false) }
    var showNotice by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var menuSelection by remember { mutableIntStateOf(0) }
    var drawerOpen by remember { mutableStateOf(false) }
    var previewRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var tracksOpen by remember { mutableStateOf(false) }
    var trackSelection by remember { mutableIntStateOf(0) }
    val trackRows = remember(hybrid.tracks) { buildTrackRows(hybrid.audioOptions(), hybrid.subtitleOptions()) }
    var drawerIndex by remember { mutableIntStateOf(0) }
    // Live TV is ExoPlayer only
    val choices = listOf(EngineChoice.EXO)
    val groupName =
        if (selectedCategory == null) {
            "All channels"
        } else {
            categories.firstOrNull { it.categoryId == selectedCategory }?.name ?: "Channels"
        }

    // Start on the last channel watched (or the first one)
    LaunchedEffect(channels.isNotEmpty()) {
        if (playing == null && channels.isNotEmpty()) {
            val last = viewModel.lastChannelId
            playing = channels.firstOrNull { it.streamId == last } ?: channels.first()
        }
    }

    // Opening (or closing) the guide always comes back to the channel you're watching, in its own group
    LaunchedEffect(guideOpen) {
        if (selectedCategory != playingGroup) viewModel.selectCategory(playingGroup)
    }

    var zapping by remember { mutableStateOf(false) }
    // Number keys: the channel number typed so far, and the channel before this one (0 = flick back to it)
    var typedNumber by remember { mutableStateOf("") }
    var previousChannelId by remember { mutableStateOf<Long?>(null) }
    var liveHint by remember { mutableStateOf<String?>(null) }
    var liveHintCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing?.streamId) {
        val channel = playing ?: return@LaunchedEffect
        if (zapping) {
            // Pressing Up/Down several times quickly only tunes the channel you stop on
            zapping = false
            delay(350)
        }
        viewModel.lastChannelId.takeIf { it > 0 && it != channel.streamId }?.let { previousChannelId = it }
        viewModel.lastChannelId = channel.streamId
        sleeping = false
        val request = viewModel.liveRequest(account, channel)
        hybrid.changeAspect(aspectMemory.get(request.key))
        hybrid.play(request)
        if (!guideOpen) infoPulse++
    }

    // Now & next for the info bar
    val nowNext by produceState<Pair<ProgrammeEntity?, ProgrammeEntity?>>(null to null, playing?.streamId, viewModel.guideVersion) {
        val channel = playing ?: return@produceState
        while (true) {
            val now = System.currentTimeMillis()
            val from = now - (now % (30 * 60_000L))
            val list = viewModel.programmes(account, channel, from - 6 * 60 * 60_000L, from + 8 * 60 * 60_000L).sortedBy { it.start }
            val current = list.firstOrNull { it.start <= now && it.stop > now }
            val next = list.firstOrNull { it.start >= (current?.stop ?: now) }
            value = current to next
            delay(60_000)
        }
    }

    SleepTimerEffect {
        hybrid.stopLive()
        sleeping = true
    }

    LaunchedEffect(infoPulse) {
        if (infoPulse == 0) return@LaunchedEffect
        showInfo = true
        delay(5000)
        showInfo = false
    }

    LaunchedEffect(hybrid.noticeCount) {
        if (hybrid.noticeCount == 0) return@LaunchedEffect
        showNotice = true
        delay(6000)
        showNotice = false
    }

    fun zap(step: Int) {
        if (channels.isEmpty()) return
        menuOpen = false
        val current = channels.indexOfFirst { it.streamId == playing?.streamId }
        val next = if (current < 0) 0 else (current + step + channels.size) % channels.size
        zapping = true
        playing = channels[next]
        infoPulse++
    }

    fun tuneTo(channel: ChannelEntity) {
        if (channels.none { it.streamId == channel.streamId }) {
            // Not in the group on screen: switch to All channels so Up/Down carry on from it
            viewModel.selectCategory(null)
            playingGroup = null
        }
        playing = channel
        infoPulse++
    }

    fun showLiveHint(text: String) {
        liveHint = text
        liveHintCount++
    }

    // Typed a channel number: tune it after a short pause (or straight away at 4 digits)
    LaunchedEffect(typedNumber) {
        if (typedNumber.isEmpty()) return@LaunchedEffect
        if (typedNumber.length < 4) delay(1500)
        val number = typedNumber.toIntOrNull()
        typedNumber = ""
        val channel = number?.let { viewModel.channelByNumber(account, it) }
        if (channel != null) tuneTo(channel) else showLiveHint("No channel $number")
    }

    LaunchedEffect(liveHintCount) {
        if (liveHintCount == 0) return@LaunchedEffect
        delay(3000)
        liveHint = null
    }

    fun handleLiveKey(key: Key): Boolean {
        val digit = DIGIT_KEYS[key]
        if (digit != null) {
            if (typedNumber.isEmpty() && digit == 0) {
                // 0 on its own: back to the previous channel
                val previous = previousChannelId
                if (previous == null) {
                    showLiveHint("No previous channel yet")
                } else {
                    scope.launch { viewModel.channelById(account, previous)?.let { tuneTo(it) } }
                }
            } else if (typedNumber.length < 4) {
                typedNumber += digit
            }
            return true
        }
        val shifted = hybrid.timeshift != HybridPlayer.LiveTimeshift.LIVE
        return when (key) {
            Key.MediaPlayPause -> {
                hybrid.toggleLivePause()
                true
            }
            Key.MediaPause -> {
                if (!shifted || hybrid.player?.playWhenReady == true) hybrid.toggleLivePause()
                true
            }
            Key.MediaPlay -> {
                if (shifted && hybrid.player?.playWhenReady != true) hybrid.toggleLivePause()
                true
            }
            Key.MediaFastForward, Key.MediaNext, Key.MediaSkipForward -> {
                if (shifted) {
                    hybrid.goLive()
                    showLiveHint("Back to live")
                }
                true
            }
            Key.MediaRewind, Key.MediaPrevious, Key.MediaSkipBackward -> {
                // Start the programme again from the beginning, where the provider keeps catch-up
                val channel = playing
                val programme = nowNext.first
                if (channel != null && programme != null && channel.hasArchive) {
                    onPlayCatchup(channel, programme)
                } else {
                    showLiveHint("Start over needs catch-up on this channel")
                }
                true
            }
            else -> false
        }
    }

    fun openDrawer() {
        menuOpen = false
        drawerIndex = channels.indexOfFirst { it.streamId == playing?.streamId }.coerceAtLeast(0)
        drawerOpen = true
    }

    // The drawer tucks itself away after a few seconds without input
    LaunchedEffect(drawerOpen, drawerIndex) {
        if (drawerOpen) {
            delay(8000)
            drawerOpen = false
        }
    }

    fun openMenu() {
        drawerOpen = false
        menuSelection = choices.indexOf(hybrid.choice).coerceAtLeast(0)
        menuOpen = true
    }

    fun pick(choice: EngineChoice) {
        menuOpen = false
        hybrid.chooseEngine(choice)
        infoPulse++
    }

    val sleepLabel = sleepTimerLabel()

    val engineLabel =
        if (hybrid.choice == EngineChoice.AUTO) hybrid.engine.label else "${hybrid.engine.label} (fixed)"

    fun openTracks() {
        menuOpen = false
        drawerOpen = false
        trackSelection = firstSelectedTrackRow(trackRows)
        tracksOpen = true
    }

    BackHandler(enabled = !guideOpen) {
        when {
            tracksOpen -> tracksOpen = false
            menuOpen -> menuOpen = false
            drawerOpen -> drawerOpen = false
            // Full screen -> Back -> guide (and guide -> Back -> full screen)
            else -> guideOpen = true
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black),
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val preview = previewRect
        val videoModifier =
            if (guideOpen && preview != null) {
                // Guide open: the video sits in the guide's small preview window
                with(density) {
                    Modifier
                        .offset { androidx.compose.ui.unit.IntOffset(preview.left.toInt(), preview.top.toInt()) }
                        .size(preview.width.toDp(), preview.height.toDp())
                }
            } else {
                Modifier.fillMaxSize()
            }
        hybrid.player?.let { activePlayer ->
            val presentation = rememberPresentationState(activePlayer, false)
            Box(modifier = videoModifier, contentAlignment = Alignment.Center) {
                PlayerSurface(
                    player = activePlayer,
                    surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                    // ExoPlayer: keep the channel's shape. mpv letterboxes by itself.
                    modifier = Modifier.videoAspect(hybrid.aspect, hybrid.engine, presentation.videoSizeDp),
                )
            }
        }
        if (hybrid.engine == Engine.EXO && !guideOpen) {
            AndroidView(
                factory = { ctx ->
                    SubtitleView(ctx).apply {
                        setUserDefaultStyle()
                        setUserDefaultTextSize()
                    }
                },
                update = { view -> view.setCues(hybrid.cues) },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!guideOpen) {
            FullscreenLayer(
                playing = playing,
                hybrid = hybrid,
                errorInfo = shownError?.let { info -> if (info.detail == null && info.code == 1001) info.copy(detail = playing?.let { "${it.number} ${it.name}" }) else info },
                errorState = errorState,
                errorActions =
                    listOf(
                        ErrorAction("Try again") { hybrid.retry() },
                        ErrorAction("Back to guide") {
                            menuOpen = false
                            drawerOpen = false
                            guideOpen = true
                        },
                        ErrorAction("Help") { errorState.showHelp = true },
                    ),
                engineLabel = engineLabel,
                showInfo = showInfo,
                menuOpen = menuOpen,
                menuSelection = menuSelection,
                choices = choices,
                onAspect = {
                    val next = hybrid.aspect.next()
                    hybrid.changeAspect(next)
                    aspectMemory.set(hybrid.request?.key, next)
                },
                onZap = { zap(it) },
                onOpenGuide = {
                    menuOpen = false
                    drawerOpen = false
                    guideOpen = true
                },
                drawerOpen = drawerOpen,
                onOpenDrawer = { openDrawer() },
                onCloseDrawer = { drawerOpen = false },
                onDrawerMove = { step ->
                    if (channels.isNotEmpty()) drawerIndex = (drawerIndex + step).coerceIn(0, channels.lastIndex)
                },
                onDrawerPick = {
                    channels.getOrNull(drawerIndex)?.let { channel ->
                        if (channel.streamId == playing?.streamId) drawerOpen = false else playing = channel
                    }
                },
                tracksOpen = tracksOpen,
                trackRows = trackRows,
                trackSelection = trackSelection,
                onOpenTracks = { openTracks() },
                onCloseTracks = { tracksOpen = false },
                onTrackMove = { step -> trackSelection = moveTrackSelection(trackRows, trackSelection, step) },
                onTrackPick = { option -> hybrid.selectTrack(option) },
                drawer = {
                    ChannelDrawer(
                        viewModel = viewModel,
                        account = account,
                        channels = channels,
                        playing = playing,
                        selectedIndex = drawerIndex,
                        groupName = groupName,
                        onPick = { index ->
                            drawerIndex = index
                            channels.getOrNull(index)?.let { channel ->
                                if (channel.streamId == playing?.streamId) drawerOpen = false else playing = channel
                            }
                        },
                        onOpenGuide = {
                            drawerOpen = false
                            guideOpen = true
                        },
                        modifier = it,
                    )
                },
                onOpenMenu = { openMenu() },
                onCloseMenu = { menuOpen = false },
                onMenuMove = { step -> menuSelection = (menuSelection + step + choices.size + 3) % (choices.size + 3) },
                onPick = { pick(it) },
                onShowInfo = { infoPulse++ },
                onLivePause = { hybrid.toggleLivePause() },
                onGoLive = { hybrid.goLive() },
                onExtraKey = { handleLiveKey(it) },
                // After the sleep screen or the help box closes, the remote works on the picture again
                refocusKey = sleeping to errorState.showHelp,
                nowProgramme = nowNext.first,
                nextProgramme = nowNext.second,
                sleepLabel = sleepLabel,
            )
        } else {
            GuideOverlay(
                viewModel = viewModel,
                account = account,
                channels = channels,
                categories = categories,
                selectedCategory = selectedCategory,
                playing = playing,
                engineLabel = engineLabel,
                videoInfo = hybrid.videoInfo,
                playbackError = hybrid.error,
                onPlay = { channel ->
                    playing = channel
                    playingGroup = selectedCategory
                },
                playingGroup = playingGroup,
                onReturnToPlaying = { if (selectedCategory != playingGroup) viewModel.selectCategory(playingGroup) },
                onFullscreen = {
                    guideOpen = false
                    infoPulse++
                },
                onOpenMovies = { onNavigate(Section.MOVIES) },
                onOpenSeries = { onNavigate(Section.SERIES) },
                onHome = { onNavigate(Section.HOME) },
                favouriteIds = favouriteIds,
                onToggleFavourite = { viewModel.toggleFavouriteChannel(it) },
                onPlayCatchup = onPlayCatchup,
                onOpenSettings = { onNavigate(Section.SETTINGS) },
                onOpenCatchup = { onNavigate(Section.CATCHUP) },
                onOpenSearch = { onNavigate(Section.SEARCH) },
                onPreviewBounds = { previewRect = it },
                updateAvailable = viewModel.availableUpdate != null && viewModel.updateProgress == null,
                onUpdate = { startAppUpdate(context, viewModel) },
            )
        }

        if (sleeping) {
            SleepOverlay {
                sleeping = false
                playing?.let { hybrid.play(viewModel.liveRequest(account, it)) }
            }
        }

        if (!guideOpen) {
            LiveExtras(
                hybrid = hybrid,
                typedNumber = typedNumber,
                hint = liveHint,
            )
        }

        if (showNotice) {
            hybrid.notice?.let { message ->
                Text(
                    text = message,
                    color = AxiomColors.Text,
                    fontSize = 16.sp,
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 20.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xE6141518))
                            .padding(horizontal = 22.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun FullscreenLayer(
    playing: ChannelEntity?,
    hybrid: HybridPlayer,
    engineLabel: String,
    showInfo: Boolean,
    menuOpen: Boolean,
    menuSelection: Int,
    choices: List<EngineChoice>,
    onAspect: () -> Unit,
    onZap: (Int) -> Unit,
    onOpenGuide: () -> Unit,
    errorInfo: com.axiomtv.player.ErrorInfo?,
    errorState: ErrorCardState,
    errorActions: List<ErrorAction>,
    onOpenMenu: () -> Unit,
    onCloseMenu: () -> Unit,
    onMenuMove: (Int) -> Unit,
    onPick: (EngineChoice) -> Unit,
    onShowInfo: () -> Unit,
    drawerOpen: Boolean,
    onOpenDrawer: () -> Unit,
    onCloseDrawer: () -> Unit,
    onDrawerMove: (Int) -> Unit,
    onDrawerPick: () -> Unit,
    tracksOpen: Boolean,
    trackRows: List<TrackRow>,
    trackSelection: Int,
    onOpenTracks: () -> Unit,
    onCloseTracks: () -> Unit,
    onTrackMove: (Int) -> Unit,
    onTrackPick: (com.axiomtv.player.TrackOption) -> Unit,
    drawer: @Composable (Modifier) -> Unit,
    nowProgramme: ProgrammeEntity? = null,
    nextProgramme: ProgrammeEntity? = null,
    sleepLabel: String = "Sleep: Off",
    onLivePause: () -> Unit = {},
    onGoLive: () -> Unit = {},
    /** Keys handled by the Live screen itself (number keys, play/pause...) before the usual ones */
    onExtraKey: (Key) -> Boolean = { false },
    /** Changes when something that took the remote away (sleep screen, help) closes, to take it back */
    refocusKey: Any? = null,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(refocusKey) {
        delay(50)
        runCatching { focusRequester.requestFocus() }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (tracksOpen) {
                        when (event.key) {
                            Key.DirectionUp -> {
                                onTrackMove(-1)
                                true
                            }

                            Key.DirectionDown -> {
                                onTrackMove(1)
                                true
                            }

                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                (trackRows.getOrNull(trackSelection) as? TrackRow.Choice)?.let { onTrackPick(it.option) }
                                true
                            }

                            Key.DirectionLeft, Key.DirectionRight, Key.Menu -> {
                                onCloseTracks()
                                true
                            }

                            else -> false
                        }
                    } else if (drawerOpen) {
                        when (event.key) {
                            Key.DirectionLeft -> {
                                onDrawerMove(-1)
                                true
                            }

                            Key.DirectionRight -> {
                                onDrawerMove(1)
                                true
                            }

                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                onDrawerPick()
                                true
                            }

                            Key.DirectionUp -> {
                                onCloseDrawer()
                                true
                            }

                            Key.DirectionDown -> {
                                onOpenGuide()
                                true
                            }

                            Key.ChannelUp -> {
                                onZap(-1)
                                true
                            }

                            Key.ChannelDown -> {
                                onZap(1)
                                true
                            }

                            else -> false
                        }
                    } else if (menuOpen) {
                        when (event.key) {
                            Key.DirectionUp -> {
                                onMenuMove(-1)
                                true
                            }

                            Key.DirectionDown -> {
                                onMenuMove(1)
                                true
                            }

                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                when {
                                    menuSelection == choices.size -> SleepTimer.cycle()
                                    menuSelection == choices.size + 1 -> onAspect()
                                    menuSelection == choices.size + 2 -> {
                                        onCloseMenu()
                                        onLivePause()
                                    }
                                    else -> onPick(choices[menuSelection])
                                }
                                true
                            }

                            Key.DirectionLeft -> {
                                onCloseMenu()
                                true
                            }

                            else -> false
                        }
                    } else if (errorInfo != null && errorState.handleKey(event.key, errorActions)) {
                        true
                    } else if (onExtraKey(event.key)) {
                        true
                    } else {
                        when (event.key) {
                            Key.DirectionUp, Key.ChannelUp -> {
                                onZap(-1)
                                true
                            }

                            Key.DirectionDown, Key.ChannelDown -> {
                                onZap(1)
                                true
                            }

                            Key.DirectionRight -> {
                                onOpenMenu()
                                true
                            }

                            Key.Menu -> {
                                onOpenTracks()
                                true
                            }

                            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                onOpenDrawer()
                                true
                            }

                            Key.DirectionLeft -> {
                                onOpenGuide()
                                true
                            }

                            Key.Info -> {
                                onShowInfo()
                                true
                            }

                            else -> false
                        }
                    }
                }.pointerInput(menuOpen, drawerOpen, tracksOpen) {
                    detectTapGestures(onTap = {
                        when {
                            tracksOpen -> onCloseTracks()
                            menuOpen -> onCloseMenu()
                            drawerOpen -> onCloseDrawer()
                            else -> onOpenDrawer()
                        }
                    })
                }.pointerInput(Unit) {
                    var total = 0f
                    detectVerticalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            if (abs(total) > 120f) onZap(if (total < 0) 1 else -1)
                        },
                        onVerticalDrag = { _, dragAmount -> total += dragAmount },
                    )
                },
    ) {
        if (hybrid.buffering && hybrid.error == null) {
            Text(
                text = "Loading...",
                color = AxiomColors.TextMuted,
                fontSize = 18.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (hybrid.error != null && errorInfo != null) {
            ErrorCard(
                info = errorInfo,
                actions = errorActions,
                state = errorState,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }

        if ((showInfo || menuOpen || tracksOpen) && !drawerOpen && playing != null) {
            // Clock in a glass pill, top right
            val clock by produceState(clockText()) {
                while (true) {
                    value = clockText()
                    delay(15_000)
                }
            }
            Text(
                clock,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 24.dp, end = 32.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x8C0E1014))
                        .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
            )
            // Frosted glass card floating over the picture
            Row(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 22.dp)
                        .shadow(24.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xB3121620), Color(0xD90A0C12))))
                        .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(24.dp))
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Box(
                    Modifier
                        .shadow(18.dp, RoundedCornerShape(14.dp), ambientColor = AxiomColors.Gold, spotColor = AxiomColors.Gold)
                        .clip(RoundedCornerShape(14.dp)),
                ) { ChannelLogo(playing, 76) }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            playing.number.toString(),
                            color = AxiomColors.OnGold,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier =
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(AxiomColors.Gold)
                                    .padding(horizontal = 8.dp, vertical = 1.dp),
                        )
                        Text(
                            text = playing.name,
                            color = Color.White,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .shadow(6.dp, CircleShape, ambientColor = Color(0xFFFF6B5E), spotColor = Color(0xFFFF6B5E))
                                    .clip(CircleShape)
                                    .background(Color(0xFFFF6B5E)),
                            )
                            Text("LIVE", color = Color(0xFFFF6B5E), fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        }
                    }
                    NowNextLines(nowProgramme, nextProgramme)
                    Text(
                        text = "OK: channels · Left: guide · Up/Down: zap · 0: last channel · Play/Pause: pause live · Right: more",
                        color = AxiomColors.TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (hybrid.videoInfo.isNotEmpty()) GlassPill(hybrid.videoInfo)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (SleepTimer.active) GlassPill(sleepLabel, icon = Icons.Rounded.Bedtime, onClick = { SleepTimer.cycle() })
                        GlassPill("Audio & subs", icon = Icons.Rounded.Subtitles, onClick = onOpenTracks)
                        GlassPill(hybrid.aspect.label, icon = Icons.Rounded.AspectRatio, onClick = onAspect)
                        GlassPill(engineLabel, icon = Icons.Rounded.Tune, gold = true, onClick = onOpenMenu)
                    }
                }
            }
        }

        if (drawerOpen) {
            drawer(Modifier.align(Alignment.BottomCenter))
        }

        if (tracksOpen) {
            TrackPanel(
                rows = trackRows,
                selection = trackSelection,
                onPick = onTrackPick,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 32.dp),
            )
        }

        if (menuOpen) {
            EngineMenu(
                hybrid = hybrid,
                choices = choices,
                selection = menuSelection,
                onPick = onPick,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 32.dp),
                extraLabel = sleepLabel,
                onExtra = { SleepTimer.cycle() },
                aspectLabel = "Picture: ${hybrid.aspect.label}",
                onAspect = onAspect,
                pauseLabel =
                    when (hybrid.timeshift) {
                        HybridPlayer.LiveTimeshift.LIVE -> "Pause live TV"
                        HybridPlayer.LiveTimeshift.PAUSED -> "Resume"
                        HybridPlayer.LiveTimeshift.BEHIND -> if (hybrid.player?.playWhenReady == false) "Resume" else "Pause"
                    },
                pauseHint = "Or press Play/Pause on your remote · Fast-forward = back to live",
                onPause = onLivePause,
            )
        }
    }
}

@Composable
fun EngineMenu(
    hybrid: HybridPlayer,
    choices: List<EngineChoice>,
    selection: Int,
    onPick: (EngineChoice) -> Unit,
    modifier: Modifier = Modifier,
    /** Optional extra row under the engines (the sleep timer) */
    extraLabel: String? = null,
    onExtra: () -> Unit = {},
    /** Optional picture-shape row under that */
    aspectLabel: String? = null,
    onAspect: () -> Unit = {},
    /** Optional pause row (live TV) */
    pauseLabel: String? = null,
    pauseHint: String = "",
    onPause: () -> Unit = {},
) {
    Column(
        modifier =
            modifier
                .width(320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF0141518))
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "PLAYBACK ENGINE",
            color = AxiomColors.TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
        )
        choices.forEachIndexed { i, option ->
            val highlighted = i == selection
            val active = option == hybrid.choice
            val subtitle =
                when (option) {
                    EngineChoice.AUTO -> "Picks for you · now ${hybrid.engine.label}"
                    EngineChoice.EXO -> "Always use ExoPlayer here"
                    EngineChoice.MPV -> "Always use mpv here"
                }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (highlighted) AxiomColors.Gold else Color.Transparent)
                        .clickable { onPick(option) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        option.label,
                        color = if (highlighted) AxiomColors.OnGold else AxiomColors.Text,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        subtitle,
                        color = if (highlighted) AxiomColors.OnGold else AxiomColors.TextMuted,
                        fontSize = 13.sp,
                    )
                }
                if (active) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = if (highlighted) AxiomColors.OnGold else AxiomColors.Gold,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        extraLabel?.let { label ->
            val highlighted = selection == choices.size
            Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Color(0x22FFFFFF)))
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (highlighted) AxiomColors.Gold else Color.Transparent)
                        .clickable { onExtra() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(label, color = if (highlighted) AxiomColors.OnGold else AxiomColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "OK to change · stops playback when it runs out",
                    color = if (highlighted) AxiomColors.OnGold else AxiomColors.TextMuted,
                    fontSize = 13.sp,
                )
            }
        }
        aspectLabel?.let { label ->
            val highlighted = selection == choices.size + 1
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (highlighted) AxiomColors.Gold else Color.Transparent)
                        .clickable { onAspect() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(label, color = if (highlighted) AxiomColors.OnGold else AxiomColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "OK to change · Fit, Zoom, Stretch, 16:9, 4:3 · remembered for this channel",
                    color = if (highlighted) AxiomColors.OnGold else AxiomColors.TextMuted,
                    fontSize = 13.sp,
                )
            }
        }
        pauseLabel?.let { label ->
            val highlighted = selection == choices.size + 2
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (highlighted) AxiomColors.Gold else Color.Transparent)
                        .clickable { onPause() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(label, color = if (highlighted) AxiomColors.OnGold else AxiomColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(pauseHint, color = if (highlighted) AxiomColors.OnGold else AxiomColors.TextMuted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun ChannelLogo(
    channel: ChannelEntity,
    sizeDp: Int,
) {
    Box(
        modifier =
            Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape((sizeDp / 6).dp))
                .background(AxiomColors.PanelHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (!channel.logo.isNullOrBlank()) {
            AsyncImage(
                model = channel.logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding((sizeDp / 12).dp),
            )
        } else {
            Text(channel.name.take(2).uppercase(), fontSize = (sizeDp / 4).sp, fontWeight = FontWeight.Bold, color = AxiomColors.Text)
        }
    }
}

@Composable
fun GlassPill(
    text: String,
    gold: Boolean = false,
    onClick: (() -> Unit)? = null,
    icon: ImageVector? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .clip(RoundedCornerShape(50))
                .background(if (gold) AxiomColors.GoldTint else Color(0x33FFFFFF))
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = if (gold) AxiomColors.Gold else Color.White, modifier = Modifier.size(16.dp)) }
        Text(text, color = if (gold) AxiomColors.Gold else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

private val clockFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK)

/** "Now" with times and a progress bar, then "Next". */
@Composable
fun NowNextLines(
    now: ProgrammeEntity?,
    next: ProgrammeEntity?,
) {
    if (now == null && next == null) {
        Text("No guide information", color = AxiomColors.TextMuted, fontSize = 15.sp)
        return
    }
    now?.let { programme ->
        val time = System.currentTimeMillis()
        val progress =
            if (programme.stop > programme.start) ((time - programme.start).toFloat() / (programme.stop - programme.start)).coerceIn(0f, 1f) else 0f
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("NOW", color = AxiomColors.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                programme.title,
                color = AxiomColors.Text,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                "${clockFormat.format(java.util.Date(programme.start))}–${clockFormat.format(java.util.Date(programme.stop))}",
                color = AxiomColors.TextMuted,
                fontSize = 13.sp,
            )
            Box(
                modifier =
                    Modifier
                        .width(120.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0x33FFFFFF)),
            ) {
                Box(Modifier.fillMaxWidth(progress).height(4.dp).background(AxiomColors.Gold))
            }
        }
    }
    next?.let { programme ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("NEXT", color = AxiomColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                "${clockFormat.format(java.util.Date(programme.start))}  ${programme.title}",
                color = AxiomColors.TextMuted,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Shown when the sleep timer has stopped playback; any key carries on. */
@Composable
fun SleepOverlay(onResume: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color(0xE6000000))
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key != Key.Back) {
                        onResume()
                        true
                    } else {
                        false
                    }
                }.clickable { onResume() },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sleep timer finished", color = AxiomColors.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("Playback stopped. Press OK to carry on watching.", color = AxiomColors.TextMuted, fontSize = 16.sp)
        }
    }
}

private fun clockText(): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date())

private val DIGIT_KEYS =
    mapOf(
        Key.Zero to 0, Key.One to 1, Key.Two to 2, Key.Three to 3, Key.Four to 4,
        Key.Five to 5, Key.Six to 6, Key.Seven to 7, Key.Eight to 8, Key.Nine to 9,
        Key.NumPad0 to 0, Key.NumPad1 to 1, Key.NumPad2 to 2, Key.NumPad3 to 3, Key.NumPad4 to 4,
        Key.NumPad5 to 5, Key.NumPad6 to 6, Key.NumPad7 to 7, Key.NumPad8 to 8, Key.NumPad9 to 9,
    )

private fun clockSpan(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) String.format(java.util.Locale.UK, "%d:%02d:%02d", h, m, sec) else String.format(java.util.Locale.UK, "%d:%02d", m, sec)
}

/** Paused / behind-live badge, the channel number being typed, and short hints. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.LiveExtras(
    hybrid: HybridPlayer,
    typedNumber: String,
    hint: String?,
) {
    val shift = hybrid.timeshift
    if (shift != HybridPlayer.LiveTimeshift.LIVE) {
        val now by produceState(System.currentTimeMillis(), shift) {
            while (true) {
                value = System.currentTimeMillis()
                delay(1000)
            }
        }
        val pausedNow = shift == HybridPlayer.LiveTimeshift.PAUSED || hybrid.player?.playWhenReady == false
        val behind =
            when {
                shift == HybridPlayer.LiveTimeshift.PAUSED -> now - hybrid.pausedAt
                pausedNow -> hybrid.behindMs + (now - hybrid.pausedAt)
                else -> hybrid.behindMs
            }
        Column(
            modifier =
                Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 24.dp, start = 32.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xD90E1014))
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
        ) {
            Text(
                if (pausedNow) "Paused · ${clockSpan(behind)} behind live" else "${clockSpan(behind)} behind live",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (pausedNow) "Play/Pause to carry on · Fast-forward for live" else "Fast-forward or change channel for live",
                color = AxiomColors.TextMuted,
                fontSize = 13.sp,
            )
        }
    }
    if (typedNumber.isNotEmpty()) {
        Text(
            typedNumber,
            color = AxiomColors.OnGold,
            fontSize = 44.sp,
            fontWeight = FontWeight.Bold,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 80.dp, end = 32.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(AxiomColors.Gold)
                    .padding(horizontal = 22.dp, vertical = 6.dp),
        )
    }
    hint?.let {
        Text(
            it,
            color = AxiomColors.Text,
            fontSize = 16.sp,
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xE6141518))
                    .padding(horizontal = 22.dp, vertical = 10.dp),
        )
    }
}
