package bg.pdftospeech.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ReaderController
import bg.pdftospeech.data.Book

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
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                items(books, key = { it.uri }) { book ->
                    BookRow(book, onOpen = { reader.openBook(book.uri.toUri()) }, onRemove = { toRemove = book })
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

@Composable
private fun BookRow(book: Book, onOpen: () -> Unit, onRemove: () -> Unit) {
    val progress = if (book.sentenceCount > 1) book.position.toFloat() / (book.sentenceCount - 1) else 0f
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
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
