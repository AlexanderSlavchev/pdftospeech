package bg.pdftospeech.ui

import android.app.Activity
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import java.io.File
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ReaderController
import bg.pdftospeech.data.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(reader: ReaderController) {
    val books by reader.books.collectAsStateWithLifecycle()
    var toRemove by remember { mutableStateOf<Book?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) reader.openBook(uri)
    }
    var addMenu by remember { mutableStateOf(false) }
    // Pictures of pages that were just taken or chosen, waiting for a title.
    var pictures by remember { mutableStateOf<List<Uri>?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Address of the photographed book that the next pictures are for; null when they start a new book.
    var appendTo by rememberSaveable { mutableStateOf<String?>(null) }
    var appendMenu by remember { mutableStateOf<Book?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var toRename by remember { mutableStateOf<Book?>(null) }
    var pagesOf by remember { mutableStateOf<Book?>(null) }
    if (settingsOpen) SettingsSheet(reader, playing = false, onDismiss = { settingsOpen = false })
    toRename?.let { RenameDialog(it, onDismiss = { toRename = null }) { title -> reader.renameBook(it, title) } }
    pagesOf?.let { PagesEditor(reader, it, onClose = { pagesOf = null }) }
    fun received(uris: List<Uri>) {
        val target = books.firstOrNull { it.uri == appendTo }
        appendTo = null
        if (target != null) reader.appendScans(target, uris) else pictures = uris
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(200)) { uris ->
        if (uris.isNotEmpty()) received(uris)
    }
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val pages = GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pages?.map { it.imageUri }
        if (result.resultCode == Activity.RESULT_OK && !pages.isNullOrEmpty()) received(pages)
    }
    val context = LocalContext.current
    fun scanPages() {
        val activity = context.findActivity()
        if (activity == null) {
            notice = SCANNER_MISSING
            return
        }
        val options = GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setGalleryImportAllowed(true)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender ->
                try {
                    scanner.launch(IntentSenderRequest.Builder(sender).build())
                } catch (e: Exception) {
                    notice = SCANNER_MISSING
                }
            }
            .addOnFailureListener { notice = SCANNER_MISSING }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Моите книги") },
                actions = {
                    IconButton(onClick = { settingsOpen = true }) { Icon(Icons.Filled.Settings, contentDescription = "Настройки") }
                },
            )
        },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(
                    onClick = { addMenu = true },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Добави книга") },
                )
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Отвори файл (PDF, EPUB, FB2, DOCX, TXT)") },
                        onClick = {
                            addMenu = false
                            picker.launch(ReaderController.BOOK_TYPES)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Снимай страници с камерата") },
                        onClick = {
                            addMenu = false
                            appendTo = null
                            scanPages()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Избери снимки от галерията") },
                        onClick = {
                            addMenu = false
                            appendTo = null
                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                }
            }
        },
    ) { padding ->
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Още няма книги.\nНатиснете „Добави книга“, за да отворите файл (PDF, EPUB, FB2, DOCX, TXT) или да снимате страници от хартиена книга.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            // One column on a phone held upright, two or more on a tablet or with the phone on its side.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 340.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
                // The book that was read last, ready to go on with one press.
                item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                    val book = books.first()
                    Box(contentAlignment = Alignment.TopStart) {
                        ContinueCard(
                            reader, book,
                            onContinue = { reader.openBook(book.uri.toUri(), autoPlay = true) },
                            onOpen = { reader.openBook(book.uri.toUri()) },
                            menu = { BookMenu(reader, book, onRename = { toRename = book }, onAddPages = { appendMenu = book }, onPages = { pagesOf = book }, onRemove = { toRemove = book }) },
                        )
                    }
                }
                if (books.size > 1) {
                    item(key = "others", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "Други книги",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                        )
                    }
                }
                items(books.drop(1), key = { it.uri }) { book ->
                    Column {
                        BookRow(
                            reader, book,
                            onOpen = { reader.openBook(book.uri.toUri()) },
                            menu = { BookMenu(reader, book, onRename = { toRename = book }, onAddPages = { appendMenu = book }, onPages = { pagesOf = book }, onRemove = { toRemove = book }) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
        pictures?.let { chosen ->
            ScanTitleDialog(
                count = chosen.size,
                onDismiss = { pictures = null },
                onCreate = { title ->
                    pictures = null
                    reader.importScans(chosen, title)
                },
            )
        }
        appendMenu?.let { book ->
            AlertDialog(
                onDismissRequest = { appendMenu = null },
                title = { Text("Още страници към „${book.title}“") },
                text = {
                    Column {
                        Text("Новите страници се добавят след последната. Разпознава се само техният текст, а мястото, до което сте стигнали, се запазва.")
                        TextButton(onClick = {
                            appendMenu = null
                            appendTo = book.uri
                            scanPages()
                        }) { Text("Снимай с камерата") }
                        TextButton(onClick = {
                            appendMenu = null
                            appendTo = book.uri
                            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Text("Избери от галерията") }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { appendMenu = null }) { Text("Отказ") } },
            )
        }
        notice?.let { message ->
            AlertDialog(
                onDismissRequest = { notice = null },
                text = { Text(message) },
                confirmButton = { TextButton(onClick = { notice = null }) { Text("Добре") } },
            )
        }
        toRemove?.let { book ->
            AlertDialog(
                onDismissRequest = { toRemove = null },
                title = { Text("Премахване от списъка") },
                text = {
                    Text(
                        "„${book.title}“ ще изчезне от списъка заедно с мястото, до което сте стигнали, и отметките. " +
                            if (reader.isScan(book)) "Снимките на страниците ѝ, пазени в приложението, се изтриват." else "Самият файл остава на телефона."
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        reader.removeBook(book)
                        toRemove = null
                    }) { Text("Премахни") }
                },
                dismissButton = { TextButton(onClick = { toRemove = null }) { Text("Отказ") } },
            )
        }
    }
}

private const val SCANNER_MISSING =
    "Скенерът за страници (част от услугите на Google Play) не е наличен на този телефон. " +
        "Снимайте страниците с камерата на телефона и после ги изберете от галерията."

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

@Composable
private fun ScanTitleDialog(count: Int, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    val suggestion = remember { "Снимани страници, " + SimpleDateFormat("d.M.yyyy HH:mm", Locale.ROOT).format(Date()) }
    var title by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Нова книга от $count ${if (count == 1) "страница" else "страници"}") },
        text = {
            Column {
                OutlinedTextField(value = title, onValueChange = { title = it.take(80) }, label = { Text("Заглавие") }, singleLine = true)
                Text(
                    "Текстът ще бъде разпознат от снимките. Това отнема няколко секунди на страница.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(title.trim().ifEmpty { suggestion }) }) { Text("Създай") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}

private fun progressOf(book: Book): Float =
    if (book.sentenceCount > 1) book.position.toFloat() / (book.sentenceCount - 1) else 0f

/** "Глава 5 от 20 · 34%" */
private fun progressText(book: Book): String {
    val percent = "${(progressOf(book) * 100).toInt()}%"
    return if (book.chapters > 1 && book.chapter > 0) "Глава ${book.chapter} от ${book.chapters} · $percent" else "Прочетено: $percent"
}

/** The "more" button of a book in the list. */
@Composable
private fun BookMenu(reader: ReaderController, book: Book, onRename: () -> Unit, onAddPages: () -> Unit, onPages: () -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Още за „${book.title}“")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun entry(label: String, action: () -> Unit) {
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
            entry("Преименувай", onRename)
            entry("Прочети файла наново (с илюстрациите)") { reader.rereadBook(book) }
            if (reader.isScan(book)) {
                entry("Добави страници", onAddPages)
                entry("Подреди или махни страници", onPages)
            }
            entry("Премахни от списъка", onRemove)
        }
    }
}

@Composable
private fun RenameDialog(book: Book, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var title by remember { mutableStateOf(book.title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Преименуване") },
        text = { OutlinedTextField(value = title, onValueChange = { title = it.take(120) }, label = { Text("Заглавие") }) },
        confirmButton = {
            TextButton(
                onClick = {
                    onRename(title)
                    onDismiss()
                },
                enabled = title.isNotBlank(),
            ) { Text("Запази") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}

/** The pages of a photographed book: move one up or down, turn it, or take it out. */
@Composable
private fun PagesEditor(reader: ReaderController, book: Book, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf<List<File>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(version) { pages = reader.pagesOf(book) }
    fun change(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            action()
            version++
            busy = false
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Затвори") }
                    Text("Страници на „${book.title}“", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    "Промените важат от следващото отваряне на книгата. Текстът се разпознава наново само за завъртените страници, " +
                        "а мястото, до което сте стигнали, и отметките се запазват.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                LazyColumn(Modifier.fillMaxSize()) {
                    itemsIndexed(pages, key = { _, page -> page.name }) { index, page ->
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            PageThumbnail(page, version, Modifier.size(width = 62.dp, height = 86.dp))
                            Text("Страница ${index + 1}", modifier = Modifier.weight(1f).padding(start = 14.dp))
                            IconButton(onClick = { change { reader.movePage(book, index, index - 1) } }, enabled = !busy && index > 0) {
                                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Премести страница ${index + 1} по-напред")
                            }
                            IconButton(onClick = { change { reader.movePage(book, index, index + 1) } }, enabled = !busy && index < pages.size - 1) {
                                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Премести страница ${index + 1} по-назад")
                            }
                            IconButton(onClick = { change { reader.rotatePage(book, index) } }, enabled = !busy) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Завърти страница ${index + 1}")
                            }
                            IconButton(onClick = { change { reader.deletePage(book, index) } }, enabled = !busy && pages.size > 1) {
                                Icon(Icons.Filled.Delete, contentDescription = "Махни страница ${index + 1}")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun PageThumbnail(page: File, version: Int, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, page.path, version) {
        value = withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(page.path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 240) sample *= 2
                BitmapFactory.decodeFile(page.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun ContinueCard(
    reader: ReaderController,
    book: Book,
    onContinue: () -> Unit,
    onOpen: () -> Unit,
    menu: @Composable () -> Unit,
) {
    val progress = progressOf(book)
    Card(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onOpen)) {
        Row(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp)) {
            Cover(reader, book, Modifier.size(width = 92.dp, height = 130.dp))
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(top = 4.dp),
                    )
                    menu()
                }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp, end = 12.dp))
                Text(
                    if (book.position == 0) "Още не е започната" else progressText(book),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onContinue) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(if (book.position == 0) " Слушай" else " Продължи", maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The first page of the book, or its initial while the picture is not there. */
@Composable
internal fun Cover(reader: ReaderController, book: Book, modifier: Modifier = Modifier) {
    val drawn by reader.covers.collectAsStateWithLifecycle()
    val image by produceState<ImageBitmap?>(null, book.uri, drawn) {
        value = withContext(Dispatchers.IO) {
            val file = reader.coverFile(book)
            if (file.exists()) BitmapFactory.decodeFile(file.path)?.asImageBitmap() else null
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val picture = image
        if (picture != null) {
            Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                book.title.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookRow(reader: ReaderController, book: Book, onOpen: () -> Unit, menu: @Composable () -> Unit) {
    val progress = progressOf(book)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(reader, book, Modifier.size(width = 46.dp, height = 64.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp))
            Text(
                progressText(book),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        menu()
    }
}
