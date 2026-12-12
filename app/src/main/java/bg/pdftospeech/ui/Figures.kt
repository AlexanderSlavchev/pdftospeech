package bg.pdftospeech.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Reads a picture file no larger than [maxSide] needs. */
internal fun decodeSampled(file: File, maxSide: Int): Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
} catch (e: OutOfMemoryError) {
    null
}

/** An illustration, diagram or table of the book, shown small between the paragraphs; a tap opens it large. */
@Composable
fun FigureImage(file: File, onOpen: () -> Unit) {
    val image by produceState<Bitmap?>(null, file.path) {
        value = withContext(Dispatchers.IO) { if (file.exists()) decodeSampled(file, 1200) else null }
    }
    val picture = image ?: return // a picture that could not be read leaves no gap
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Image(
            picture.asImageBitmap(),
            contentDescription = "Илюстрация. Докоснете, за да я видите на цял екран",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .heightIn(max = 380.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White) // drawings with a see-through background stay readable in the dark theme
                .clickable(onClick = onOpen),
        )
    }
}

/** A picture on the whole screen: two fingers zoom, one moves, a double tap zooms in and back. */
@Composable
fun PictureViewer(title: String, load: suspend () -> Bitmap?, onClose: () -> Unit) {
    var loading by remember { mutableStateOf(true) }
    val image by produceState<Bitmap?>(null) {
        value = load()
        loading = false
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val picture = image
            when {
                picture != null -> Image(
                    picture.asImageBitmap(),
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 8f)
                                val limitX = size.width * (scale - 1) / 2
                                val limitY = size.height * (scale - 1) / 2
                                offset = if (scale == 1f) Offset.Zero else Offset((offset.x + pan.x).coerceIn(-limitX, limitX), (offset.y + pan.y).coerceIn(-limitY, limitY))
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                scale = if (scale > 1f) 1f else 3f
                                offset = Offset.Zero
                            })
                        }
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .background(Color.White),
                )
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                else -> Text("Картинката не може да се покаже.", color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
            Row(Modifier.safeDrawingPadding().fillMaxWidth().background(Color(0x99000000)), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Затвори", tint = Color.White) }
                Text(title, color = Color.White, maxLines = 1)
            }
        }
    }
}
