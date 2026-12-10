package com.axiomtv.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.Icons
import com.axiomtv.BackupFiles
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.axiomtv.BuildConfig
import com.axiomtv.AxiomLog
import com.axiomtv.data.AccountEntity
import com.axiomtv.library.LibraryViewModel
import com.axiomtv.player.Engine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    viewModel: AxiomViewModel,
    library: LibraryViewModel,
    account: AccountEntity,
    licence: LicenceViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(),
) {
    val context = LocalContext.current
    val settings = viewModel.settings
    var showSourceDialog by remember { mutableStateOf(false) }
    var managingGroups by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var backupStatus by remember { mutableStateOf<String?>(null) }
    var pendingBackup by remember { mutableStateOf<String?>(null) }
    val saveLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val text = pendingBackup
            pendingBackup = null
            if (uri != null && text != null) {
                backupStatus =
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                        "Backup saved"
                    }.getOrElse { "Couldn't save" }
                Toast.makeText(context, backupStatus, Toast.LENGTH_SHORT).show()
            }
        }
    val openLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val text = runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }.getOrNull()
                backupStatus = if (text == null) "Couldn't read the file" else viewModel.restoreBackup(text) ?: "Restored"
                Toast.makeText(context, backupStatus, Toast.LENGTH_SHORT).show()
            }
        }
    // Kept outside the group manager so the list stays scrolled where it was when you come back from it
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val memory = LocalFocusMemory.current
    if (managingGroups) {
        GroupManager(viewModel = viewModel, onBack = { managingGroups = false })
        return
    }
    val firstRow = remember { FocusRequester() }
    // First visit: top row. Coming back (from the group manager or another page): the row you were on
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(60)
        if (memory?.restore() != true) runCatching { firstRow.requestFocus() }
    }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun engineName(engine: Engine) = if (engine == Engine.EXO) "ExoPlayer" else "mpv"
    val dateFormat = remember { SimpleDateFormat("d MMM yyyy, HH:mm", Locale.UK) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 40.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item { Text("Settings", color = AxiomColors.Text, fontSize = 30.sp, fontWeight = FontWeight.Bold) }

        item { SettingsHeader("Playback", Icons.Rounded.PlayCircle) }
        item {
            SettingsRow(
                "Live TV engine",
                "ExoPlayer",
                hint = "Live channels always use ExoPlayer, which handles live streams best.",
                modifier = Modifier.focusRequester(firstRow),
            ) { }
        }
        item {
            SettingsRow(
                "Films & series engine",
                "${engineName(settings.vodEngine)} first",
                hint = "Which engine films, episodes and catch-up start on.",
            ) { settings.updateVodEngine(if (settings.vodEngine == Engine.MPV) Engine.EXO else Engine.MPV) }
        }
        item {
            SettingsRow(
                "Switch engine automatically",
                if (settings.autoFallback) "On" else "Off",
                hint = "If an engine can't play something, try the other one.",
            ) { settings.updateAutoFallback(!settings.autoFallback) }
        }
        item {
            SettingsRow(
                "Switch engine after",
                "${settings.switchDelaySeconds} seconds",
                hint = "How long an engine gets to start before trying the other one.",
            ) {
                val options = listOf(4, 8, 15)
                val next = options.getOrElse(options.indexOf(settings.switchDelaySeconds) + 1) { options.first() }
                settings.updateSwitchDelay(next)
            }
        }
        item {
            SettingsRow("Forget engine choices", null, hint = "Clears the engine remembered for each channel and film.") {
                viewModel.forgetEngineChoices()
                toast("Engine choices cleared")
            }
        }

        item { SettingsHeader("Start-up", Icons.Rounded.PowerSettingsNew) }
        item {
            SettingsRow("Open the app on", if (settings.startScreen == "live") "Live TV" else "Home") {
                settings.updateStartScreen(if (settings.startScreen == "live") "home" else "live")
            }
        }

        item { SettingsHeader("TV guide & channels", Icons.Rounded.LiveTv) }
        item {
            SettingsRow("TV guide source", if (account.epgUrl == null) "Provider's guide" else "Custom link", modifier = Modifier.returnFocusWhenClosed(showSourceDialog)) {
                showSourceDialog = true
            }
        }
        item {
            val updated =
                (if (account.lastEpgSync > 0) "Last updated ${dateFormat.format(Date(account.lastEpgSync))}" else "Not loaded yet") +
                    " · updates by itself every 12 hours" + (viewModel.guideError?.let { " · $it" } ?: "")
            SettingsRow("Update TV guide now", viewModel.guideStatus ?: if (viewModel.guideBusy) "Updating..." else null, hint = updated) {
                viewModel.refreshGuide(silent = false)
            }
        }
        item {
            SettingsRow("Refresh channel list now", if (viewModel.busy) viewModel.busyMessage else null) { viewModel.refresh() }
        }
        item {
            val hideSd = viewModel.groupPrefs.prefsFlow.collectAsState().value.hideSd
            SettingsRow(
                "Hide SD channels",
                if (hideSd) "On" else "Off",
                hint = "Hides a channel's SD version when there's an HD or better version. Channels that only come in SD stay.",
            ) { viewModel.groupPrefs.set(viewModel.groupPrefs.current.copy(hideSd = !hideSd)) }
        }
        item {
            val hiddenCount = viewModel.groupPrefs.prefsFlow.collectAsState().value.hidden.size
            SettingsRow(
                "Channel groups",
                if (hiddenCount > 0) "$hiddenCount hidden" else null,
                hint = "Hide groups you never watch and choose their order.",
            ) { managingGroups = true }
        }

        item { SettingsHeader("Films & series", Icons.Rounded.Movie) }
        item {
            SettingsRow("Refresh films & series now", library.syncStatus ?: if (library.syncing) "Loading..." else null) { library.sync() }
        }
        item {
            SettingsRow(
                "Artwork & cast (TMDB)",
                if (library.tmdbEnabled) "On" else "Off",
                hint = if (library.tmdbEnabled) "Fanart, cast and ratings from TMDB" else "Add the TMDB_API_KEY secret on GitHub to turn this on",
            ) { }
        }

        item {
            SettingsRow(
                "Next episode button",
                when (settings.nextEpisodeSeconds) {
                    0 -> "Only with a credits chapter"
                    else -> "Last ${settings.nextEpisodeSeconds} seconds"
                },
                hint = "Shown near the end of an episode. With a credits chapter it appears when the credits start and plays on by itself.",
            ) {
                val options = listOf(30, 45, 60, 0)
                settings.updateNextEpisodeSeconds(options.getOrElse(options.indexOf(settings.nextEpisodeSeconds) + 1) { options.first() })
            }
        }
        item {
            SettingsRow(
                "Skip intro & recap buttons",
                if (settings.skipIntro) "On" else "Off",
                hint = "Shown during the intro or \"previously on\" recap when we know where it is.",
            ) { settings.updateSkipIntro(!settings.skipIntro) }
        }
        item {
            SettingsRow(
                "Online skip times",
                if (settings.onlineSkipTimes) "On" else "Off",
                hint = "Looks up intro, recap and credits times from TheIntroDB and IntroDB when the file doesn't have them.",
            ) { settings.updateOnlineSkipTimes(!settings.onlineSkipTimes) }
        }

        item { SettingsHeader("Backup", Icons.Rounded.Backup) }
        item {
            SettingsRow(
                "Back up favourites & settings",
                backupStatus,
                hint = "Saves favourites, watch progress, channel groups and settings to a file (not your login).",
            ) {
                scope.launch {
                    val text = viewModel.exportBackup() ?: return@launch
                    pendingBackup = text
                    val name = "AxiomTV-backup-${SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(Date())}.json"
                    try {
                        saveLauncher.launch(name)
                    } catch (ex: ActivityNotFoundException) {
                        // Some TV boxes have no file picker: save straight to Downloads instead
                        backupStatus = if (BackupFiles.saveToDownloads(context, name, text)) "Saved to Downloads/$name" else "Couldn't save"
                    }
                }
            }
        }
        item {
            SettingsRow("Restore from backup", null, hint = "Sign in first, then pick an AxiomTV backup file.") {
                try {
                    openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
                } catch (ex: ActivityNotFoundException) {
                    scope.launch {
                        val text = BackupFiles.latestFromDownloads(context)
                        backupStatus =
                            if (text == null) "No backup found in Downloads" else viewModel.restoreBackup(text) ?: "Restored"
                        toast(backupStatus ?: "")
                    }
                }
            }
        }

        item { SettingsHeader("Licence", Icons.Rounded.Info) }
        item {
            val info = licence.manager.info
            val state =
                when {
                    licence.manager.unlocked -> "Unlocked"
                    info.inTrial -> "Free trial, ${info.trialDaysLeft} day${if (info.trialDaysLeft == 1) "" else "s"} left"
                    else -> "Not unlocked yet"
                }
            SettingsRow(
                "Device code",
                info.code?.let { "$it · $state" } ?: "Not connected yet",
                hint =
                    if (licence.manager.unlocked) {
                        "This device is unlocked for life. Quote this code if you ever need help."
                    } else {
                        "Unlock this device at axiomtv.co.uk/link with this code. Already paid? Press OK to check again."
                    },
            ) {
                licence.refresh { result ->
                    toast(
                        when {
                            result.offline -> "Couldn't reach the licence server"
                            licence.manager.unlocked -> "This device is unlocked"
                            else -> "Not unlocked yet"
                        },
                    )
                }
            }
        }
        if (licence.manager.unlocked) {
            item {
                var showMove by remember { mutableStateOf(false) }
                SettingsRow("Move to another device", null, hint = "Get a code to unlock a new device. This device locks once the new one is unlocked.", modifier = Modifier.returnFocusWhenClosed(showMove)) { showMove = true }
                if (showMove) MoveCodeDialog(manager = licence.manager, onDismiss = { showMove = false })
            }
        }
        item {
            var showDiscord by remember { mutableStateOf(false) }
            SettingsRow("Link Discord", null, hint = "Get a code to type after /verify in the AxiomTV Discord, for your roles.", modifier = Modifier.returnFocusWhenClosed(showDiscord)) { showDiscord = true }
            if (showDiscord) DiscordLinkDialog(manager = licence.manager, onDismiss = { showDiscord = false })
        }
        item { SettingsRow("Preview unlock screen", null, hint = "See the payment screen locked devices get.") { licence.manager.previewing = true } }

        item { SettingsHeader("Account", Icons.Rounded.AccountCircle) }
        item { SettingsRow("Server", account.name) { } }
        item {
            val live by viewModel.providerAccount.collectAsState()
            val expiryMs = live?.expiryMs ?: account.expiry?.let { it * 1000 }
            val expiry = expiryMs?.let { dateFormat.format(Date(it)) } ?: "Unknown"
            val days = live?.daysLeft
            SettingsRow(
                "Provider account ends",
                expiry + (days?.let { " · " + if (it == 0) "today" else if (it == 1) "1 day left" else "$it days left" } ?: ""),
            ) { viewModel.checkProviderAccount(force = true) }
        }
        item {
            val live by viewModel.providerAccount.collectAsState()
            live?.maxConnections?.let { max ->
                SettingsRow("Screens allowed", "$max" + (live?.activeConnections?.let { " · $it in use" } ?: "")) { viewModel.checkProviderAccount(force = true) }
            }
        }
        item { SettingsRow("Sign out", null, hint = "You'll need your Xtream details to sign back in.") { viewModel.signOut() } }

        item { SettingsHeader("About", Icons.Rounded.Info) }
        item {
            // Hidden: hold OK here to copy the debug log (for troubleshooting)
            var aboutFocused by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier =
                    Modifier
                        .padding(start = 6.dp, top = 2.dp, bottom = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (aboutFocused) Color(0x1FFFFFFF) else Color.Transparent)
                        .onFocusChanged { aboutFocused = it.isFocused }
                        .combinedClickable(
                            onClick = {},
                            onLongClick = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(ClipData.newPlainText("AxiomTV log", AxiomLog.dump()))
                                toast("Debug log copied")
                            },
                        ).padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                AxiomWordmark(22.sp)
                Text("Version ${BuildConfig.VERSION_NAME}", color = AxiomColors.TextMuted, fontSize = 15.sp)
            }
        }
        item {
            SettingsRow("Check for updates", null) {
                viewModel.checkForUpdate(force = true) { found -> if (!found) toast("You're on the latest version") }
            }
        }
    }

    if (showSourceDialog) {
        GuideSourceDialog(
            currentUrl = account.epgUrl,
            onDismiss = { showSourceDialog = false },
            onSave = { url ->
                showSourceDialog = false
                viewModel.setGuideUrl(url)
            },
        )
    }
}

@Composable
private fun SettingsHeader(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(start = 14.dp, top = 20.dp, bottom = 4.dp),
    ) {
        icon?.let { androidx.compose.material3.Icon(it, contentDescription = null, tint = AxiomColors.Gold, modifier = Modifier.size(18.dp)) }
        Text(title.uppercase(), color = AxiomColors.Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SettingsRow(
    title: String,
    value: String?,
    hint: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier =
            modifier
                .widthIn(max = 900.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (focused) Color(0xFF23262C) else Color.Transparent)
                .rememberFocus("settings|$title")
                .onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = if (focused) AxiomColors.Gold else AxiomColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            hint?.let { Text(it, color = AxiomColors.TextMuted, fontSize = 12.sp, maxLines = 2) }
        }
        value?.let {
            Text(
                it,
                color = AxiomColors.TextMuted,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp).widthIn(max = 320.dp),
            )
        }
    }
}
