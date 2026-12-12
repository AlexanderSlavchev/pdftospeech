package bg.pdftospeech

import android.app.Application

class ReaderApp : Application() {
    /** Created on first use: loading it starts the speech engines. */
    val reader: ReaderController by lazy { ReaderController(this) }
}
