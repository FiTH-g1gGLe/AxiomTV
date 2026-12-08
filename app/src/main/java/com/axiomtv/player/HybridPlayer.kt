@file:OptIn(markerClass = [UnstableApi::class])

package com.axiomtv.player

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File
import com.axiomtv.player.mpv.MpvPlayer
import com.axiomtv.player.mpv.MpvPlayerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import timber.log.Timber
import java.util.Locale

/**
 * AxiomTV's hybrid engine. Picks ExoPlayer or mpv for each stream, and switches
 * automatically when the chosen engine can't play it.
 *
 * Order of choice: user's pinned engine > remembered engine > rules (live = ExoPlayer, VOD = mpv).
 * Switches when: a playback error, nothing playing within the switch delay (Settings), or (ExoPlayer)
 * the stream has audio/video but none of it can be decoded (the "quiet failure").
 *
 * All methods must be called on the main thread.
 */
class HybridPlayer(
    private val context: Context,
    private val memory: EngineMemoryStore,
    private val scope: CoroutineScope,
) {
    /** The current Media3 player, for the video surface. Changes when the engine switches. */
    var player: Player? by mutableStateOf(null)
        private set
    var engine: Engine by mutableStateOf(Engine.EXO)
        private set
    var choice: EngineChoice by mutableStateOf(EngineChoice.AUTO)
        private set
    var buffering by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** The plain-English error (code, title, what to try) behind [error]. */
    var errorInfo by mutableStateOf<ErrorInfo?>(null)
        private set

    /** The last error the engine reported, used to work out which [ErrorInfo] to show. */
    private var lastPlaybackError: PlaybackException? = null
    var videoInfo by mutableStateOf("")
        private set

    /** Current audio/video/subtitle tracks (both engines). */
    var tracks: Tracks by mutableStateOf(Tracks.EMPTY)
        private set

    /** Subtitle lines to draw (ExoPlayer only; mpv draws its own). */
    var cues: List<Cue> by mutableStateOf(emptyList())
        private set

    /** True once a film or episode has played to the end. */
    /** Chapters of the current file (mpv only), used for Skip intro and Next episode. */
    /** Picture shape; ExoPlayer is shaped by the screen, mpv is told directly. */
    var aspect by mutableStateOf(AspectMode.FIT)
        private set

    fun changeAspect(mode: AspectMode) {
        aspect = mode
        (player as? MpvPlayer)?.applyAspect(mode)
    }

    var chapters by mutableStateOf<List<PlaybackChapter>>(emptyList())
        private set

    var ended by mutableStateOf(false)
        private set

    /** Short message such as "Switched to mpv - audio format not supported". */
    var notice by mutableStateOf<String?>(null)
        private set

    /** Increments every time [notice] changes, so the UI can re-show it. */
    var noticeCount by mutableIntStateOf(0)
        private set

    var request: MediaRequest? = null
        private set

    /** Where playback had got to, so a fallback to the other engine resumes there. */
    private fun resumePoint(): Long {
        val p = player ?: return 0
        return if (p.currentPosition > 0) p.currentPosition else 0
    }
    private val triedEngines = mutableSetOf<Engine>()
    private var pinned = false
    private var startJob: Job? = null
    private var timeoutJob: Job? = null
    private var failureHandled = false

    /** mpv only ran out of time on this film (it didn't actually fail), so it's worth one more, longer go. */
    private var mpvTimedOut = false
    private var mpvSecondChance = false

    /** Playback reached READY at least once for the current attempt (so a later error is a drop, not a bad stream). */
    private var hasStarted = false

    private fun loadChapters() {
        val mpv = player as? MpvPlayer ?: return
        scope.launch(Dispatchers.IO) {
            val list = runCatching { mpv.readChapters() }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (player === mpv) {
                    chapters = list.map { PlaybackChapter(it.first, it.second) }
                    if (list.isNotEmpty()) Timber.i("Chapters: %s", list.joinToString { it.first })
                }
            }
        }
    }

    /** Reconnect attempts on the same engine after a mid-playback drop. */
    private var reconnects = 0

    /** mpv starts up in the background; if it wasn't ready to prepare yet, do it as soon as it is. */
    private var pendingPrepare = false

    private val listener =
        object : Player.Listener {
            override fun onPlayerError(playbackError: PlaybackException) {
                if (timeshift != LiveTimeshift.LIVE) {
                    // Something went wrong playing the pause buffer: just go back to live
                    Timber.w(playbackError, "Pause buffer playback failed, back to live")
                    scope.launch { goLive() }
                    return
                }
                Timber.e(playbackError, "%s error (%s)", engine.label, playbackError.errorCodeName)
                lastPlaybackError = playbackError
                val active = player
                // Live stream fell behind the provider's window: jump back to the live edge
                if (playbackError.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && active != null) {
                    Timber.i("Behind live window, rejoining the live edge")
                    active.seekToDefaultPosition()
                    active.prepare()
                    return
                }
                // The stream dropped after it had been playing: reconnect on the same engine first
                if (hasStarted && reconnects < MAX_RECONNECTS && isNetworkError(playbackError)) {
                    reconnects++
                    val attempt = reconnects
                    Timber.w("Stream dropped, reconnecting (%d/%d)", attempt, MAX_RECONNECTS)
                    showNotice("Connection dropped, reconnecting (try $attempt of $MAX_RECONNECTS)")
                    val current = request
                    if (current != null && !current.isLive) {
                        val position = resumePoint()
                        if (position > 0) request = current.copy(startPositionMs = position)
                    }
                    scope.launch {
                        delay(1000L * attempt)
                        triedEngines -= engine
                        start(engine)
                    }
                    return
                }
                fail(describe(playbackError))
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Timber.i("Player state: %s", when (playbackState) { Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "ready"; else -> "ended" })
                buffering = playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_IDLE
                if (playbackState == Player.STATE_ENDED) ended = true
                if (playbackState == Player.STATE_ENDED && timeshift == LiveTimeshift.BEHIND) {
                    Timber.i("Caught up with the pause buffer, back to live")
                    scope.launch { goLive() }
                }
                if (playbackState == Player.STATE_READY) {
                    timeoutJob?.cancel()
                    error = null
                    if (!hasStarted) loadChapters()
                    (player as? MpvPlayer)?.applyAspect(aspect)
                    hasStarted = true
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) videoInfo = "${videoSize.height}p"
            }

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                val p = player ?: return
                if (pendingPrepare && availableCommands.contains(Player.COMMAND_PREPARE)) {
                    pendingPrepare = false
                    Timber.i("%s ready, starting playback", engine.label)
                    p.prepare()
                    p.playWhenReady = true
                    startTimeout(p, engine)
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                cues = cueGroup.cues
            }

            override fun onTracksChanged(tracks: Tracks) {
                this@HybridPlayer.tracks = tracks
                if (engine != Engine.EXO) return
                val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                // Name the formats in the reason, so error reports say exactly what the device couldn't decode
                fun describeFormats(groups: List<Tracks.Group>) =
                    groups.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
                        .joinToString { f -> listOfNotNull(f.sampleMimeType, f.codecs, f.height.takeIf { it > 0 }?.let { "${it}p" }).joinToString(" ") }
                when {
                    audio.isNotEmpty() && audio.none { it.isSupported } -> fail("audio format not supported (${describeFormats(audio)})")
                    video.isNotEmpty() && video.none { it.isSupported } -> fail("video format not supported (${describeFormats(video)})")
                }
            }
        }

    /** Start playing something new. */
    private var lastPlayAt = 0L
    private var liveRetried = false

    // ---- Pause for live TV (see TimeshiftBuffer) ----
    enum class LiveTimeshift { LIVE, PAUSED, BEHIND }

    var timeshift by mutableStateOf(LiveTimeshift.LIVE)
        private set

    /** When live TV was paused, so the screen can show how far behind live you are. */
    var pausedAt by mutableStateOf(0L)
        private set

    /** How far behind live you are, in ms (0 when watching live). */
    var behindMs by mutableStateOf(0L)
        private set

    private val timeshiftBuffer by lazy {
        TimeshiftBuffer(File(context.externalCacheDir ?: context.cacheDir, "timeshift.ts"), sharedHttpClient, USER_AGENT)
    }

    /** Play/Pause on live TV. */
    fun toggleLivePause() {
        when (timeshift) {
            LiveTimeshift.LIVE -> pauseLive()
            LiveTimeshift.PAUSED -> resumeLive()
            LiveTimeshift.BEHIND -> {
                // Already playing from the buffer: an ordinary pause, the buffer keeps filling
                val active = player ?: return
                if (active.playWhenReady) {
                    active.pause()
                    pausedAt = System.currentTimeMillis()
                } else {
                    behindMs += System.currentTimeMillis() - pausedAt
                    active.play()
                }
            }
        }
    }

    private fun pauseLive() {
        val current = request ?: return
        if (!current.isLive || engine != Engine.EXO || errorInfo != null) return
        val active = player ?: return
        startJob?.cancel()
        timeoutJob?.cancel()
        freezeJob?.cancel()
        // Hand the provider connection over to the buffer: one connection, like before
        active.stop()
        timeshiftBuffer.start(current.url, scope)
        pausedAt = System.currentTimeMillis()
        timeshift = LiveTimeshift.PAUSED
        buffering = false
        Timber.i("Live paused, buffering to the device")
    }

    @OptIn(UnstableApi::class)
    private fun resumeLive() {
        val exo = player as? ExoPlayer ?: return goLive()
        if (timeshiftBuffer.finished && timeshiftBuffer.bytesWritten == 0L) {
            // The buffer couldn't download anything: just go back to live
            return goLive()
        }
        behindMs = System.currentTimeMillis() - pausedAt
        val source =
            ProgressiveMediaSource
                .Factory({ timeshiftBuffer.Source() }, extractorsFactory())
                .createMediaSource(MediaItem.fromUri("axiom://timeshift"))
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = true
        timeshift = LiveTimeshift.BEHIND
        Timber.i("Live resumed %d s behind", behindMs / 1000)
    }

    /** Back to what's on now (drops the pause buffer). */
    fun goLive() {
        val current = request ?: return
        val wasShifted = timeshift != LiveTimeshift.LIVE
        resetTimeshift()
        if (!wasShifted) return
        lastPlayAt = 0L
        play(current)
    }

    /** Stop live TV on purpose (sleep timer): also stops the pause buffer downloading. */
    fun stopLive() {
        resetTimeshift()
        freezeJob?.cancel()
        player?.stop()
    }

    private fun resetTimeshift() {
        if (timeshift != LiveTimeshift.LIVE) Timber.i("Pause buffer cleared")
        timeshiftBuffer.clear()
        timeshift = LiveTimeshift.LIVE
        behindMs = 0L
        pausedAt = 0L
    }

    fun play(newRequest: MediaRequest) {
        // The same channel asked for again while it's still starting or playing: ignore it. Opening it twice uses two
        // connections, and on a one-screen provider account the second one never plays.
        val now = System.currentTimeMillis()
        if (newRequest.isLive && newRequest.key == request?.key && errorInfo == null && now - lastPlayAt < 3000) {
            Timber.i("Already starting %s, ignoring the repeat", newRequest.title)
            return
        }
        if (timeshift != LiveTimeshift.LIVE) resetTimeshift()
        lastPlayAt = now
        liveRetried = false
        freezeRecoveries = 0
        startJob?.cancel()
        startJob =
            scope.launch {
                request = newRequest
                triedEngines.clear()
                mpvTimedOut = false
                mpvSecondChance = false
                reconnects = 0
                // Live TV always plays on ExoPlayer: mpv doesn't cope with live streams on TV boxes
                val remembered = if (newRequest.isLive) null else memory.get(newRequest.key)
                pinned = remembered?.pinned == true
                choice =
                    when {
                        remembered?.pinned == true && remembered.engine == Engine.EXO -> EngineChoice.EXO
                        remembered?.pinned == true && remembered.engine == Engine.MPV -> EngineChoice.MPV
                        else -> EngineChoice.AUTO
                    }
                val chosen = remembered?.engine ?: EngineRules.pick(newRequest, memory.settings)
                Timber.i(
                    "Play %s on %s (%s)",
                    newRequest.title,
                    chosen.label,
                    if (remembered != null) "remembered: ${remembered.reason}" else "rules",
                )
                start(chosen)
            }
    }

    /** Try the same channel or film again from the start of the engine choice. */
    fun retry() {
        request?.let { play(it) }
    }

    /** The user picked an engine from the menu. */
    fun chooseEngine(newChoice: EngineChoice) {
        val current = request ?: return
        if (current.isLive && newChoice == EngineChoice.MPV) return
        scope.launch {
            choice = newChoice
            when (newChoice) {
                EngineChoice.AUTO -> {
                    pinned = false
                    memory.forget(current.key)
                }

                EngineChoice.EXO, EngineChoice.MPV -> {
                    pinned = true
                    val pick = if (newChoice == EngineChoice.EXO) Engine.EXO else Engine.MPV
                    memory.remember(current.key, pick, "chosen by you", pinned = true)
                }
            }
            triedEngines.clear()
                mpvTimedOut = false
                mpvSecondChance = false
            val target =
                when (newChoice) {
                    EngineChoice.EXO -> Engine.EXO
                    EngineChoice.MPV -> Engine.MPV
                    EngineChoice.AUTO -> EngineRules.pick(current, memory.settings)
                }
            start(target)
        }
    }

    /** Audio tracks to choose from. */
    fun audioOptions(): List<TrackOption> = options(C.TRACK_TYPE_AUDIO)

    /** Subtitle tracks, with "Off" first. */
    fun subtitleOptions(): List<TrackOption> {
        val list = options(C.TRACK_TYPE_TEXT)
        val off = TrackOption("Off", null, selected = list.none { it.selected }, group = null, index = -1, type = C.TRACK_TYPE_TEXT)
        return listOf(off) + list
    }

    fun selectTrack(option: TrackOption) {
        val p = player ?: return
        val builder = p.trackSelectionParameters.buildUpon()
        val group = option.group
        if (group == null) {
            builder.setTrackTypeDisabled(option.type, true)
        } else {
            builder
                .setTrackTypeDisabled(option.type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.index))
        }
        p.trackSelectionParameters = builder.build()
        Timber.i("Selected %s track: %s", if (option.type == C.TRACK_TYPE_AUDIO) "audio" else "subtitle", option.label)
    }

    private fun options(type: Int): List<TrackOption> =
        tracks.groups
            .filter { it.type == type }
            .flatMap { group ->
                (0 until group.length).map { i ->
                    val format = group.getTrackFormat(i)
                    TrackOption(
                        label = trackName(format, i),
                        detail = trackDetail(format, type),
                        selected = group.isTrackSelected(i),
                        group = group,
                        index = i,
                        type = type,
                    )
                }
            }

    private fun trackName(
        format: Format,
        index: Int,
    ): String {
        val language =
            format.language
                ?.takeIf { it.isNotBlank() && it != "und" }
                ?.let { code -> Locale.forLanguageTag(code).displayLanguage.takeIf { it.isNotBlank() } ?: code.uppercase() }
        val label = format.label?.takeIf { it.isNotBlank() }
        return when {
            label != null && language != null && !label.contains(language, ignoreCase = true) -> "$language · $label"
            label != null -> label
            language != null -> language
            else -> "Track ${index + 1}"
        }
    }

    private fun trackDetail(
        format: Format,
        type: Int,
    ): String? {
        val parts = mutableListOf<String>()
        if (type == C.TRACK_TYPE_AUDIO) {
            when (format.sampleMimeType) {
                MimeTypes.AUDIO_AC3 -> "Dolby Digital"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_DTS -> "DTS"
                MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                MimeTypes.AUDIO_MPEG -> "MP3"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                else -> null
            }?.let { parts += it }
            when (format.channelCount) {
                1 -> "Mono"
                2 -> "Stereo"
                6 -> "5.1"
                8 -> "7.1"
                else -> null
            }?.let { parts += it }
        } else {
            when (format.sampleMimeType ?: format.codecs) {
                MimeTypes.TEXT_SSA -> "ASS"
                MimeTypes.APPLICATION_SUBRIP -> "SRT"
                MimeTypes.APPLICATION_PGS -> "PGS"
                MimeTypes.TEXT_VTT -> "WebVTT"
                else -> null
            }?.let { parts += it }
            if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) parts += "Forced"
            if (format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) parts += "SDH"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private var stoppedInBackground = false

    /** AxiomTV left the screen (Home pressed, another app opened): live TV stops, which frees the provider's screen; films and series pause. */
    fun onAppHidden() {
        if (timeshift != LiveTimeshift.LIVE) resetTimeshift()
        val active = player ?: return
        if (request?.isLive == true) {
            startJob?.cancel()
            timeoutJob?.cancel()
            freezeJob?.cancel()
            active.stop()
            stoppedInBackground = true
            Timber.i("App hidden: live stopped")
        } else {
            active.pause()
            Timber.i("App hidden: paused")
        }
    }

    /** Back on screen: live TV starts the channel again; films and series stay paused until Play. */
    fun onAppShown() {
        if (!stoppedInBackground) return
        stoppedInBackground = false
        lastPlayAt = 0L
        request?.let { play(it) }
    }

    // ---- Freeze watch (live TV): like TiviMate, reopen the stream when the picture stops without an error ----
    private var freezeJob: kotlinx.coroutines.Job? = null
    private var freezeRecoveries = 0
    private var lastFreezeRecovery = 0L

    /**
     * While live TV plays, checks every second that the picture is still moving. If it's stuck buffering, the
     * position stops advancing, or the provider closes the stream, for [LIVE_FREEZE_SECONDS], the stream is reopened.
     * After [MAX_FREEZE_RECOVERIES] reopenings within a minute of each other, the normal error is shown.
     */
    private fun startFreezeWatch() {
        freezeJob?.cancel()
        if (request?.isLive != true) return
        freezeJob =
            scope.launch {
                var lastPosition = -1L
                var stuckSeconds = 0
                while (true) {
                    delay(1000)
                    val active = player ?: continue
                    if (!hasStarted || !active.playWhenReady || errorInfo != null) {
                        stuckSeconds = 0
                        lastPosition = -1L
                        continue
                    }
                    val position = active.currentPosition
                    val stuck =
                        if (active.playbackState == Player.STATE_IDLE) {
                            lastPosition = -1L
                            false
                        } else when (active.playbackState) {
                            // (idle isn't counted: that's AxiomTV stopping on purpose, e.g. the sleep timer)
                            Player.STATE_BUFFERING, Player.STATE_ENDED -> true
                            Player.STATE_IDLE -> false
                            else -> lastPosition >= 0 && position == lastPosition
                        }
                    lastPosition = position
                    stuckSeconds = if (stuck) stuckSeconds + 1 else 0
                    // A minute of good picture since the last reopening: start counting from zero again
                    if (!stuck && freezeRecoveries > 0 && System.currentTimeMillis() - lastFreezeRecovery > 60_000L) freezeRecoveries = 0
                    val closed = active.playbackState == Player.STATE_ENDED
                    if (stuckSeconds >= LIVE_FREEZE_SECONDS || (closed && stuckSeconds >= 2)) {
                        recoverFromFreeze(if (closed) "the provider closed the stream" else "the picture froze")
                        return@launch
                    }
                }
            }
    }

    private fun recoverFromFreeze(why: String) {
        if (freezeRecoveries >= MAX_FREEZE_RECOVERIES) {
            Timber.w("Live stream keeps freezing (%s), giving up after %d tries", why, freezeRecoveries)
            fail("the stream keeps freezing")
            return
        }
        freezeRecoveries++
        lastFreezeRecovery = System.currentTimeMillis()
        Timber.w("Live: %s, reopening the stream (%d/%d)", why, freezeRecoveries, MAX_FREEZE_RECOVERIES)
        showNotice("Picture froze, reconnecting…")
        scope.launch {
            triedEngines -= engine
            start(engine)
        }
    }

    fun release() {
        timeshiftBuffer.clear()
        freezeJob?.cancel()
        startJob?.cancel()
        timeoutJob?.cancel()
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
    }

    private suspend fun start(target: Engine) {
        val current = request ?: return
        if (timeshift != LiveTimeshift.LIVE) resetTimeshift()
        timeoutJob?.cancel()
        failureHandled = false
        hasStarted = false
        chapters = emptyList()
        ended = false
        tracks = Tracks.EMPTY
        cues = emptyList()
        triedEngines += target
        error = null
        errorInfo = null
        lastPlaybackError = null
        videoInfo = ""
        // Logged so "Send report" shows what was tried (logins are blanked when the log is sent)
        Timber.i("Starting %s on %s: %s", if (current.isLive) "live" else "video", target.label, current.url)
        buffering = true
        val active = ensurePlayer(target)
        pendingPrepare = false
        if (target == Engine.MPV) {
            // mpv starts up in the background (slowly the first time on a TV box);
            // wait until it is actually ready instead of sending commands it would ignore
            val started = System.currentTimeMillis()
            withTimeoutOrNull(MPV_READY_TIMEOUT_MS) {
                while (!active.isCommandAvailable(Player.COMMAND_PREPARE) &&
                    !active.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)
                ) {
                    delay(50)
                }
            }
            Timber.i("mpv accepted media after %d ms", System.currentTimeMillis() - started)
        }
        if (!current.isLive && current.startPositionMs > 0) {
            active.setMediaItem(MediaItem.fromUri(current.url), current.startPositionMs)
        } else {
            active.setMediaItem(MediaItem.fromUri(current.url))
        }
        startFreezeWatch()
        if (active.isCommandAvailable(Player.COMMAND_PREPARE)) {
            active.prepare()
            active.playWhenReady = true
            startTimeout(active, target)
        } else {
            Timber.i("%s not ready to prepare yet, waiting", target.label)
            pendingPrepare = true
            active.playWhenReady = true
        }
    }

    /** Counted from the moment the engine actually starts loading the stream. */
    private fun startTimeout(
        active: Player,
        target: Engine,
    ) {
        timeoutJob?.cancel()
        // Live has no other player to switch to, and one-screen providers can take a few seconds to free the last channel
        val limit =
            when {
                request?.isLive == true -> LIVE_START_LIMIT_MS
                // Films and episodes on mpv: big files on slow providers can take a while to open, give it time
                target == Engine.MPV && mpvSecondChance -> MPV_SECOND_CHANCE_MS
                target == Engine.MPV -> maxOf(memory.settings.switchDelaySeconds * 1000L, MPV_START_LIMIT_MS)
                else -> memory.settings.switchDelaySeconds.coerceAtLeast(2) * 1000L
            }
        timeoutJob =
            scope.launch {
                delay(limit)
                if (player === active && active.playbackState != Player.STATE_READY) {
                    Timber.w("%s did not start within %d ms", target.label, limit)
                    val current = request
                    if (current?.isLive == true && !liveRetried) {
                        // One quiet retry: stop, give the provider a moment to free the connection, then open it again
                        liveRetried = true
                        Timber.i("Retrying %s once", current.title)
                        active.stop()
                        delay(2500)
                        if (request === current) start(target)
                    } else {
                        if (target == Engine.MPV) mpvTimedOut = true
                        fail("took too long to start")
                    }
                }
            }
    }

    private fun ensurePlayer(target: Engine): Player {
        val existing = player
        if (existing != null && engine == target) return existing
        existing?.let {
            it.removeListener(listener)
            it.release()
        }
        val created =
            when (target) {
                Engine.EXO -> createExoPlayer()
                Engine.MPV -> MpvPlayer(context, MpvPlayerOptions(enableHardwareDecoding = true, useGpuNext = false, userAgent = USER_AGENT))
            }
        created.addListener(listener)
        engine = target
        player = created
        return created
    }

    private fun fail(reason: String) {
        if (failureHandled) return
        failureHandled = true
        timeoutJob?.cancel()
        val current = request ?: return
        val other = engine.other()
        if (!current.isLive && !pinned && memory.settings.autoFallback && other !in triedEngines) {
            Timber.w("Switching %s -> %s: %s", engine.label, other.label, reason)
            showNotice("Switched to ${other.label} - $reason")
            if (!current.isLive) {
                val position = resumePoint()
                if (position > 0) request = current.copy(startPositionMs = position)
            }
            scope.launch {
                memory.remember(current.key, other, reason, pinned = false)
                start(other)
            }
        } else if (current.isLive && !pinned && engine == Engine.EXO && Engine.MPV !in triedEngines &&
            AxiomErrors.forPlayback(context, lastPlaybackError, reason, true).code == AxiomErrors.UNSUPPORTED_FORMAT_CODE
        ) {
            // Live channel in a format this device's chip can't decode (e.g. old MPEG-2 SD channels on phones):
            // mpv can decode it in software. Only for this play; live TV still starts on ExoPlayer next time.
            Timber.w("Live format not supported on ExoPlayer, trying mpv: %s", reason)
            showNotice("Switched to ${Engine.MPV.label} - this channel's video format needs it")
            scope.launch { start(Engine.MPV) }
        } else if (!current.isLive && engine == Engine.EXO && mpvTimedOut && !mpvSecondChance) {
            // ExoPlayer can't play this one (e.g. HEVC/AV1 10-bit the chip can't decode) and mpv only ran out of
            // time rather than failing: give mpv one longer go before showing an error
            mpvSecondChance = true
            Timber.w("ExoPlayer failed (%s), giving mpv a longer second go", reason)
            showNotice("Still opening - giving ${Engine.MPV.label} longer")
            val position = resumePoint()
            if (position > 0) request = current.copy(startPositionMs = position)
            scope.launch { start(Engine.MPV) }
        } else {
            val info = AxiomErrors.forPlayback(context, lastPlaybackError, reason, current.isLive)
            Timber.w("Showing error %d (%s): %s", info.code, info.title, reason)
            errorInfo = info
            error = "${info.title} (error ${info.code})"
            if (info.source == ErrorSource.AXIOMTV) {
                com.axiomtv.CrashReporter.reportError(
                    context,
                    "Error ${info.code} (${info.title}) on ${engine.label}: $reason\n" +
                        "Playing: ${current.title} | live: ${current.isLive} | " +
                        "player error: ${lastPlaybackError?.errorCodeName ?: "none"} ${lastPlaybackError?.message.orEmpty()}",
                )
            }
            if (!pinned) {
                scope.launch { memory.forget(current.key) }
            }
        }
    }

    private fun showNotice(message: String) {
        notice = message
        noticeCount++
    }

    @OptIn(UnstableApi::class)
    private fun extractorsFactory(): DefaultExtractorsFactory =
        DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            ).setConstantBitrateSeekingEnabled(true)

    private fun createExoPlayer(): ExoPlayer {
        val renderers =
            DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true)
        // Xtream servers usually redirect (302) each stream, sometimes between http and https.
        val httpFactory = OkHttpDataSource.Factory(sharedHttpClient).setUserAgent(USER_AGENT)
        // MPEG-TS (most IPTV live channels): start on the first decodable frame instead of waiting
        // for a full keyframe, and allow seeking in streams without an index (some IPTV films)
        val extractors = extractorsFactory()
        val mediaSourceFactory =
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, httpFactory), extractors)
                // Providers drop segments now and then: retry harder before giving up
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
        val loadControl =
            if (request?.isLive == true) {
                // Live TV: start showing the picture after ~1 s of video instead of the default 2.5 s
                DefaultLoadControl
                    .Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
                    .build()
            } else {
                // Films: keep a bigger cushion so a slow provider doesn't cause buffering pauses
                DefaultLoadControl
                    .Builder()
                    .setBufferDurationsMs(20_000, 60_000, 2_000, 4_000)
                    .build()
            }
        return ExoPlayer
            .Builder(context, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build()
            .apply {
                setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    true,
                )
            }
    }

    private fun describe(error: PlaybackException): String =
        when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            -> "format not supported"

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            -> "stream format problem"

            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "server refused the stream"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> "network problem"

            else -> error.errorCodeName.lowercase().removePrefix("error_code_").replace('_', ' ')
        }

    companion object {
        /** One shared HTTP client keeps connections warm between channel changes. */
        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
        private const val MAX_RECONNECTS = 3

        /** Seconds of a frozen live picture before AxiomTV reopens the stream. */
        private const val LIVE_FREEZE_SECONDS = 6

        /** Reopenings in a row (less than a minute of good picture between them) before showing an error. */
        private const val MAX_FREEZE_RECOVERIES = 5

        private fun isNetworkError(error: PlaybackException) =
            error.errorCode in
                setOf(
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    PlaybackException.ERROR_CODE_REMOTE_ERROR,
                    PlaybackException.ERROR_CODE_TIMEOUT,
                    PlaybackException.ERROR_CODE_UNSPECIFIED,
                )
        private const val MPV_READY_TIMEOUT_MS = 15_000L
        private const val USER_AGENT = "AxiomTV"
    }
}

/** One choice in the audio or subtitle picker. group == null means "Off". */
data class TrackOption(
    val label: String,
    val detail: String?,
    val selected: Boolean,
    val group: Tracks.Group?,
    val index: Int,
    val type: Int,
)

/** How long a live channel gets to start before AxiomTV retries (once) and then shows an error. */
private const val LIVE_START_LIMIT_MS = 12_000L
private const val MPV_START_LIMIT_MS = 10_000L
private const val MPV_SECOND_CHANCE_MS = 25_000L
