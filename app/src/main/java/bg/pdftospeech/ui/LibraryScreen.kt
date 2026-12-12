package bg.pdftospeech.ui

import android.graphics.BitmapFactory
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
    Scaffold(
        topBar = { TopAppBar(title = { Text("Моите книги") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("application/pdf")) },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("Отвори PDF") },
            )
        },
    ) { padding ->
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Още няма книги.\nНатиснете „Отвори PDF“, за да изберете файл за слушане.",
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
                    BookRow(reader, book, onOpen = { reader.openBook(book.uri.toUri()) }, onRemove = { toRemove = book })
                    HorizontalDivider()
                }
            }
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

private fun progressOf(book: Book): Float =
    if (book.sentenceCount > 1) book.position.toFloat() / (book.sentenceCount - 1) else 0f

@Composable
private fun ContinueCard(reader: ReaderController, book: Book, onContinue: () -> Unit, onOpen: () -> Unit, onRemove: () -> Unit) {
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
                Button(onClick = onContinue, modifier = Modifier.padding(top = 10.dp)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(if (book.position == 0) " Слушай" else " Продължи", maxLines = 1)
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
private fun BookRow(reader: ReaderController, book: Book, onOpen: () -> Unit, onRemove: () -> Unit) {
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
        IconButton(onClick = onRemove) {
            Icon(Icons.Filled.Delete, contentDescription = "Премахни „${book.title}“ от списъка")
        }
    }
}
