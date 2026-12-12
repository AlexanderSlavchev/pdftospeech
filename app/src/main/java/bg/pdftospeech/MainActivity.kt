package bg.pdftospeech

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ui.IntroDialog
import bg.pdftospeech.ui.LibraryScreen
import bg.pdftospeech.ui.ReaderScreen

class MainActivity : ComponentActivity() {
    private val reader: ReaderController get() = (application as ReaderApp).reader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openFromIntent(intent)
        setContent {
            val theme by reader.theme.collectAsStateWithLifecycle()
            val dark = when (theme) {
                "dark" -> true
                "light", "sepia" -> false
                else -> isSystemInDarkTheme()
            }
            val context = LocalContext.current
            val colors = when {
                theme == "sepia" -> sepiaColors
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            // Clock and battery icons must stay readable on the chosen theme, whatever the phone's own setting.
            DisposableEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose { }
            }
            MaterialTheme(colorScheme = colors) {
                val state by reader.state.collectAsStateWithLifecycle()
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reader.retryEngineIfNeeded() }
                val introShown by reader.introShown.collectAsStateWithLifecycle()
                if (!introShown) IntroDialog(onDone = reader::setIntroShown)
                if (state.book == null) {
                    LibraryScreen(reader)
                } else {
                    BackHandler { reader.closeBook() }
                    ReaderScreen(reader, state)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromIntent(intent)
    }

    private fun openFromIntent(intent: Intent?) {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        reader.openBook(uri)
    }
}

/** Warm paper colours, easier on the eyes for long reading. */
private val sepiaColors = lightColorScheme(
    primary = ComposeColor(0xFF7A5230),
    onPrimary = ComposeColor(0xFFFFFFFF),
    primaryContainer = ComposeColor(0xFFE8CFA6),
    onPrimaryContainer = ComposeColor(0xFF2E1D0B),
    secondaryContainer = ComposeColor(0xFFE8D9BC),
    onSecondaryContainer = ComposeColor(0xFF2E1D0B),
    background = ComposeColor(0xFFF6EEDC),
    onBackground = ComposeColor(0xFF3B2F22),
    surface = ComposeColor(0xFFF6EEDC),
    onSurface = ComposeColor(0xFF3B2F22),
    surfaceVariant = ComposeColor(0xFFE9DFC8),
    onSurfaceVariant = ComposeColor(0xFF5E5140),
    surfaceContainer = ComposeColor(0xFFEFE5CF),
    surfaceContainerHigh = ComposeColor(0xFFEADFC6),
    surfaceContainerHighest = ComposeColor(0xFFE5D9BE),
    surfaceContainerLow = ComposeColor(0xFFF2E9D5),
    outline = ComposeColor(0xFF8A7B66),
    outlineVariant = ComposeColor(0xFFD3C6AB),
)
