@file:OptIn(markerClass = [UnstableApi::class])

package com.axiomtv.ui

import androidx.compose.material.icons.rounded.AspectRatio
import com.axiomtv.player.videoAspect
import com.axiomtv.player.AspectMemory
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.shadow
import androidx.media3.ui.compose.state.rememberPresentationState
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Flag
import com.axiomtv.library.SkipTimes
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.Icons
import com.axiomtv.sleepTimerLabel
import com.axiomtv.SleepTimerEffect
import com.axiomtv.SleepTimer
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import com.axiomtv.player.Engine
import com.axiomtv.player.EngineChoice
import com.axiomtv.player.EngineMemoryStore
import com.axiomtv.player.HybridPlayer
import com.axiomtv.player.MediaRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Film / episode player on the hybrid engine (mpv by default for films and series).
 *
 * Remote, controls hidden: Left/Right skip -10s/+30s, OK/Up/Down show the controls.
 * Remote, controls showing: move between the seek bar and buttons, OK presses; on the seek
 * bar Left/Right skip. Back hides the controls, Back again leaves.
 * Touch: tap to show/hide controls, tap or drag the bar to seek.
 */
@Composable
fun VodPlayerScreen(
    request: MediaRequest,
    subtitle: String?,
    engineMemory: EngineMemoryStore,
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onBack: () -> Unit,
    /** e.g. "S1 E3 · The Harbour"; shows a 10 second "Up next" countdown at the end */
    nextUpLabel: String? = null,
    /** Poster (or channel logo for catch-up) shown bottom-left with the title */
    artwork: String? = null,
    artworkSquare: Boolean = false,
    /** Episodes only: shows the "Next episode" pill near the end and "Skip intro" on intro chapters */
    isEpisode: Boolean = false,
    /** The episode after this one (null = last episode, pill becomes "Back to series") */
    nextEpisode: NextEpisodeInfo? = null,
    onPlayNext: () -> Unit = onEnded,
    /** Looks up community skip times once the episode's length is known */
    skipTimesLoader: (suspend (durationMs: Long) -> SkipTimes?)? = null,
    /** Intro the user marked for this series; [onMarkIntro] saves a new one */
    markedIntro: LongRange? = null,
    onMarkIntro: ((LongRange) -> Unit)? = null,
    /** What the picture shape is remembered against (a film, or a whole show); defaults to this file */
    aspectKey: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hybrid = remember { HybridPlayer(context, engineMemory, scope) }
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
    LaunchedEffect(hybrid.errorInfo) {
        errorState.selected = 0
        errorState.showHelp = false
    }
    val errorActions =
        listOf(
            ErrorAction("Try again") { hybrid.retry() },
            ErrorAction("Help") { errorState.showHelp = true },
        )
    var sleeping by remember { mutableStateOf(false) }
    SleepTimerEffect {
        hybrid.player?.pause()
        sleeping = true
    }
    val sleepLabel = sleepTimerLabel()
    val latestProgress by rememberUpdatedState(onProgress)

    var position by remember { mutableLongStateOf(request.startPositionMs) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var controlsPulse by remember { mutableIntStateOf(1) }
    var showControls by remember { mutableStateOf(true) }
    var controlsFocused by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var menuSelection by remember { mutableIntStateOf(0) }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    var tracksOpen by remember { mutableStateOf(false) }
    var trackSelection by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var advanced by remember { mutableStateOf(false) }
    val aspectMemory = remember { AspectMemory(context) }
    LaunchedEffect(Unit) { hybrid.changeAspect(aspectMemory.get(aspectKey ?: request.key)) }
    var dismissedSkips by remember { mutableStateOf(setOf<String>()) }
    var onlineTimes by remember { mutableStateOf<SkipTimes?>(null) }
    var localMarked by remember { mutableStateOf(markedIntro) }
    var markStart by remember { mutableStateOf<Long?>(null) }
    var nextDismissed by remember { mutableStateOf(false) }
    var nextProgress by remember { mutableFloatStateOf(0f) }
    val settings = engineMemory.settings
    val choices = EngineChoice.entries
    val trackRows = remember(hybrid.tracks) { buildTrackRows(hybrid.audioOptions(), hybrid.subtitleOptions()) }

    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    // The help box takes the remote; give it back to the player when it closes
    LaunchedEffect(errorState.showHelp) {
        if (!errorState.showHelp) {
            delay(50)
            runCatching { rootFocus.requestFocus() }
        }
    }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(request.key) { hybrid.play(request) }

    // Save where we got to when leaving
    DisposableEffect(hybrid) {
        onDispose {
            hybrid.player?.let { p ->
                val d = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: duration
                latestProgress(p.currentPosition, d)
            }
            hybrid.release()
        }
    }

    // Track position; save every 10 seconds
    LaunchedEffect(hybrid) {
        var ticks = 0
        while (true) {
            delay(500)
            val p = hybrid.player ?: continue
            if (!scrubbing) position = p.currentPosition.coerceAtLeast(0)
            val d = p.duration
            if (d != C.TIME_UNSET && d > 0) duration = d
            playing = p.playWhenReady
            ticks++
            if (ticks % 20 == 0 && duration > 0) latestProgress(position, duration)
        }
    }

    LaunchedEffect(hybrid.ended) {
        if (hybrid.ended) {
            latestProgress(duration, duration)
            if (nextUpLabel == null) {
                onEnded()
            } else {
                for (seconds in 10 downTo 1) {
                    if (advanced) return@LaunchedEffect
                    countdown = seconds
                    delay(1000)
                }
                countdown = null
                if (!advanced) {
                    advanced = true
                    onEnded()
                }
            }
        }
    }

    fun hideControls() {
        showControls = false
        runCatching { rootFocus.requestFocus() }
    }

    // Controls fade out after a few seconds without input
    LaunchedEffect(controlsPulse) {
        showControls = true
        delay(5000)
        if (!menuOpen && !tracksOpen && !scrubbing) hideControls()
    }

    fun seekBy(deltaMs: Long) {
        val p = hybrid.player ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
        p.seekTo(target)
        position = target
        controlsPulse++
    }

    fun togglePlay() {
        val p = hybrid.player ?: return
        p.playWhenReady = !p.playWhenReady
        playing = p.playWhenReady
        controlsPulse++
    }

    fun showAndFocusControls() {
        controlsPulse++
        showControls = true
        scope.launchFocus(playFocus)
    }

    fun openMenu() {
        menuSelection = choices.indexOf(hybrid.choice).coerceAtLeast(0)
        tracksOpen = false
        menuOpen = true
        controlsPulse++
        runCatching { rootFocus.requestFocus() }
    }

    fun openTracks() {
        menuOpen = false
        trackSelection = firstSelectedTrackRow(trackRows)
        tracksOpen = true
        controlsPulse++
        runCatching { rootFocus.requestFocus() }
    }

    fun playNextNow() {
        if (!advanced) {
            advanced = true
            countdown = null
            onEnded()
        }
    }

    // Chapters (mpv only, and only when the file has them)
    val chapterSpans =
        remember(hybrid.chapters, duration) {
            hybrid.chapters.mapIndexed { i, c ->
                Triple(c.title, c.startMs, hybrid.chapters.getOrNull(i + 1)?.startMs ?: duration)
            }
        }
    fun chapter(regex: Regex, from: Double, to: Double) =
        chapterSpans.firstOrNull { (title, start, _) ->
            duration > 0 && start >= duration * from && start <= duration * to && regex.containsMatchIn(title)
        }
    val introChapter = chapter(INTRO_REGEX, 0.0, 0.3)
    val recapChapter = chapter(RECAP_REGEX, 0.0, 0.3)
    val creditsChapter = chapter(CREDITS_REGEX, 0.75, 1.0)

    // Community skip times (TheIntroDB, then IntroDB) once we know the length
    val wantOnline = isEpisode && skipTimesLoader != null && settings.onlineSkipTimes
    LaunchedEffect(wantOnline, duration > 0) {
        if (wantOnline && duration > 0 && onlineTimes == null) {
            onlineTimes = runCatching { skipTimesLoader?.invoke(duration) }.getOrNull()
        }
    }

    // Best source first: chapters in the file, then the community databases, then the user's own mark
    val introRange: LongRange? =
        introChapter?.let { it.second..it.third } ?: onlineTimes?.intro ?: localMarked
    val recapRange: LongRange? = recapChapter?.let { it.second..it.third } ?: onlineTimes?.recap
    val creditsStart: Long? = creditsChapter?.second ?: onlineTimes?.creditsStartMs

    /** (label, where to jump) for the skip pill showing right now */
    val activeSkip: Pair<String, Long>? =
        if (!isEpisode || !settings.skipIntro) {
            null
        } else {
            listOf("Skip recap" to recapRange, "Skip intro" to introRange).firstNotNullOfOrNull { (label, range) ->
                range?.takeIf { label !in dismissedSkips && position >= it.first && position < it.last - 1500 }?.let { label to it.last }
            }
        }
    val showIntro = activeSkip != null
    val endStart: Long? =
        creditsStart
            ?: settings.nextEpisodeSeconds.takeIf { it > 0 }?.let { duration - it * 1000L }
    val showNext =
        isEpisode && endStart != null && duration > 60_000 && position >= endStart &&
            !nextDismissed && !hybrid.ended && countdown == null && !advanced
    val autoNext = creditsStart != null && nextEpisode != null
    val canMarkIntro = isEpisode && onMarkIntro != null && introChapter == null && onlineTimes?.intro == null

    fun skipIntro() {
        val (label, end) = activeSkip ?: return
        hybrid.player?.seekTo(end)
        position = end
        dismissedSkips = dismissedSkips + label
    }

    fun markIntro() {
        val begin = markStart
        if (begin == null) {
            markStart = position
        } else {
            if (position > begin + 3000) {
                val range = begin..position
                localMarked = range
                onMarkIntro?.invoke(range)
            }
            markStart = null
        }
        controlsPulse++
    }

    fun playNextFromPill() {
        if (advanced) return
        if (nextEpisode == null) {
            onBack()
            return
        }
        advanced = true
        latestProgress(duration, duration)
        onPlayNext()
    }

    // Credits chapter: the pill fills with gold over 10 seconds, then plays on by itself
    LaunchedEffect(showNext, autoNext) {
        nextProgress = 0f
        if (showNext && autoNext) {
            val steps = 100
            for (i in 1..steps) {
                delay(100)
                nextProgress = i / steps.toFloat()
            }
            playNextFromPill()
        }
    }

    BackHandler {
        when {
            tracksOpen -> tracksOpen = false
            menuOpen -> menuOpen = false
            markStart != null -> markStart = null
            (showIntro || showNext) && !showControls -> {
                if (showNext) nextDismissed = true else activeSkip?.let { dismissedSkips = dismissedSkips + it.first }
            }
            showControls -> hideControls()
            else -> onBack()
        }
    }

    LaunchedEffect(Unit) { rootFocus.requestFocus() }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(rootFocus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (sleeping) {
                        if (event.key == Key.Back) return@onPreviewKeyEvent false
                        sleeping = false
                        hybrid.player?.play()
                        return@onPreviewKeyEvent true
                    }
                    // Media keys work everywhere
                    when (event.key) {
                        Key.MediaPlayPause -> {
                            togglePlay()
                            return@onPreviewKeyEvent true
                        }

                        Key.MediaPlay -> {
                            hybrid.player?.playWhenReady = true
                            controlsPulse++
                            return@onPreviewKeyEvent true
                        }

                        Key.MediaPause -> {
                            hybrid.player?.playWhenReady = false
                            controlsPulse++
                            return@onPreviewKeyEvent true
                        }

                        Key.MediaRewind -> {
                            seekBy(-10_000)
                            return@onPreviewKeyEvent true
                        }

                        Key.MediaFastForward -> {
                            seekBy(30_000)
                            return@onPreviewKeyEvent true
                        }
                    }
                    if (hybrid.errorInfo != null && !menuOpen && !tracksOpen && errorState.handleKey(event.key, errorActions)) {
                        return@onPreviewKeyEvent true
                    }
                    val isOk = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (markStart != null && !showControls && !menuOpen && !tracksOpen && isOk) {
                        markIntro()
                        return@onPreviewKeyEvent true
                    }
                    if ((showIntro || showNext) && !showControls && !menuOpen && !tracksOpen && isOk) {
                        if (showNext) playNextFromPill() else skipIntro()
                        return@onPreviewKeyEvent true
                    }
                    when {
                        countdown != null -> {
                            if (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter) {
                                playNextNow()
                                true
                            } else {
                                false
                            }
                        }

                        tracksOpen -> {
                            when (event.key) {
                                Key.DirectionUp -> {
                                    trackSelection = moveTrackSelection(trackRows, trackSelection, -1)
                                    true
                                }

                                Key.DirectionDown -> {
                                    trackSelection = moveTrackSelection(trackRows, trackSelection, 1)
                                    true
                                }

                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    (trackRows.getOrNull(trackSelection) as? TrackRow.Choice)?.let { hybrid.selectTrack(it.option) }
                                    controlsPulse++
                                    true
                                }

                                Key.DirectionLeft, Key.DirectionRight, Key.Menu -> {
                                    tracksOpen = false
                                    true
                                }

                                else -> false
                            }
                        }

                        menuOpen -> {
                            when (event.key) {
                                Key.DirectionUp -> {
                                    menuSelection = (menuSelection - 1 + choices.size) % choices.size
                                    true
                                }

                                Key.DirectionDown -> {
                                    menuSelection = (menuSelection + 1) % choices.size
                                    true
                                }

                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    menuOpen = false
                                    hybrid.chooseEngine(choices[menuSelection])
                                    true
                                }

                                Key.DirectionLeft, Key.DirectionRight, Key.Menu -> {
                                    menuOpen = false
                                    true
                                }

                                else -> false
                            }
                        }

                        // A button has focus: the remote moves between buttons as normal
                        controlsFocused && showControls -> {
                            controlsPulse++
                            if (event.key == Key.Menu) {
                                openTracks()
                                true
                            } else {
                                false
                            }
                        }

                        else -> {
                            when (event.key) {
                                Key.DirectionLeft -> {
                                    seekBy(-10_000)
                                    true
                                }

                                Key.DirectionRight -> {
                                    seekBy(30_000)
                                    true
                                }

                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionUp, Key.DirectionDown -> {
                                    showAndFocusControls()
                                    true
                                }

                                Key.Menu -> {
                                    openTracks()
                                    true
                                }

                                else -> false
                            }
                        }
                    }
                }.pointerInput(menuOpen, tracksOpen, showControls) {
                    detectTapGestures(onTap = {
                        when {
                            tracksOpen -> tracksOpen = false
                            menuOpen -> menuOpen = false
                            showControls -> hideControls()
                            else -> controlsPulse++
                        }
                    })
                },
    ) {
        hybrid.player?.let { activePlayer ->
            // ExoPlayer: keep the picture's shape (black bars). mpv letterboxes by itself, so it gets the whole screen.
            val presentation = rememberPresentationState(activePlayer, false)
            PlayerSurface(
                player = activePlayer,
                surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .videoAspect(hybrid.aspect, hybrid.engine, presentation.videoSizeDp),
            )
        }

        // ExoPlayer hands us subtitle lines to draw; mpv draws its own
        if (hybrid.engine == Engine.EXO) {
            AndroidView(
                factory = { ctx ->
                    SubtitleView(ctx).apply {
                        setUserDefaultStyle()
                        setUserDefaultTextSize()
                    }
                },
                update = { subtitleView -> subtitleView.setCues(hybrid.cues) },
                modifier = Modifier.fillMaxSize().padding(bottom = 24.dp),
            )
        }

        if (hybrid.buffering && hybrid.error == null) {
            Text("Loading...", color = AxiomColors.TextMuted, fontSize = 16.sp, modifier = Modifier.align(Alignment.Center))
        }

        hybrid.errorInfo?.let { info ->
            ErrorCard(
                info = info,
                actions = errorActions,
                state = errorState,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }

        if (showControls || menuOpen || tracksOpen) {
            // Clock in a glass pill, top right (same as Live TV)
            val clock by produceState(vodClock()) {
                while (true) {
                    value = vodClock()
                    kotlinx.coroutines.delay(15_000)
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

            // Frosted glass card floating over the picture (same family as the Live TV info bar)
            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 22.dp)
                        .shadow(24.dp, RoundedCornerShape(24.dp), ambientColor = Color.Black, spotColor = Color.Black)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xB3121620), Color(0xD90A0C12))))
                        .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(24.dp))
                        .onFocusChanged { controlsFocused = it.hasFocus }
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Poster + title, bottom-left (like the channel logo in live TV)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val artSize = if (artworkSquare) Modifier.size(76.dp) else Modifier.width(72.dp).height(108.dp)
                    val artGlow = rememberArtworkColour(artwork)
                    Box(
                        modifier =
                            artSize
                                .shadow(18.dp, RoundedCornerShape(12.dp), ambientColor = artGlow, spotColor = artGlow)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, Color(0x26FFFFFF), RoundedCornerShape(12.dp))
                                .background(AxiomColors.PanelHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!artwork.isNullOrBlank()) {
                            AsyncImage(
                                model = artwork,
                                contentDescription = null,
                                contentScale = if (artworkSquare) ContentScale.Fit else ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().padding(if (artworkSquare) 6.dp else 0.dp),
                            )
                        } else {
                            Text(request.title.take(2).uppercase(), color = AxiomColors.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Column(modifier = Modifier.weight(1f).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            request.title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            subtitle?.let {
                                Text(it, color = AxiomColors.TextMuted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (hybrid.videoInfo.isNotEmpty()) GlassPill(hybrid.videoInfo)
                        }
                    }
                }
                val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val shown = if (scrubbing && duration > 0) (scrubValue * duration).toLong() else position
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(formatTime(shown), color = Color.White, fontSize = 13.sp)
                    SeekBar(
                        fraction = if (scrubbing) scrubValue else fraction,
                        onScrub = { value ->
                            scrubbing = true
                            scrubValue = value
                            controlsPulse++
                        },
                        onScrubEnd = {
                            if (duration > 0) {
                                val target = (scrubValue * duration).toLong()
                                hybrid.player?.seekTo(target)
                                position = target
                            }
                            scrubbing = false
                        },
                        onStep = { delta -> seekBy(delta) },
                        onFocused = { controlsPulse++ },
                        modifier = Modifier.weight(1f),
                    )
                    Text(if (duration > 0) "-${formatTime(duration - shown)}" else "", color = Color.White, fontSize = 13.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Left: sleep + audio/subs · centre: transport · right: engine
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerPill(sleepLabel, icon = Icons.Rounded.Bedtime, onFocused = { controlsPulse++ }) { SleepTimer.cycle() }
                        PlayerPill("Audio & subtitles", icon = Icons.Rounded.Subtitles, onFocused = { controlsPulse++ }) { openTracks() }
                    }
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerButton(Icons.Rounded.Replay10, "Back 10 seconds", onFocused = { controlsPulse++ }) { seekBy(-10_000) }
                        PlayerButton(
                            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (playing) "Pause" else "Play",
                            big = true,
                            onFocused = { controlsPulse++ },
                            modifier = Modifier.focusRequester(playFocus),
                        ) { togglePlay() }
                        PlayerButton(Icons.Rounded.Forward30, "Forward 30 seconds", onFocused = { controlsPulse++ }) { seekBy(30_000) }
                    }
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val engineLabel =
                            if (hybrid.choice == EngineChoice.AUTO) hybrid.engine.label else "${hybrid.engine.label} (fixed)"
                        if (canMarkIntro) {
                            PlayerPill(
                                when {
                                    markStart != null -> "Intro ends here"
                                    localMarked != null -> "Re-mark intro"
                                    else -> "Mark intro"
                                },
                                gold = markStart != null,
                                icon = Icons.Rounded.Flag,
                                onFocused = { controlsPulse++ },
                            ) { markIntro() }
                        }
                        PlayerPill(hybrid.aspect.label, icon = Icons.Rounded.AspectRatio, onFocused = { controlsPulse++ }) {
                            val next = hybrid.aspect.next()
                            hybrid.changeAspect(next)
                            aspectMemory.set(aspectKey ?: request.key, next)
                        }
                        PlayerPill(engineLabel, icon = Icons.Rounded.Tune, gold = true, onFocused = { controlsPulse++ }) { openMenu() }
                    }
                }
            }
        }

        if (tracksOpen) {
            TrackPanel(
                rows = trackRows,
                selection = trackSelection,
                onPick = { option -> hybrid.selectTrack(option) },
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 32.dp),
            )
        }

        if (markStart != null) {
            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 28.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE60E1626))
                        .border(1.dp, AxiomColors.Gold, RoundedCornerShape(50))
                        .clickable { markIntro() }
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Flag, contentDescription = null, tint = AxiomColors.Gold, modifier = Modifier.size(20.dp))
                Text("Marking the intro · press OK when it ends", color = AxiomColors.Text, fontSize = 15.sp)
            }
        }

        if (showIntro || showNext) {
            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 40.dp, bottom = if (showControls) 230.dp else 48.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (showNext && nextEpisode != null) {
                    NextEpisodeCard(nextEpisode)
                }
                if (showNext) {
                    EndPill(
                        icon = Icons.Rounded.SkipNext,
                        label =
                            when {
                                nextEpisode == null -> "Back to series"
                                nextEpisode.newSeason -> "Next season"
                                else -> "Next episode"
                            },
                        progress = nextProgress,
                        hint = !showControls,
                    ) { playNextFromPill() }
                } else {
                    EndPill(
                        icon = Icons.Rounded.FastForward,
                        label = activeSkip?.first ?: "Skip intro",
                        progress = 0f,
                        hint = !showControls,
                    ) { skipIntro() }
                }
            }
        }

        countdown?.let { seconds ->
            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(32.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xF0141518))
                        .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("UP NEXT", color = AxiomColors.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(nextUpLabel ?: "", color = AxiomColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text("Playing in $seconds s · OK to play now", color = AxiomColors.TextMuted, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DetailButton("Play now", primary = true) { playNextNow() }
                    DetailButton("Cancel") { onBack() }
                }
            }
        }

        if (sleeping) {
            SleepOverlay {
                sleeping = false
                hybrid.player?.play()
            }
        }

        if (menuOpen) {
            EngineMenu(
                hybrid = hybrid,
                choices = choices,
                selection = menuSelection,
                onPick = { choice ->
                    menuOpen = false
                    hybrid.chooseEngine(choice)
                },
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 32.dp),
            )
        }
    }
}

private fun CoroutineScope.launchFocus(requester: FocusRequester) {
    // Wait a frame so the controls exist before moving focus to them
    launch {
        delay(50)
        runCatching { requester.requestFocus() }
    }
}

/** A round transport button; white ring and slight zoom when the remote is on it. */
@Composable
private fun PlayerButton(
    icon: ImageVector,
    label: String,
    big: Boolean = false,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.12f else 1f, label = "buttonScale")
    Box(
        modifier =
            modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.size(if (big) 58.dp else 46.dp)
                .then(
                    if (focused) {
                        Modifier.shadow(16.dp, RoundedCornerShape(50), ambientColor = AxiomColors.Gold, spotColor = AxiomColors.Gold)
                    } else {
                        Modifier
                    },
                ).clip(RoundedCornerShape(50))
                .background(
                    when {
                        big -> AxiomColors.Gold
                        focused -> Color(0x66FFFFFF)
                        else -> Color(0x26FFFFFF)
                    },
                ).then(if (focused) Modifier.border(2.dp, Color.White, RoundedCornerShape(50)) else Modifier)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }.clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (big) AxiomColors.OnGold else Color.White,
            modifier = Modifier.size(if (big) 32.dp else 26.dp),
        )
    }
}

/** A pill button in the player's control bar. */
@Composable
private fun PlayerPill(
    text: String,
    gold: Boolean = false,
    icon: ImageVector? = null,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colour =
        when {
            focused -> AxiomColors.OnGold
            gold -> AxiomColors.Gold
            else -> Color.White
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier
                .then(
                    if (focused) {
                        Modifier.shadow(14.dp, RoundedCornerShape(50), ambientColor = AxiomColors.Gold, spotColor = AxiomColors.Gold)
                    } else {
                        Modifier
                    },
                ).clip(RoundedCornerShape(50))
                .background(
                    when {
                        focused -> AxiomColors.Gold
                        gold -> AxiomColors.GoldTint
                        else -> Color(0x14FFFFFF)
                    },
                ).then(
                    when {
                        focused -> Modifier
                        gold -> Modifier.border(1.dp, Color(0x80E5A00D), RoundedCornerShape(50))
                        else -> Modifier.border(1.dp, Color(0x24FFFFFF), RoundedCornerShape(50))
                    },
                ).onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }.clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = colour, modifier = Modifier.size(18.dp)) }
        Text(text, color = colour, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

/**
 * Seek bar that works with the remote (focus it, then Left/Right skip) and touch
 * (tap or drag).
 */
@Composable
private fun SeekBar(
    fraction: Float,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    onStep: (Long) -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    BoxWithConstraints(
        modifier =
            modifier
                .height(28.dp)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft -> {
                            onStep(-10_000)
                            true
                        }

                        Key.DirectionRight -> {
                            onStep(30_000)
                            true
                        }

                        else -> false
                    }
                }.focusable()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { offset ->
                        onScrub((offset.x / size.width).coerceIn(0f, 1f))
                        onScrubEnd()
                    })
                }.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset -> onScrub((offset.x / size.width).coerceIn(0f, 1f)) },
                        onDragEnd = { onScrubEnd() },
                        onDragCancel = { onScrubEnd() },
                        onHorizontalDrag = { change, _ -> onScrub((change.position.x / size.width).coerceIn(0f, 1f)) },
                    )
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        val barHeight = if (focused) 8.dp else 4.dp
        Box(
            Modifier
                .fillMaxWidth()
                .height(barHeight)
                .clip(RoundedCornerShape(50))
                .background(Color(0x40FFFFFF)),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(barHeight)
                // Glowing gold progress
                .shadow(8.dp, RoundedCornerShape(50), ambientColor = AxiomColors.Gold, spotColor = AxiomColors.Gold)
                .clip(RoundedCornerShape(50))
                .background(AxiomColors.Gold),
        )
        val thumb = if (focused) 18.dp else 12.dp
        Box(
            Modifier
                .offset(x = (maxWidth - thumb) * fraction.coerceIn(0f, 1f))
                .size(thumb)
                .clip(RoundedCornerShape(50))
                .background(Color.White)
                .then(if (focused) Modifier.border(3.dp, AxiomColors.Gold, RoundedCornerShape(50)) else Modifier),
        )
    }
}

private fun vodClock(): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date())


/** What plays after this episode, for the "Next episode" pill */
data class NextEpisodeInfo(
    /** e.g. "S2 E5" */
    val label: String,
    val title: String,
    val image: String?,
    /** true when it's the first episode of the next season */
    val newSeason: Boolean,
)

private val INTRO_REGEX = Regex("""\b(intro|opening|op)\b""", RegexOption.IGNORE_CASE)
private val RECAP_REGEX = Regex("""\b(recap|previously)\b""", RegexOption.IGNORE_CASE)
private val CREDITS_REGEX = Regex("""\b(credits?|ending|end|outro|ed)\b""", RegexOption.IGNORE_CASE)

@Composable
private fun NextEpisodeCard(next: NextEpisodeInfo) {
    Row(
        modifier =
            Modifier
                .width(380.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xE60E1626))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(150.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1B2333)),
        ) {
            if (next.image != null) {
                AsyncImage(
                    model = next.image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Text(
                (if (next.newSeason) "NEXT SEASON · " else "NEXT · ") + next.label,
                color = AxiomColors.Gold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(
                next.title,
                color = AxiomColors.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Gold-ringed glass pill; [progress] fills it with gold from the left (auto-play countdown). */
@Composable
private fun EndPill(
    icon: ImageVector,
    label: String,
    progress: Float,
    hint: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier =
            Modifier
                .glowFocus(focused || hint, shape)
                .clip(shape)
                .background(Color(0xE60E1626))
                .onFocusChanged { focused = it.isFocused }
                .clickable { onClick() },
    ) {
        if (progress > 0f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { scaleX = progress; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) }
                    .background(Color(0x66E5A00D)),
            )
        }
        Row(
            modifier = Modifier.padding(horizontal = 26.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = AxiomColors.Gold, modifier = Modifier.size(26.dp))
            Text(label, color = AxiomColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
