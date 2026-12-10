package com.axiomtv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.axiomtv.data.ChannelEntity
import com.axiomtv.data.MovieEntity
import com.axiomtv.data.SeriesEntity
import com.axiomtv.library.LibraryViewModel
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.Mic

/** One search box across channels, films and series, with voice search. */
@Composable
fun SearchScreen(
    library: LibraryViewModel,
    onPlayChannel: (ChannelEntity) -> Unit,
    onOpenMovie: (MovieEntity) -> Unit,
    onOpenSeries: (SeriesEntity) -> Unit,
) {
    val query by library.searchQuery.collectAsState()
    val results by library.searchResults.collectAsState()
    val focus = remember { FocusRequester() }
    val memory = LocalFocusMemory.current
    // First visit: straight into the search box. Coming back from a film or series: back on the result you picked
    // (not the search box, which would pop the keyboard up again)
    LaunchedEffect(Unit) { if (memory?.key == null || query.isBlank()) runCatching { focus.requestFocus() } }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // Search pressed on the on-screen keyboard: close it and go down to the results
    fun showResults() {
        keyboard?.hide()
        scope.launch {
            kotlinx.coroutines.delay(150)
            if (!focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)) focusManager.clearFocus()
        }
    }

    // Voice search: the device's own "speak now" screen (Google on Android TV / phones)
    val voice =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val spoken =
                result.data
                    ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                library.searchQuery.value = spoken
                showResults()
            }
        }

    fun startVoice() {
        val intent =
            android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Say a channel, film or series")
        try {
            voice.launch(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            android.widget.Toast
                .makeText(context, "Voice search isn't available on this device", android.widget.Toast.LENGTH_SHORT)
                .show()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 24.dp, bottom = 40.dp),
    ) {
        item(key = "box") {
            Column(modifier = Modifier.padding(horizontal = 40.dp)) {
                Text("Search", color = AxiomColors.Text, fontSize = 32.sp, fontWeight = FontWeight.ExtraBold)
                androidx.compose.foundation.layout.Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { library.searchQuery.value = it },
                    placeholder = { Text("Channels, films and series") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { showResults() }, onDone = { showResults() }),
                    colors =
                        OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AxiomColors.Gold,
                            cursorColor = AxiomColors.Gold,
                            unfocusedBorderColor = AxiomColors.PanelHigh,
                        ),
                    modifier =
                        Modifier
                            .widthIn(max = 640.dp)
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .focusRequester(focus),
                )
                AxiomPillButton("Voice", onClick = { startVoice() }, icon = androidx.compose.material.icons.Icons.Rounded.Mic)
                }
            }
        }

        if (results.query.isNotEmpty() && results.isEmpty) {
            item(key = "none") {
                Box(modifier = Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.CenterStart) {
                    Text("Nothing found for \"${results.query}\"", color = AxiomColors.TextMuted, fontSize = 16.sp)
                }
            }
        }

        if (results.channels.isNotEmpty()) {
            item(key = "channels") {
                HomeRow("Channels") {
                    items(results.channels, key = { it.streamId }) { channel ->
                        ChannelTile(channel) { onPlayChannel(channel) }
                    }
                }
            }
        }
        if (results.movies.isNotEmpty()) {
            item(key = "movies") {
                HomeRow("Films") {
                    items(results.movies, key = { it.streamId }) { movie ->
                        PosterTile(title = movie.name, subtitle = movie.year?.toString(), image = movie.poster, badge = movie.quality) {
                            onOpenMovie(movie)
                        }
                    }
                }
            }
        }
        if (results.series.isNotEmpty()) {
            item(key = "series") {
                HomeRow("Series") {
                    items(results.series, key = { it.seriesId }) { series ->
                        PosterTile(title = series.name, subtitle = series.year?.toString(), image = series.poster) {
                            onOpenSeries(series)
                        }
                    }
                }
            }
        }
    }
}
