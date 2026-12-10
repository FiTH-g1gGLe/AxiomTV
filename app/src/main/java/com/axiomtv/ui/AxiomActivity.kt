package com.axiomtv.ui

import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.runtime.produceState
import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.axiomtv.data.AxiomRepository
import kotlinx.coroutines.launch
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.axiomtv.AxiomLog
import com.axiomtv.data.AccountEntity
import com.axiomtv.data.MovieEntity
import com.axiomtv.data.SeriesEntity
import com.axiomtv.library.LibraryViewModel
import com.axiomtv.xtream.XtreamEpisode
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber

/**
 * AxiomTV's own start screen. Replaces Wholphin's Jellyfin flow as the launcher.
 */
@AndroidEntryPoint
class AxiomActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AxiomLog.install()
        Timber.i("AxiomActivity started")

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            AxiomTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = AxiomColors.Background) {
                    AxiomApp()
                }
            }
        }
    }
}

/** Screens opened on top of a section (detail pages and players). */
private sealed interface Screen {
    data class MovieDetail(
        val movie: MovieEntity,
    ) : Screen

    data class SeriesDetail(
        val series: SeriesEntity,
    ) : Screen

    data class PlayMovie(
        val movie: MovieEntity,
        val startPositionMs: Long,
    ) : Screen

    data class PlayCatchup(
        val channel: com.axiomtv.data.ChannelEntity,
        val programme: com.axiomtv.data.ProgrammeEntity,
    ) : Screen

    data class PlayEpisode(
        val series: SeriesEntity,
        val episode: XtreamEpisode,
        val seasonEpisodes: List<XtreamEpisode>,
        val startPositionMs: Long,
    ) : Screen
}

@Composable
private fun AxiomApp(
    viewModel: AxiomViewModel = hiltViewModel(),
    licence: LicenceViewModel = hiltViewModel(),
) {
    // Opening the app (or coming back from standby) quietly updates the guide if it's due
    @Suppress("DEPRECATION")
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        com.axiomtv.work.GuideUpdateWorker.schedule(appContext)
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                    viewModel.checkGuide()
                    viewModel.checkProviderAccount()
                    licence.refresh()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val state by viewModel.accountState.collectAsState()
    val manager = licence.manager

    // Paywall: only when switched on in the licence admin page and this device isn't unlocked
    if (manager.undecided && !manager.info.offline) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = AxiomColors.Gold)
        }
        return
    }
    if (manager.locked) {
        val activity = LocalContext.current as? Activity
        LaunchedEffect(Unit) { viewModel.checkForUpdate() }
        Box(Modifier.fillMaxSize()) {
            PaywallScreen(
                licence = licence,
                onExit = { if (manager.previewing) manager.previewing = false else activity?.finish() },
            )
            UpdatePrompt(viewModel, Modifier.align(Alignment.BottomEnd))
        }
        BackHandler { if (manager.previewing) manager.previewing = false else activity?.finish() }
        return
    }

    // When the free trial runs out while the app is open, check again so the paywall appears
    val trialEnds = manager.info.trialEndsMs
    LaunchedEffect(trialEnds) {
        if (trialEnds != null) {
            val wait = trialEnds - System.currentTimeMillis()
            if (wait > 0) {
                kotlinx.coroutines.delay(wait + 1_000)
                licence.refresh()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    when (val current = state) {
        AccountState.Loading -> {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AxiomColors.Gold)
            }
        }

        AccountState.SignedOut -> {
            LoginScreen(viewModel)
        }

        is AccountState.SignedIn -> {
            // Expired / suspended provider account: a full-screen notice instead of the home screen
            LaunchedEffect(current.account.id) { viewModel.checkProviderAccount(force = true) }
            val providerProblem by viewModel.providerProblem.collectAsState()
            val endsSoon by viewModel.providerEndsSoon.collectAsState()
            val problem = providerProblem
            if (problem != null) {
                ProviderAccountScreen(problem, viewModel)
            } else {
                AppShell(viewModel = viewModel, account = current.account)
            }
            endsSoon?.let { ProviderEndsSoonNote(it, Modifier.align(Alignment.BottomStart)) }
        }
    }
    if (manager.info.inTrial) TrialNote(manager.info.trialDaysLeft, Modifier.align(Alignment.TopEnd))
    }
}

/** Small "free trial" note shown for a few seconds when the app opens. */
@Composable
private fun TrialNote(
    daysLeft: Int,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(8_000)
        visible = false
    }
    androidx.compose.animation.AnimatedVisibility(visible = visible, modifier = modifier, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        androidx.compose.material3.Text(
            if (daysLeft <= 1) "Free trial · last day" else "Free trial · $daysLeft days left",
            color = AxiomColors.Gold,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier =
                Modifier
                    .padding(18.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                    .background(androidx.compose.ui.graphics.Color(0xE6141518))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun AppShell(
    viewModel: AxiomViewModel,
    account: AccountEntity,
    library: LibraryViewModel = hiltViewModel(),
) {
    var section by remember { mutableStateOf(if (viewModel.settings.startScreen == "live") Section.LIVE else Section.HOME) }
    val stack = remember { mutableStateListOf<Screen>() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var lastBackPress by remember { mutableLongStateOf(0L) }
    val favouriteChannels by viewModel.favouriteChannels.collectAsState()
    val recentChannels by viewModel.recentChannels.collectAsState()

    fun pop() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    LaunchedEffect(Unit) { viewModel.checkForUpdate() }

    BackHandler(enabled = stack.isNotEmpty()) { pop() }
    BackHandler(enabled = stack.isEmpty() && section != Section.LIVE && section != Section.HOME) { section = Section.HOME }
    BackHandler(enabled = stack.isEmpty() && section == Section.HOME) {
        if (System.currentTimeMillis() - lastBackPress < 2000) {
            (context as? Activity)?.finish()
        } else {
            lastBackPress = System.currentTimeMillis()
            Toast.makeText(context, "Press Back again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    val focusMemories = remember { mutableMapOf<Section, FocusMemory>() }
    // When the update card's buttons go (Later, or the download starts), put the highlight back where you were
    LaunchedEffect(viewModel.availableUpdate == null, viewModel.updateProgress == null) {
        kotlinx.coroutines.delay(120)
        if (stack.isEmpty()) focusMemories[section]?.restoreOrFallback()
    }
    val screenStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    Box(modifier = Modifier.fillMaxSize()) {
    when (val top = stack.lastOrNull()) {
        null -> {
            when (section) {
                Section.LIVE ->
                    LiveScreen(
                        viewModel = viewModel,
                        account = account,
                        onNavigate = { section = it },
                        onPlayCatchup = { channel, programme -> stack.add(Screen.PlayCatchup(channel, programme)) },
                    )
                Section.HOME, Section.SEARCH, Section.MOVIES, Section.SERIES, Section.SETTINGS, Section.CATCHUP -> {
                    AmbientBackdrop()
                    // Each screen remembers its highlighted tile and scroll position while a film, series or player is open
                    val memory = focusMemories.getOrPut(section) { FocusMemory() }
                    LaunchedEffect(section) {
                        kotlinx.coroutines.delay(150)
                        memory.restore()
                    }
                    Row(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier =
                                Modifier.onPreviewKeyEvent { event ->
                                    // Right from the side menu goes back to the tile you were on, not the nearest one
                                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight && memory.restore()
                                },
                        ) {
                            NavRail(
                                current = section,
                                onSelect = { section = it },
                                onRefresh = { library.sync() },
                                refreshing = library.syncing,
                                updateAvailable = viewModel.availableUpdate != null && viewModel.updateProgress == null,
                                onUpdate = { startAppUpdate(context, viewModel) },
                            )
                        }
                        androidx.compose.runtime.CompositionLocalProvider(LocalFocusMemory provides memory) {
                        screenStates.SaveableStateProvider(section.name) {
                        Box(modifier = Modifier.weight(1f)) {
                            when (section) {
                                Section.MOVIES -> MoviesSection(library, viewModel.settings) { stack.add(Screen.MovieDetail(it)) }
                                Section.SERIES -> SeriesSection(library, viewModel.settings) { stack.add(Screen.SeriesDetail(it)) }
                                Section.SETTINGS -> SettingsScreen(viewModel = viewModel, library = library, account = account)
                                Section.CATCHUP ->
                                    CatchupScreen(viewModel = viewModel, account = account) { channel, programme ->
                                        stack.add(Screen.PlayCatchup(channel, programme))
                                    }
                                Section.SEARCH ->
                                    SearchScreen(
                                        library = library,
                                        onPlayChannel = { channel ->
                                            // Open the channel's own group, so the guide lands on it among its neighbours
                                            viewModel.selectCategory(channel.categoryId)
                                            viewModel.lastChannelId = channel.streamId
                                            section = Section.LIVE
                                        },
                                        onOpenMovie = { stack.add(Screen.MovieDetail(it)) },
                                        onOpenSeries = { stack.add(Screen.SeriesDetail(it)) },
                                    )
                                else ->
                                    HomeScreen(
                                        library = library,
                                        providerAccount = viewModel.providerAccount.collectAsState().value,
                                        accountName = account.name,
                                        accountUsername = account.username,
                                        onOpenAccount = { section = Section.SETTINGS },
                                        favouriteChannels = favouriteChannels,
                                        recentChannels = recentChannels,
                                        onRemoveRecentChannel = { viewModel.removeRecentChannel(it.streamId) },
                                        onClearRecentChannels = { viewModel.clearRecentChannels() },
                                        onPlayRecentChannel = { channel ->
                                            viewModel.selectCategory(channel.categoryId)
                                            viewModel.lastChannelId = channel.streamId
                                            section = Section.LIVE
                                        },
                                        onPlayChannel = { channel ->
                                            viewModel.selectCategory(AxiomRepository.FAVOURITES_CATEGORY)
                                            viewModel.lastChannelId = channel.streamId
                                            section = Section.LIVE
                                        },
                                        onOpenMovie = { stack.add(Screen.MovieDetail(it)) },
                                        onPlayMovie = { movie, start -> stack.add(Screen.PlayMovie(movie, start)) },
                                        onOpenSeries = { stack.add(Screen.SeriesDetail(it)) },
                                        onContinue = { entry ->
                                            scope.launch {
                                                if (entry.kind == "movie") {
                                                    library.findMovie(entry.mediaId)?.let { stack.add(Screen.PlayMovie(it, entry.positionMs)) }
                                                } else {
                                                    val series = entry.seriesId?.let { library.findSeries(it) }
                                                    if (series != null) {
                                                        // Play the episode straight away; fall back to the series page
                                                        val season =
                                                            library.seasonsFor(series).values.firstOrNull { list ->
                                                                list.any { it.id == entry.mediaId }
                                                            }
                                                        val episode = season?.firstOrNull { it.id == entry.mediaId }
                                                        if (season != null && episode != null) {
                                                            stack.add(Screen.PlayEpisode(series, episode, season, entry.positionMs))
                                                        } else {
                                                            stack.add(Screen.SeriesDetail(series))
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                    )
                            }
                        }
                        }
                        }
                    }
                }
            }
        }

        is Screen.MovieDetail -> {
            key(top) {
                // Saved state: scroll position and highlighted button survive playing the film and coming back
                screenStates.SaveableStateProvider("movie|${top.movie.streamId}") {
                    MovieDetailScreen(top.movie, library) { start -> stack.add(Screen.PlayMovie(top.movie, start)) }
                }
            }
        }

        is Screen.SeriesDetail -> {
            key(top) {
                // Saved state: the season, scroll position and the episode you played survive playing it and coming back
                screenStates.SaveableStateProvider("series|${top.series.seriesId}") {
                    SeriesDetailScreen(top.series, library, viewModel.settings) { episode, seasonEpisodes, start ->
                        stack.add(Screen.PlayEpisode(top.series, episode, seasonEpisodes, start))
                    }
                }
            }
        }

        is Screen.PlayMovie -> {
            key(top) {
                val request = remember { library.movieRequest(top.movie, top.startPositionMs) }
                if (request == null) {
                    LaunchedEffect(Unit) { pop() }
                } else {
                    VodPlayerScreen(
                        request = request,
                        subtitle = top.movie.year?.toString(),
                        artwork = top.movie.poster,
                        engineMemory = viewModel.engineMemory,
                        onProgress = { position, duration -> library.saveMovieProgress(top.movie, position, duration) },
                        onEnded = { pop() },
                        onBack = { pop() },
                    )
                }
            }
        }

        is Screen.PlayCatchup -> {
            key(top) {
                val request by androidx.compose.runtime.produceState<com.axiomtv.player.MediaRequest?>(null) {
                    value = viewModel.catchupRequest(account, top.channel, top.programme)
                }
                request?.let { ready ->
                    VodPlayerScreen(
                        request = ready,
                        subtitle = "Catch-up · ${top.channel.name}",
                        artwork = top.channel.logo,
                        artworkSquare = true,
                        engineMemory = viewModel.engineMemory,
                        onProgress = { _, _ -> },
                        onEnded = { pop() },
                        onBack = { pop() },
                    )
                } ?: Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AxiomColors.Gold)
                }
            }
        }

        is Screen.PlayEpisode -> {
            key(top) {
                val request = remember { library.episodeRequest(top.series, top.episode, top.startPositionMs) }
                if (request == null) {
                    LaunchedEffect(Unit) { pop() }
                } else {
                    // Next in this season, or the first episode of the next season
                    val sameSeasonNext =
                        top.seasonEpisodes.getOrNull(top.seasonEpisodes.indexOfFirst { it.id == top.episode.id } + 1)
                    val nextPair by produceState<Pair<XtreamEpisode, List<XtreamEpisode>>?>(
                        initialValue = sameSeasonNext?.let { it to top.seasonEpisodes },
                    ) {
                        if (sameSeasonNext == null) {
                            value =
                                runCatching {
                                    library.seasonsFor(top.series)
                                        .filterKeys { it > top.episode.season }
                                        .toSortedMap()
                                        .values
                                        .map { list -> list.distinctBy { it.episode }.sortedBy { it.episode } }
                                        .firstOrNull { it.isNotEmpty() }
                                        ?.let { it.first() to it }
                                }.getOrNull()
                        }
                    }
                    VodPlayerScreen(
                        request = request,
                        subtitle = top.episode.title,
                        artwork = top.series.poster,
                        engineMemory = viewModel.engineMemory,
                        onProgress = { position, duration ->
                            library.saveEpisodeProgress(
                                top.series,
                                top.episode,
                                position,
                                duration,
                                next = nextPair?.first,
                            )
                        },
                        onEnded = {
                            val next = nextPair
                            pop()
                            if (next != null) {
                                stack.add(Screen.PlayEpisode(top.series, next.first, next.second, 0))
                            }
                        },
                        onBack = { pop() },
                        nextUpLabel = nextPair?.first?.let { "S${it.season} E${it.episode} · ${it.title}" },
                        isEpisode = true,
                        aspectKey = "series:${top.series.seriesId}",
                        skipTimesLoader = { durationMs -> library.skipTimes(top.series, top.episode, durationMs) },
                        markedIntro = remember { viewModel.engineMemory.settings.markedIntro(top.series.seriesId.toString()) },
                        onMarkIntro = { range -> viewModel.engineMemory.settings.saveMarkedIntro(top.series.seriesId.toString(), range) },
                        // Worked out once per episode, not on every redraw of the player
                        nextEpisode =
                            remember(nextPair?.first, top.episode) {
                                nextPair?.first?.let {
                                    NextEpisodeInfo(
                                        label = "S${it.season} E${it.episode}",
                                        // "MobLand - S01E03 - Plan B" -> "Plan B"
                                        title = it.title.replace(EPISODE_PREFIX, "").ifBlank { it.title },
                                        image = it.image ?: top.series.backdrop,
                                        newSeason = it.season != top.episode.season,
                                    )
                                }
                            },
                    )
                }
            }
        }
    }

    UpdatePrompt(viewModel, Modifier.align(Alignment.BottomEnd), takeFocus = stack.isEmpty() && section != Section.LIVE)
    }
}

@Composable
private fun UpdatePrompt(
    viewModel: AxiomViewModel,
    modifier: Modifier = Modifier,
    takeFocus: Boolean = false,
) {
    val context = LocalContext.current
    viewModel.availableUpdate?.let { release ->
        UpdateCard(
            version = release.version.toString(),
            progress = viewModel.updateProgress,
            onInstall = { startAppUpdate(context, viewModel) },
            onLater = { viewModel.dismissUpdate() },
            modifier = modifier,
            takeFocus = takeFocus,
        )
    }
}

@Composable
private fun MoviesSection(
    library: LibraryViewModel,
    settings: com.axiomtv.AppSettings,
    onOpen: (MovieEntity) -> Unit,
) {
    val movies by library.movies.collectAsState()
    val categories by library.movieCategories.collectAsState()
    val selected by library.movieCategory.collectAsState()
    val sort by library.movieSort.collectAsState()
    val progress by library.movieProgress.collectAsState()

    val items =
        remember(movies, progress) {
            movies.map { movie ->
                val p = progress[movie.streamId]
                PosterItem(
                    key = movie.streamId,
                    title = movie.name,
                    subtitle = movie.year?.toString(),
                    poster = movie.poster,
                    badge = movie.quality,
                    progress = p?.takeIf { !it.finished && it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs },
                    watched = p?.finished == true,
                    rating = movie.rating,
                )
            }
        }

    LibraryGrid(
        title = "Movies",
        favouritesLabel = "My Films",
        items = items,
        categories = categories,
        selectedCategory = selected,
        onSelectCategory = { library.selectMovieCategory(it) },
        sortLabel = sort.label,
        onCycleSort = { library.cycleMovieSort() },
        syncing = library.syncing,
        syncStatus = library.syncStatus,
        onOpen = { item -> movies.firstOrNull { it.streamId == item.key }?.let(onOpen) },
        style = LibraryStyle.from(settings.movieStyle),
        onCycleStyle = { settings.updateMovieStyle(LibraryStyle.from(settings.movieStyle).next().name) },
    )
}

@Composable
private fun SeriesSection(
    library: LibraryViewModel,
    settings: com.axiomtv.AppSettings,
    onOpen: (SeriesEntity) -> Unit,
) {
    val series by library.series.collectAsState()
    val categories by library.seriesCategories.collectAsState()
    val selected by library.seriesCategory.collectAsState()
    val sort by library.seriesSort.collectAsState()

    val items =
        remember(series) {
            series.map { show ->
                PosterItem(
                    key = show.seriesId,
                    title = show.name,
                    subtitle = show.year?.toString(),
                    poster = show.poster,
                    badge = null,
                    progress = null,
                    watched = false,
                    rating = show.rating,
                    backdrop = show.backdrop,
                    overview = show.plot,
                )
            }
        }

    LibraryGrid(
        title = "Series",
        favouritesLabel = "My Series",
        items = items,
        categories = categories,
        selectedCategory = selected,
        onSelectCategory = { library.selectSeriesCategory(it) },
        sortLabel = sort.label,
        onCycleSort = { library.cycleSeriesSort() },
        syncing = library.syncing,
        syncStatus = library.syncStatus,
        onOpen = { item -> series.firstOrNull { it.seriesId == item.key }?.let(onOpen) },
        style = LibraryStyle.from(settings.seriesStyle),
        onCycleStyle = { settings.updateSeriesStyle(LibraryStyle.from(settings.seriesStyle).next().name) },
    )
}

@Composable
private fun UpdateCard(
    version: String,
    progress: String?,
    onInstall: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    takeFocus: Boolean = false,
) {
    // The card sits in a corner the remote can't reach by moving around, so Install takes the highlight once
    // (only on menu screens: never over live TV or a film). The side menu also has an Update button.
    val install = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(version, takeFocus) {
        if (takeFocus) {
            kotlinx.coroutines.delay(400)
            runCatching { install.requestFocus() }
        }
    }
    androidx.compose.foundation.layout.Column(
        modifier =
            modifier
                .padding(24.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                .background(androidx.compose.ui.graphics.Color(0xF0141518))
                .padding(18.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        androidx.compose.material3.Text("UPDATE AVAILABLE", color = AxiomColors.Gold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        androidx.compose.material3.Text("AxiomTV $version", color = AxiomColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (progress != null) {
            androidx.compose.material3.Text(progress, color = AxiomColors.TextMuted, fontSize = 14.sp)
        } else {
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                DetailButton("Install", primary = true, modifier = Modifier.focusRequester(install), onClick = onInstall)
                DetailButton("Later", onClick = onLater)
            }
        }
    }
}

/** "MobLand - S01E03 - " at the start of an episode title. Built once: compiling it on every redraw froze slow devices. */
private val EPISODE_PREFIX = Regex("""^.*?\bS\d{1,2}\s*E\d{1,3}\b\s*[-–:·]?\s*""", RegexOption.IGNORE_CASE)
