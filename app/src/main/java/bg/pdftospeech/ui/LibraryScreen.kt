package bg.pdftospeech.ui

import android.app.Activity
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
        topBar = { TopAppBar(title = { Text("Моите книги") }) },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(
                    onClick = { addMenu = true },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Добави книга") },
                )
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Отвори PDF файл") },
                        onClick = {
                            addMenu = false
                            picker.launch(arrayOf("application/pdf"))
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
                    "Още няма книги.\nНатиснете „Добави книга“, за да отворите PDF файл или да снимате страници от хартиена книга.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 88.dp)) {
                // The book that was read last, ready to go on with one press.
                item(key = "continue") {
                    val book = books.first()
                    ContinueCard(
                        reader, book,
                        onContinue = { reader.openBook(book.uri.toUri(), autoPlay = true) },
                        onOpen = { reader.openBook(book.uri.toUri()) },
                        onRemove = { toRemove = book },
                        onAddPages = { appendMenu = book },
                    )
                }
                if (books.size > 1) {
                    item(key = "others") {
                        Text(
                            "Други книги",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                        )
                    }
                }
                items(books.drop(1), key = { it.uri }) { book ->
                    BookRow(reader, book, onOpen = { reader.openBook(book.uri.toUri()) }, onRemove = { toRemove = book }, onAddPages = { appendMenu = book })
                    HorizontalDivider()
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
                    Text("„${book.title}“ ще изчезне от списъка заедно с мястото, до което сте стигнали. Самият PDF файл остава на телефона.")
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

@Composable
private fun ContinueCard(
    reader: ReaderController,
    book: Book,
    onContinue: () -> Unit,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    onAddPages: () -> Unit,
) {
    val progress = progressOf(book)
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onOpen)) {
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
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Filled.Delete, contentDescription = "Премахни „${book.title}“ от списъка")
                    }
                }
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp, end = 12.dp))
                Text(
                    if (book.position == 0) "Още не е започната" else "Прочетено: ${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onContinue) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(if (book.position == 0) " Слушай" else " Продължи", maxLines = 1)
                    }
                    if (reader.isScan(book)) {
                        IconButton(onClick = onAddPages) {
                            Icon(Icons.Filled.Add, contentDescription = "Добави страници към „${book.title}“")
                        }
                    }
                }
            }
        }
    }
}

/** The first page of the book, or its initial while the picture is not there. */
@Composable
private fun Cover(reader: ReaderController, book: Book, modifier: Modifier = Modifier) {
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
private fun BookRow(reader: ReaderController, book: Book, onOpen: () -> Unit, onRemove: () -> Unit, onAddPages: () -> Unit) {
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
                "Прочетено: ${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (reader.isScan(book)) {
            IconButton(onClick = onAddPages) {
                Icon(Icons.Filled.Add, contentDescription = "Добави страници към „${book.title}“")
            }
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Filled.Delete, contentDescription = "Премахни „${book.title}“ от списъка")
        }
    }
}
