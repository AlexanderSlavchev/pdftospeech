package bg.pdftospeech.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ExportState
import bg.pdftospeech.ReaderController
import bg.pdftospeech.ReaderState
import bg.pdftospeech.text.Chapters
import bg.pdftospeech.text.Search
import bg.pdftospeech.text.Timing
import bg.pdftospeech.tts.EngineStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Ways around the book: its chapters, the reader's bookmarks, and search for a word. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NavigatorSheet(reader: ReaderController, state: ReaderState, onDismiss: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    fun go(index: Int) {
        reader.seekTo(index)
        onDismiss()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxHeight(0.9f)) {
            TabRow(selectedTabIndex = tab) {
                listOf("Съдържание", "Отметки", "Търсене").forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title, maxLines = 1) })
                }
            }
            when (tab) {
                0 -> ChapterList(state, ::go)
                1 -> BookmarkList(reader, state, ::go)
                else -> SearchList(state, ::go)
            }
        }
    }
}

@Composable
private fun ChapterList(state: ReaderState, onGo: (Int) -> Unit) {
    val current = Chapters.indexAt(state.chapters, state.current)
    if (state.chapters.isEmpty()) {
        Hint("В тази книга не бяха открити заглавия на глави. Можете да се придвижвате по страници или с търсене.")
        return
    }
    LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, current - 2))) {
        itemsIndexed(state.chapters) { index, chapter ->
            Row(
                Modifier.fillMaxWidth().clickable { onGo(chapter.start) }.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    chapter.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (index == current) FontWeight.Bold else FontWeight.Normal,
                    color = if (index == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "стр. ${state.sentences[chapter.start].page}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun BookmarkList(reader: ReaderController, state: ReaderState, onGo: (Int) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    if (adding) BookmarkDialog(reader, state, onDismiss = { adding = false })
    Column {
        FilledTonalButton(onClick = { adding = true }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("Отметка на мястото, до което съм")
        }
        if (state.bookmarks.isEmpty()) {
            Hint("Още няма отметки. С отметка се връщате бързо на любимо място или на важен пасаж; към нея може да добавите и бележка.")
        }
        LazyColumn {
            items(state.bookmarks) { mark ->
                Row(
                    Modifier.fillMaxWidth().clickable { onGo(mark.index) }.padding(start = 20.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        if (mark.note.isNotEmpty()) Text(mark.note, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(mark.text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "стр. ${state.sentences.getOrNull(mark.index)?.page ?: 1}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { reader.removeBookmark(mark) }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Махни отметката")
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** Adds a bookmark at the sentence being read, with an optional note. */
@Composable
fun BookmarkDialog(reader: ReaderController, state: ReaderState, onDismiss: () -> Unit) {
    val existing = state.bookmarks.firstOrNull { it.index == state.current }
    var note by remember { mutableStateOf(existing?.note.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Нова отметка" else "Отметка") },
        text = {
            Column {
                Text(
                    state.sentences.getOrNull(state.current)?.text.orEmpty(),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(200) },
                    label = { Text("Бележка (не е задължителна)") },
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                reader.addBookmark(note)
                onDismiss()
            }) { Text("Запази") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}

@Composable
private fun SearchList(state: ReaderState, onGo: (Int) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val found by produceState<List<Int>?>(null, query, state.sentences) {
        value = null
        delay(300) // wait until the typing stops
        value = withContext(Dispatchers.Default) { Search.find(state.sentences, query, SEARCH_LIMIT) }
    }
    val strong = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    Column {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(60) },
            label = { Text("Дума или израз") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        )
        val results = found
        when {
            query.trim().length < 2 -> Hint("Напишете поне две букви. Търси се в целия текст на книгата, без значение дали буквите са главни или малки.")
            results == null -> Hint("Търсене…")
            results.isEmpty() -> Hint("Няма намерени места с „${query.trim()}“.")
            else -> {
                Text(
                    if (results.size >= SEARCH_LIMIT) "Показани са първите $SEARCH_LIMIT места" else "Намерени места: ${results.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                LazyColumn {
                    items(results) { index ->
                        val sentence = state.sentences[index]
                        val at = sentence.text.indexOf(query.trim(), ignoreCase = true).coerceAtLeast(0)
                        val from = maxOf(0, at - 40)
                        val shown = buildAnnotatedString {
                            if (from > 0) append("…")
                            append(sentence.text.substring(from, at))
                            val end = minOf(sentence.text.length, at + query.trim().length)
                            withStyle(strong) { append(sentence.text.substring(at, end)) }
                            append(sentence.text.substring(end))
                        }
                        Column(Modifier.fillMaxWidth().clickable { onGo(index) }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                            Text(shown, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text("стр. ${sentence.page}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

private const val SEARCH_LIMIT = 200

@Composable
private fun Hint(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(28.dp),
    )
}

private val SLEEP_MINUTES = listOf(10, 15, 30, 45, 60)

/** Minutes until the sleep timer stops reading; 0 when it is off. */
@Composable
fun sleepMinutesLeft(reader: ReaderController): Int {
    val sleepAt by reader.sleepAt.collectAsStateWithLifecycle()
    val minutes by produceState(0, sleepAt) {
        while (true) {
            val at = sleepAt
            value = if (at == null) 0 else ((at - SystemClock.elapsedRealtime() + 59_999) / 60_000).toInt().coerceAtLeast(1)
            if (at == null) break
            delay(10_000)
        }
    }
    return if (sleepAt == null) 0 else minutes
}

@Composable
fun SleepDialog(reader: ReaderController, hasChapters: Boolean, onDismiss: () -> Unit) {
    val sleepAt by reader.sleepAt.collectAsStateWithLifecycle()
    val atChapterEnd by reader.sleepAtChapterEnd.collectAsStateWithLifecycle()
    @Composable
    fun option(label: String, onClick: () -> Unit) {
        Text(
            label,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    onClick()
                    onDismiss()
                }
                .padding(vertical = 12.dp),
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Спри четенето") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SLEEP_MINUTES.forEach { minutes -> option("след $minutes минути") { reader.setSleepTimer(minutes) } }
                if (hasChapters) option(if (atChapterEnd) "✓ в края на главата" else "в края на главата") { reader.sleepAtChapterEnd() }
                if (sleepAt != null || atChapterEnd) {
                    HorizontalDivider()
                    option("Изключи таймера") { reader.setSleepTimer(null) }
                }
                Text(
                    "Когато времето изтича, гласът затихва постепенно.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Затвори") } },
    )
}

/** Asks where to save the chapter as sound, then shows how the recording goes. */
@Composable
fun ExportDialogs(reader: ReaderController, state: ReaderState, asking: Boolean, onAsked: () -> Unit) {
    val export by reader.export.collectAsStateWithLifecycle()
    val rate by reader.rate.collectAsStateWithLifecycle()
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mp4")) { uri ->
        if (uri != null) reader.exportAudio(uri)
    }
    if (asking) {
        val range = reader.exportRange()
        val title = reader.exportTitle()
        val minutes = range?.let { (Timing.duration(state.sentences, it.first, it.last + 1, minOf(rate, 1.2f)) / 60f).toInt() + 1 } ?: 0
        val whole = state.chapters.isEmpty()
        AlertDialog(
            onDismissRequest = onAsked,
            title = { Text(if (whole) "Запис на книгата като звук" else "Запис на главата като звук") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when {
                        !reader.usesNeuralVoice -> Text("Записът става с гласовете „Глас БГ“. Изберете един от тях в настройките и опитайте пак.")
                        state.recognizing -> Text("Текстът на книгата още се разпознава. Опитайте, когато разпознаването приключи.")
                        else -> {
                            Text("„$title“", fontWeight = FontWeight.Bold)
                            Text(
                                "Около $minutes ${if (minutes == 1) "минута" else "минути"} звук с избрания глас и начин на четене. " +
                                    "Получава се файл M4A, който се слуша на всеки телефон, компютър и в колата.",
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Text(
                                "Записът отнема време – на повечето телефони от една пета до половината от дължината на звука. " +
                                    "Може да заключите екрана; докато трае, четенето на глас е спряно." +
                                    if (whole) " В книгата не са открити глави, затова се записва цялата." else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (reader.usesNeuralVoice && !state.recognizing && range != null) {
                    TextButton(onClick = {
                        onAsked()
                        saver.launch(title.filter { it.isLetterOrDigit() || it in " -_" }.trim().take(50).ifEmpty { "Глава" } + ".m4a")
                    }) { Text("Избери къде") }
                }
            },
            dismissButton = { TextButton(onClick = onAsked) { Text("Отказ") } },
        )
    }
    export?.let { ExportProgress(it, onClose = reader::cancelExport) }
}

@Composable
private fun ExportProgress(export: ExportState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (export.finished) "Записът е готов" else if (export.error != null) "Записът не успя" else "Записва се…") },
        text = {
            Column {
                Text("„${export.title}“")
                when {
                    export.error != null -> Text(export.error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                    export.finished -> Text(
                        "Около ${export.minutes} ${if (export.minutes == 1) "минута" else "минути"} звук. Файлът е там, където избрахте.",
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    else -> {
                        LinearProgressIndicator(
                            progress = { if (export.total > 0) export.done.toFloat() / export.total else 0f },
                            modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp),
                        )
                        Text("${export.done} от ${export.total} изречения", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(if (export.finished || export.error != null) "Добре" else "Спри записа") }
        },
    )
}

/** "Just listening": the cover, the title and a few large buttons, for the car, the kitchen or a walk. */
@Composable
fun ListeningScreen(
    reader: ReaderController,
    state: ReaderState,
    engineStatus: EngineStatus,
    onSleep: () -> Unit,
    onPlay: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val book = state.book ?: return
    val rate by reader.rate.collectAsStateWithLifecycle()
    val minutesLeft = sleepMinutesLeft(reader)
    val atChapterEnd by reader.sleepAtChapterEnd.collectAsStateWithLifecycle()
    val chapterIndex = Chapters.indexAt(state.chapters, state.current)
    val last = state.sentences.size - 1
    var dragged by remember { mutableStateOf<Float?>(null) }
    val shown = (dragged?.toInt() ?: state.current).coerceIn(0, maxOf(0, last))
    val page = state.sentences.getOrNull(shown)?.page ?: 1
    val pages = state.sentences.lastOrNull()?.page ?: 1

    @Composable
    fun info() {
        Text(book.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Text(
            state.chapters.getOrNull(chapterIndex)?.title ?: "Страница $page от $pages",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
    }

    @Composable
    fun controls() {
        Slider(
            value = shown.toFloat(),
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                dragged?.let { reader.seekTo(it.toInt()) }
                dragged = null
            },
            valueRange = 0f..maxOf(1, last).toFloat(),
            enabled = last > 0,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Място в книгата" },
        )
        Text(
            "Стр. $page от $pages" + if (state.chapters.isNotEmpty() && chapterIndex >= 0) " · глава ${chapterIndex + 1} от ${state.chapters.size}" else "",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = { reader.skipSeconds(-30) },
                modifier = Modifier.height(72.dp).semantics { contentDescription = "30 секунди назад" },
            ) { Text("−30 с", style = MaterialTheme.typography.titleLarge) }
            FilledIconButton(onClick = onPlay, enabled = engineStatus == EngineStatus.READY, modifier = Modifier.size(104.dp)) {
                when {
                    state.playing && state.buffering -> CircularProgressIndicator(
                        color = LocalContentColor.current,
                        modifier = Modifier.size(44.dp).semantics { contentDescription = "Гласът се подготвя. Натиснете за пауза" },
                    )
                    state.playing -> PauseIcon("Пауза", scale = 2f)
                    else -> Icon(Icons.Filled.PlayArrow, contentDescription = "Слушай", modifier = Modifier.size(64.dp))
                }
            }
            FilledTonalButton(
                onClick = { reader.skipSeconds(30) },
                modifier = Modifier.height(72.dp).semantics { contentDescription = "30 секунди напред" },
            ) { Text("+30 с", style = MaterialTheme.typography.titleLarge) }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.chapters.isNotEmpty()) {
                OutlinedButton(onClick = { reader.stepChapter(-1) }, modifier = Modifier.semantics { contentDescription = "Предишна глава" }) { Text("‹ глава") }
            }
            SpeedButton(
                rate = rate,
                onPick = {
                    reader.setRate(it)
                    reader.restartCurrentIfPlaying()
                },
            )
            TextButton(onClick = onSleep) {
                Text(
                    when {
                        minutesLeft > 0 -> "Сън: $minutesLeft мин"
                        atChapterEnd -> "Сън: края на главата"
                        else -> "Таймер за сън"
                    }
                )
            }
            if (state.chapters.isNotEmpty()) {
                OutlinedButton(onClick = { reader.stepChapter(1) }, modifier = Modifier.semantics { contentDescription = "Следваща глава" }) { Text("глава ›") }
            }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth > maxHeight
            Row(Modifier.align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Към текста") }
                Text("Към текста", modifier = Modifier.clickable(onClick = onClose), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (wide) {
                Row(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 48.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(reader, book, Modifier.fillMaxHeight(0.85f).aspectRatio(0.7f))
                    Column(
                        Modifier.weight(1f).padding(start = 28.dp).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        info()
                        Spacer(Modifier.height(12.dp))
                        controls()
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 56.dp, bottom = 16.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Cover(reader, book, Modifier.widthIn(max = 260.dp).fillMaxWidth(0.6f).aspectRatio(0.7f))
                    Spacer(Modifier.height(20.dp))
                    Box(Modifier.widthIn(max = 560.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            info()
                            Spacer(Modifier.height(20.dp))
                            controls()
                        }
                    }
                }
            }
        }
    }
}
