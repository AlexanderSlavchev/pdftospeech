package bg.pdftospeech.ui

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ReaderState
import bg.pdftospeech.ReaderViewModel
import bg.pdftospeech.tts.EngineStatus
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(viewModel: ReaderViewModel, state: ReaderState) {
    val engineStatus by viewModel.engineStatus.collectAsStateWithLifecycle()
    val voices by viewModel.voices.collectAsStateWithLifecycle()
    val selectedVoice by viewModel.voice.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }
    val hasText = state.sentences.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.book?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = viewModel::closeBook) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад към книгите")
                    }
                },
                actions = {
                    TextButton(onClick = { menuOpen = true }) { Text("Глас") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        voices.forEach { voice ->
                            DropdownMenuItem(
                                text = { Text(if (voice.id == selectedVoice) "✓ ${voice.label}" else voice.label) },
                                onClick = {
                                    menuOpen = false
                                    viewModel.setVoice(voice.id)
                                },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = { if (hasText) PlayerBar(viewModel, state, engineStatus) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> LoadingView(state)
                state.error != null && !hasText -> Message(state.error)
                state.noText -> Message(
                    "В този PDF няма текст — страниците са сканирани изображения. " +
                        "Разпознаването на текст от снимки още не се поддържа."
                )
                else -> Column {
                    if (engineStatus == EngineStatus.NO_BULGARIAN_VOICE || engineStatus == EngineStatus.FAILED) {
                        VoiceMissingCard(engineStatus, systemVoice = selectedVoice.startsWith(ReaderViewModel.SYSTEM))
                    }
                    state.error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                    }
                    SentenceList(viewModel, state)
                }
            }
        }
    }
}

@Composable
private fun SentenceList(viewModel: ReaderViewModel, state: ReaderState) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, state.current - 1))
    LaunchedEffect(state.current, state.playing) {
        if (state.playing) listState.animateScrollToItem(maxOf(0, state.current - 1))
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        itemsIndexed(state.sentences) { index, sentence ->
            val isCurrent = index == state.current
            Text(
                sentence.text,
                fontSize = 18.sp,
                lineHeight = 27.sp,
                color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                    .clickable { viewModel.seekTo(index) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun PlayerBar(viewModel: ReaderViewModel, state: ReaderState, engineStatus: EngineStatus) {
    val rate by viewModel.rate.collectAsStateWithLifecycle()
    val last = state.sentences.size - 1
    val progress = if (last > 0) state.current.toFloat() / last else 0f
    val page = state.sentences.getOrNull(state.current)?.page ?: 1
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (engineStatus == EngineStatus.INITIALIZING) "Гласът се зарежда…" else "Страница $page",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { viewModel.step(-1) }, enabled = state.current > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Предишно изречение", modifier = Modifier.size(32.dp))
                }
                Spacer(Modifier.width(16.dp))
                FilledIconButton(
                    onClick = viewModel::togglePlay,
                    enabled = engineStatus == EngineStatus.READY,
                    modifier = Modifier.size(60.dp),
                ) {
                    if (state.playing) {
                        PauseIcon("Пауза")
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Слушай", modifier = Modifier.size(34.dp))
                    }
                }
                Spacer(Modifier.width(16.dp))
                IconButton(onClick = { viewModel.step(1) }, enabled = state.current < last) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Следващо изречение", modifier = Modifier.size(32.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Скорост", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = rate,
                    onValueChange = { viewModel.setRate((it * 20).toInt() / 20f) },
                    onValueChangeFinished = viewModel::restartCurrentIfPlaying,
                    valueRange = 0.5f..2.5f,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                Text(String.format(Locale.ROOT, "%.2f×", rate), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PauseIcon(description: String) {
    val color = LocalContentColor.current
    Row(
        Modifier.semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(2) {
            Box(Modifier.size(width = 6.dp, height = 22.dp).background(color, RoundedCornerShape(1.dp)))
        }
    }
}

@Composable
private fun LoadingView(state: ReaderState) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.loadTotal > 0) {
            LinearProgressIndicator(progress = { state.loadPage.toFloat() / state.loadTotal }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Text("Извличане на текста: страница ${state.loadPage} от ${state.loadTotal}")
        } else {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text("Отваряне на книгата…")
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun VoiceMissingCard(status: EngineStatus, systemVoice: Boolean) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            if (!systemVoice) {
                Text("Този глас не можа да се зареди на телефона. Изберете друг от „Глас“ горе вдясно.")
                return@Column
            }
            Text(
                if (status == EngineStatus.NO_BULGARIAN_VOICE) {
                    "На телефона няма инсталиран български системен глас. Изтеглете го от настройките за синтез на реч " +
                        "или изберете друг от „Глас“ горе вдясно."
                } else {
                    "Системният синтез на реч не можа да се стартира. Изберете друг глас от „Глас“ горе вдясно."
                }
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.launch(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }) {
                    Text("Изтегли глас")
                }
                OutlinedButton(onClick = { context.launch(Intent("com.android.settings.TTS_SETTINGS")) }) {
                    Text("Настройки")
                }
            }
        }
    }
}

private fun Context.launch(intent: Intent) {
    try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        // No activity handles this intent on the device; the card text still tells the user what to do.
    }
}
