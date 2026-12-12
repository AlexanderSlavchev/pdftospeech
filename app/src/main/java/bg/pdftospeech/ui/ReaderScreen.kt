package bg.pdftospeech.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.LoadStage
import bg.pdftospeech.R
import bg.pdftospeech.ReaderController
import bg.pdftospeech.ReaderState
import bg.pdftospeech.text.Paragraph
import bg.pdftospeech.text.Paragraphs
import bg.pdftospeech.text.Sentence
import bg.pdftospeech.text.Stress
import bg.pdftospeech.tts.EngineStatus
import kotlinx.coroutines.delay
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(reader: ReaderController, state: ReaderState) {
    val engineStatus by reader.engineStatus.collectAsStateWithLifecycle()
    val selectedVoice by reader.voice.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }
    val hasText = state.sentences.isNotEmpty()
    var stressWord by remember { mutableStateOf<String?>(null) }
    if (menuOpen) VoiceSheet(reader, playing = state.playing, onDismiss = { menuOpen = false })
    stressWord?.let { StressDialog(reader, it, onDismiss = { stressWord = null }) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.book?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = reader::closeBook) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад към книгите")
                    }
                },
                actions = {
                    SleepTimerButton(reader)
                    TextSettingsButton(reader)
                    TextButton(onClick = { menuOpen = true }) { Text("Глас") }
                },
            )
        },
        bottomBar = { if (hasText) PlayerBar(reader, state, engineStatus) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> LoadingView(state)
                state.error != null && !hasText -> Message(state.error)
                state.noText -> Message(
                    "На страниците не беше открит текст. Ако са снимани, опитайте с по-ясни снимки: " +
                        "цялата страница, без сенки, на добра светлина."
                )
                else -> Column {
                    if (engineStatus == EngineStatus.NO_BULGARIAN_VOICE || engineStatus == EngineStatus.FAILED) {
                        VoiceMissingCard(engineStatus, systemVoice = selectedVoice.startsWith(ReaderController.SYSTEM))
                    }
                    state.error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                    }
                    BookText(reader, state, onWord = { stressWord = it })
                }
            }
        }
    }
}

/** The book as running text in paragraphs; the sentence being read is highlighted and a tap starts from there. */
@Composable
private fun BookText(reader: ReaderController, state: ReaderState, onWord: (String) -> Unit) {
    val fontSize by reader.fontSize.collectAsStateWithLifecycle()
    val paragraphs = remember(state.sentences) { Paragraphs.group(state.sentences) }
    val currentParagraph = Paragraphs.indexOf(paragraphs, state.current)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentParagraph)
    // Layouts of the paragraphs on screen, to find where inside a paragraph a sentence is.
    val layouts = remember(state.sentences, fontSize) { HashMap<Int, TextLayoutResult>() }
    val topMargin = with(LocalDensity.current) { 56.dp.toPx() }
    var firstRun by remember { mutableStateOf(true) }
    LaunchedEffect(state.current, state.playing, fontSize) {
        // While reading the text follows the voice. When paused it moves only if the place was changed to
        // somewhere off screen (with the slider or the page buttons), so a tap on a sentence does not jump.
        val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == currentParagraph }
        if (!state.playing && visible && !firstRun) return@LaunchedEffect
        if (!visible) listState.scrollToItem(currentParagraph)
        var layout = layouts[currentParagraph]
        var waited = 0
        while (layout == null && waited++ < 5) {
            withFrameNanos { }
            layout = layouts[currentParagraph]
        }
        val offset = paragraphs[currentParagraph].offsetOf(state.current)
        val top = layout?.let { it.getLineTop(it.getLineForOffset(offset.coerceIn(0, it.layoutInput.text.length))) } ?: 0f
        val scroll = (top - topMargin).toInt().coerceAtLeast(0)
        if (firstRun) listState.scrollToItem(currentParagraph, scroll) else listState.animateScrollToItem(currentParagraph, scroll)
        firstRun = false
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
        itemsIndexed(paragraphs) { index, paragraph ->
            ParagraphText(
                paragraph = paragraph,
                sentences = state.sentences,
                current = if (index == currentParagraph) state.current else -1,
                fontSize = fontSize,
                onLayout = { layouts[index] = it },
                onTap = reader::seekTo,
                onWord = onWord,
            )
        }
    }
}

@Composable
private fun ParagraphText(
    paragraph: Paragraph,
    sentences: List<Sentence>,
    current: Int,
    fontSize: Int,
    onLayout: (TextLayoutResult) -> Unit,
    onTap: (Int) -> Unit,
    onWord: (String) -> Unit,
) {
    val highlight = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    val text = remember(paragraph, current, highlight) {
        buildAnnotatedString {
            for (i in paragraph.first..paragraph.last) {
                if (i > paragraph.first) append(' ')
                if (i == current) withStyle(highlight) { append(sentences[i].text) } else append(sentences[i].text)
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val style = if (paragraph.heading) {
        TextStyle(fontSize = (fontSize * 1.2f).sp, lineHeight = (fontSize * 1.7f).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    } else {
        TextStyle(
            fontSize = fontSize.sp,
            lineHeight = (fontSize * 1.5f).sp,
            textIndent = if (paragraph.indent) TextIndent(firstLine = (fontSize * 1.4f).sp) else TextIndent.None,
        )
    }
    Text(
        text,
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = {
            layout = it
            onLayout(it)
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = if (paragraph.heading) 14.dp else 3.dp)
            .pointerInput(paragraph) {
                detectTapGestures(
                    onLongPress = { position ->
                        // A long press on a word opens the choice of its stress.
                        val all = layout?.layoutInput?.text?.text ?: return@detectTapGestures
                        val offset = layout?.getOffsetForPosition(position) ?: return@detectTapGestures
                        Stress.wordAt(all, offset)?.let { onWord(all.substring(it.first, it.last + 1)) }
                    },
                    onTap = { position ->
                        layout?.let { onTap(paragraph.sentenceAt(it.getOffsetForPosition(position))) }
                    },
                )
            },
    )
}

private val SLEEP_MINUTES = listOf(10, 15, 30, 45, 60)

@Composable
private fun SleepTimerButton(reader: ReaderController) {
    val sleepAt by reader.sleepAt.collectAsStateWithLifecycle()
    val minutesLeft by produceState(0, sleepAt) {
        while (true) {
            val at = sleepAt
            value = if (at == null) 0 else ((at - SystemClock.elapsedRealtime() + 59_999) / 60_000).toInt().coerceAtLeast(1)
            if (at == null) break
            delay(10_000)
        }
    }
    var open by remember { mutableStateOf(false) }
    Box {
        if (sleepAt != null && minutesLeft > 0) {
            TextButton(
                onClick = { open = true },
                modifier = Modifier.semantics { contentDescription = "Таймер за заспиване: остават $minutesLeft минути" },
            ) {
                Icon(painterResource(R.drawable.ic_sleep), contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" $minutesLeft мин")
            }
        } else {
            IconButton(onClick = { open = true }) {
                Icon(painterResource(R.drawable.ic_sleep), contentDescription = "Таймер за заспиване")
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "Спри четенето след",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            SLEEP_MINUTES.forEach { minutes ->
                DropdownMenuItem(
                    text = { Text("$minutes минути") },
                    onClick = {
                        open = false
                        reader.setSleepTimer(minutes)
                    },
                )
            }
            if (sleepAt != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("Изключи таймера") },
                    onClick = {
                        open = false
                        reader.setSleepTimer(null)
                    },
                )
            }
        }
    }
}

private val THEMES = listOf("system" to "Като на телефона", "light" to "Светла", "dark" to "Тъмна", "sepia" to "Сепия")

/** Text size and colours of the page. */
@Composable
private fun TextSettingsButton(reader: ReaderController) {
    val fontSize by reader.fontSize.collectAsStateWithLifecycle()
    val theme by reader.theme.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "Размер на текста и тема" },
        ) { Text("Аа") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Текст", modifier = Modifier.padding(end = 12.dp))
                OutlinedButton(
                    onClick = { reader.setFontSize(fontSize - 2) },
                    enabled = fontSize > ReaderController.MIN_FONT,
                    modifier = Modifier.semantics { contentDescription = "По-дребен текст" },
                ) { Text("А−", fontSize = 13.sp) }
                Text("$fontSize", modifier = Modifier.padding(horizontal = 12.dp))
                OutlinedButton(
                    onClick = { reader.setFontSize(fontSize + 2) },
                    enabled = fontSize < ReaderController.MAX_FONT,
                    modifier = Modifier.semantics { contentDescription = "По-едър текст" },
                ) { Text("А+", fontSize = 18.sp) }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
            THEMES.forEach { (id, label) ->
                DropdownMenuItem(
                    text = { Text(if (id == theme) "✓ $label" else label) },
                    onClick = { reader.setTheme(id) },
                )
            }
        }
    }
}

@Composable
private fun PlayerBar(reader: ReaderController, state: ReaderState, engineStatus: EngineStatus) {
    val rate by reader.rate.collectAsStateWithLifecycle()
    val last = state.sentences.size - 1
    // Non-null while the position slider is being dragged.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val shown = (dragged?.toInt() ?: state.current).coerceIn(0, maxOf(0, last))
    val progress = if (last > 0) shown.toFloat() / last else 0f
    val page = state.sentences.getOrNull(shown)?.page ?: 1
    val pages = state.sentences.lastOrNull()?.page ?: 1
    var pageDialog by remember { mutableStateOf(false) }
    val askForNotifications = rememberNotificationRequest()
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding()) {
            Slider(
                value = shown.toFloat(),
                onValueChange = { dragged = it },
                onValueChangeFinished = {
                    dragged?.let { reader.seekTo(it.toInt()) }
                    dragged = null
                },
                valueRange = 0f..maxOf(1, last).toFloat(),
                enabled = last > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .semantics { contentDescription = "Място в книгата" },
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { pageDialog = true },
                    modifier = Modifier.semantics { contentDescription = "Страница $page от $pages. Натиснете, за да отидете на друга" },
                ) {
                    Text(
                        if (engineStatus == EngineStatus.INITIALIZING) "Гласът се зарежда…" else "Стр. $page от $pages · ${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                SpeedButton(
                    rate = rate,
                    onPick = {
                        reader.setRate(it)
                        reader.restartCurrentIfPlaying()
                    },
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { reader.stepPage(-1) }, enabled = state.current > 0) {
                    DoubleArrow(forward = false, description = "Предишна страница")
                }
                IconButton(onClick = { reader.step(-1) }, enabled = state.current > 0) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Предишно изречение", modifier = Modifier.size(32.dp))
                }
                FilledIconButton(
                    onClick = {
                        if (!state.playing) askForNotifications()
                        reader.togglePlay()
                    },
                    enabled = engineStatus == EngineStatus.READY,
                    modifier = Modifier.size(60.dp),
                ) {
                    when {
                        state.playing && state.buffering -> CircularProgressIndicator(
                            color = LocalContentColor.current,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(28.dp).semantics { contentDescription = "Гласът се подготвя. Натиснете за пауза" },
                        )
                        state.playing -> PauseIcon("Пауза")
                        else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Слушай", modifier = Modifier.size(34.dp))
                    }
                }
                IconButton(onClick = { reader.step(1) }, enabled = state.current < last) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Следващо изречение", modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = { reader.stepPage(1) }, enabled = page < pages) {
                    DoubleArrow(forward = true, description = "Следваща страница")
                }
            }
        }
    }
    if (pageDialog) {
        GoToPageDialog(page, pages, onDismiss = { pageDialog = false }) {
            pageDialog = false
            reader.seekToPage(it)
        }
    }
}

@Composable
private fun DoubleArrow(forward: Boolean, description: String) {
    val icon = if (forward) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.AutoMirrored.Filled.KeyboardArrowLeft
    Box(Modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(30.dp).offset(x = (-5).dp))
        Icon(icon, contentDescription = null, modifier = Modifier.size(30.dp).offset(x = 5.dp))
    }
}

@Composable
private fun GoToPageDialog(page: Int, pages: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var input by remember { mutableStateOf("") }
    val target = input.toIntOrNull()?.takeIf { it in 1..pages }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Отиди на страница") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { new -> input = new.filter { it.isDigit() }.take(5) },
                label = { Text("От 1 до $pages (сега сте на $page)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                keyboardActions = KeyboardActions(onDone = { target?.let(onGo) }),
            )
        },
        confirmButton = { TextButton(onClick = { target?.let(onGo) }, enabled = target != null) { Text("Отиди") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}

private val SPEEDS = listOf(0.8f, 1f, 1.25f, 1.5f, 2f)

/** 1.0 → "1×", 1.25 → "1.25×". */
private fun speedLabel(rate: Float): String =
    String.format(Locale.ROOT, "%.2f", rate).trimEnd('0').trimEnd('.') + "×"

@Composable
private fun SpeedButton(rate: Float, onPick: (Float) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "Скорост на четене: ${speedLabel(rate)}" },
        ) { Text(speedLabel(rate), style = MaterialTheme.typography.titleMedium) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SPEEDS.forEach { speed ->
                DropdownMenuItem(
                    text = { Text(if (speed == rate) "✓ ${speedLabel(speed)}" else speedLabel(speed)) },
                    onClick = {
                        open = false
                        onPick(speed)
                    },
                )
            }
        }
    }
}

/**
 * Asks once for permission to show notifications (Android 13+), which carry the pause / next buttons
 * while the screen is off. Reading works without it.
 */
@Composable
private fun rememberNotificationRequest(): () -> Unit {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        if (Build.VERSION.SDK_INT >= 33 && !asked &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            asked = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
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
        // The phone must not fall asleep in the middle of a long recognition.
        val view = LocalView.current
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        if (state.loadTotal > 0) {
            LinearProgressIndicator(progress = { state.loadPage.toFloat() / state.loadTotal }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            when (state.loadStage) {
                LoadStage.RECOGNIZING -> {
                    Text("Разпознаване на текста: ${state.loadPage} от ${state.loadTotal} страници", textAlign = TextAlign.Center)
                    state.loadMinutesLeft?.let {
                        Text(
                            if (it <= 1) "Остава около минута" else "Остават около $it минути",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Text(
                        "Страниците са снимки, затова текстът се разпознава – това става веднъж за книга. " +
                            "Дръжте приложението отворено; ако го затворите, после продължава оттам, докъдето е стигнало.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                }
                LoadStage.IMPORTING -> Text("Подготвяне на снимките: ${state.loadPage} от ${state.loadTotal}")
                else -> Text("Извличане на текста: страница ${state.loadPage} от ${state.loadTotal}")
            }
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
