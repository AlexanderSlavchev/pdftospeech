package bg.pdftospeech.ui

import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.widthIn

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import bg.pdftospeech.ReaderController
import bg.pdftospeech.text.Stress
import bg.pdftospeech.tts.SpeechStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** [whole]: the preset also sets how low the voice is, and goes with the man's voice. */
private class Preset(val name: String, val style: SpeechStyle, val whole: Boolean = false)

/** Ready-made ways of reading; the pitch of the voice is a personal taste and is left as the reader set it. */
private val PRESETS = listOf(
    Preset("Обикновено", SpeechStyle()),
    Preset("Разказвач", SpeechStyle(intonation = 1.15f, pauses = 1.35f, energy = 1.1f)),
    Preset("Изразително", SpeechStyle(intonation = 1.4f, pauses = 1.15f, energy = 1.25f)),
    Preset("Спокойно", SpeechStyle(intonation = 0.85f, pauses = 1.5f, energy = 0.85f)),
    Preset("Равно", SpeechStyle(intonation = 0.65f, pauses = 1f, energy = 0.8f)),
    // The narrator of film trailers: a dark low voice, slow, with weight on every phrase and long stops.
    Preset("Филмов диктор", SpeechStyle(intonation = 0.9f, pauses = 1.6f, energy = 1.3f, pitch = -1.5f, depth = 2.5f, tempo = 0.9f), whole = true),
)

private fun SpeechStyle.matches(other: SpeechStyle) =
    abs(intonation - other.intonation) < 0.01f && abs(pauses - other.pauses) < 0.01f && abs(energy - other.energy) < 0.01f &&
        abs(tempo - other.tempo) < 0.01f

internal val THEMES = listOf("system" to "Като на телефона", "light" to "Светла", "dark" to "Тъмна", "sepia" to "Сепия")

/**
 * All settings in one place: the voice and the way it reads (melody, pauses, accents, pitch), speed,
 * the look of the text, and the reader's corrections of how words are said.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(reader: ReaderController, playing: Boolean, onDismiss: () -> Unit) {
    val rate by reader.rate.collectAsStateWithLifecycle()
    val fontSize by reader.fontSize.collectAsStateWithLifecycle()
    val theme by reader.theme.collectAsStateWithLifecycle()
    val replacements by reader.replacements.collectAsStateWithLifecycle()
    val musicTerms by reader.musicTerms.collectAsStateWithLifecycle()
    val smartReading by reader.smartReading.collectAsStateWithLifecycle()
    var replacementDialog by remember { mutableStateOf<String?>(null) }
    var tips by remember { mutableStateOf(false) }
    replacementDialog?.let { ReplacementDialog(reader, it, onDismiss = { replacementDialog = null }) }
    if (tips) IntroDialog(onDone = { tips = false })
    val voices by reader.voices.collectAsStateWithLifecycle()
    val selected by reader.voice.collectAsStateWithLifecycle()
    val saved by reader.style.collectAsStateWithLifecycle()
    val stress by reader.stress.collectAsStateWithLifecycle()
    val neural = selected.startsWith(ReaderController.NEURAL)
    // What the sliders show while they are dragged; it reaches the voice when the finger is lifted.
    var style by remember(saved) { mutableStateOf(saved) }
    fun apply(new: SpeechStyle) {
        style = new
        reader.setStyle(new)
        reader.restartCurrentIfPlaying()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Настройки", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
            Text("Глас", style = MaterialTheme.typography.titleMedium)
            voices.forEach { voice ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = voice.id == selected, role = Role.RadioButton) {
                            reader.setVoice(voice.id)
                            if (!playing) reader.playSample()
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = voice.id == selected, onClick = null, modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp))
                    Text(voice.label, modifier = Modifier.padding(start = 8.dp))
                }
            }
            Text(
                if (playing) "Гласът се сменя веднага, докато слушате." else "Докоснете глас, за да го чуете.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Начин на четене", style = MaterialTheme.typography.titleMedium)
            // On several rows, so that no style hides beyond the edge of the screen.
            FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PRESETS.forEach { preset ->
                    FilterChip(
                        selected = style.matches(preset.style),
                        onClick = {
                            if (preset.whole) {
                                if (neural) reader.setVoice(ReaderController.NEURAL + "man")
                                apply(preset.style)
                            } else {
                                // Coming back from a preset that changed the voice itself, the voice is the reader's own again.
                                val own = PRESETS.none { it.whole && style.matches(it.style) }
                                apply(preset.style.copy(pitch = if (own) style.pitch else 0f, depth = if (own) style.depth else 0f))
                            }
                        },
                        label = { Text(preset.name) },
                    )
                }
            }
            if (!neural) {
                Text(
                    "Системният глас на телефона позволява само смяна на височината. Останалите настройки действат при „Глас БГ“.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            StyleSlider(
                "Интонация", "${(style.intonation * 100).roundToInt()}%", "по-равна", "по-жива",
                style.intonation, 0.5f..1.6f, enabled = neural,
                onChange = { style = style.copy(intonation = it.step(0.05f)) }, onDone = { apply(style) },
            )
            StyleSlider(
                "Паузи", "${(style.pauses * 100).roundToInt()}%", "по-къси", "по-дълги",
                style.pauses, 0.5f..2f, enabled = neural,
                onChange = { style = style.copy(pauses = it.step(0.05f)) }, onDone = { apply(style) },
            )
            StyleSlider(
                "Сила на акцентите", "${(style.energy * 100).roundToInt()}%", "по-меко", "по-отсечено",
                style.energy, 0.6f..1.4f, enabled = neural,
                onChange = { style = style.copy(energy = it.step(0.05f)) }, onDone = { apply(style) },
            )
            StyleSlider(
                "Височина на гласа", String.format(Locale.ROOT, "%+.1f", style.pitch).replace("+0.0", "0").replace("-0.0", "0"),
                "по-нисък", "по-висок",
                style.pitch, -3f..3f, enabled = true,
                onChange = { style = style.copy(pitch = it.step(0.5f)) }, onDone = { apply(style) },
            )
            StyleSlider(
                "Плътност на гласа", String.format(Locale.ROOT, "%.1f", style.depth).replace("0.0", "0"),
                "както е", "по-плътен и тъмен",
                style.depth, 0f..4f, enabled = neural,
                onChange = { style = style.copy(depth = it.step(0.5f)) }, onDone = { apply(style) },
            )
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { reader.playSample() }) { Text("Чуй пример") }
                TextButton(onClick = { apply(SpeechStyle()) }, enabled = style != SpeechStyle()) { Text("Върни обикновеното") }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Скорост", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SPEEDS.forEach { speed ->
                    FilterChip(
                        selected = speed == rate,
                        onClick = {
                            reader.setRate(speed)
                            reader.restartCurrentIfPlaying()
                        },
                        label = { Text(speedLabel(speed)) },
                    )
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Текст на екрана", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Размер", modifier = Modifier.padding(end = 12.dp))
                OutlinedButton(
                    onClick = { reader.setFontSize(fontSize - 2) },
                    enabled = fontSize > ReaderController.MIN_FONT,
                    modifier = Modifier.semantics { contentDescription = "По-дребен текст" },
                ) { Text("А−") }
                Text("$fontSize", modifier = Modifier.padding(horizontal = 14.dp))
                OutlinedButton(
                    onClick = { reader.setFontSize(fontSize + 2) },
                    enabled = fontSize < ReaderController.MAX_FONT,
                    modifier = Modifier.semantics { contentDescription = "По-едър текст" },
                ) { Text("А+") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                THEMES.forEach { (id, label) ->
                    FilterChip(selected = id == theme, onClick = { reader.setTheme(id) }, label = { Text(label) })
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Четене по смисъл", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth().toggleable(value = smartReading, role = Role.Switch) { reader.setSmartReading(it) }.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Чети според това какво е текстът", modifier = Modifier.weight(1f))
                Switch(checked = smartReading, onCheckedChange = null)
            }
            Text(
                "Заглавията и подзаглавията се четат по-бавно и с пауза преди и след тях, между абзаците има кратка пауза, " +
                    "репликите в диалог са по-живи, а бележките, надписите под фигури и текстът в скоби – по-тихо и по-ниско. " +
                    "Знаците за бележка под линия (¹, [12], *) и водещите точки в съдържанието не се изговарят.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Музика и звук", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth().toggleable(value = musicTerms, role = Role.Switch) { reader.setMusicTerms(it) }.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Чети нотите и акордите като музикант", modifier = Modifier.weight(1f))
                Switch(checked = musicTerms, onCheckedChange = null)
            }
            Text(
                "C# се чете „до диез“, Am7 – „ла минор седем“, 4:1 – „четири към едно“. Мерките (44.1 kHz, −6 dB, 24-bit, " +
                    "120 BPM, 4/4) се четат правилно и без това. Действа при гласовете „Глас БГ“.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Чети като…", style = MaterialTheme.typography.titleMedium)
            Text(
                "За имена, съкращения и чужди думи, които гласът казва грешно: напишете как да се чуват. " +
                    "Може и със задържане на пръст върху думата в текста.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            replacements.entries.sortedBy { it.key }.forEach { (word, spoken) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$word → $spoken", modifier = Modifier.weight(1f))
                    TextButton(onClick = { replacementDialog = word }) { Text("Промени") }
                    TextButton(
                        onClick = { reader.setReplacement(word, null) },
                        modifier = Modifier.semantics { contentDescription = "Махни замяната за „$word“" },
                    ) { Text("Махни") }
                }
            }
            OutlinedButton(onClick = { replacementDialog = "" }, modifier = Modifier.padding(top = 4.dp)) { Text("Добави дума") }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Text("Ударения", style = MaterialTheme.typography.titleMedium)
            Text(
                "Ако гласът сложи ударението на грешно място, задръжте пръст върху думата в текста и изберете правилното " +
                    "(става и за английски думи). " +
                    "Поправката важи за всички книги.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            stress.entries.sortedBy { it.key }.forEach { (word, index) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val shown = if (Stress.isLatinWord(word)) {
                        val said = remember(word) { Stress.parseReading(reader.latinReading(word)).first }
                        "$word → " + (if (index < said.length) Stress.mark(said, index) else said)
                    } else {
                        stressShown(word, index)
                    }
                    Text(shown, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { reader.setStress(word, null) },
                        modifier = Modifier.semantics { contentDescription = "Махни поправката за „$word“" },
                    ) { Text("Махни") }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            TextButton(onClick = { tips = true }) { Text("Как се използва приложението") }
        }
    }
}

/** A new "read X as Y" rule, or a change of the one for [word]. */
@Composable
fun ReplacementDialog(reader: ReaderController, word: String, onDismiss: () -> Unit) {
    val replacements by reader.replacements.collectAsStateWithLifecycle()
    var written by remember { mutableStateOf(word) }
    var spoken by remember { mutableStateOf(replacements[word.lowercase()].orEmpty()) }
    val valid = written.isNotBlank() && written.trim().none { it.isWhitespace() } && spoken.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Чети като…") },
        text = {
            Column {
                OutlinedTextField(
                    value = written,
                    onValueChange = { written = it.take(40) },
                    label = { Text("Както е написано (една дума)") },
                    singleLine = true,
                    enabled = word.isEmpty(),
                )
                OutlinedTextField(
                    value = spoken,
                    onValueChange = { spoken = it.take(80) },
                    label = { Text("Как да се чува") },
                    singleLine = true,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Text(
                    "Например „НАТО“ → „нато“, „Shakespeare“ → „Шекспир“, „км“ → „километра“.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                OutlinedButton(
                    onClick = { reader.playSample(spoken, applyCorrections = false) },
                    enabled = spoken.isNotBlank(),
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Чуй") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    reader.setReplacement(written, spoken)
                    onDismiss()
                },
                enabled = valid,
            ) { Text("Запази") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}

/** The three things worth knowing at the first start. */
@Composable
fun IntroDialog(onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Добре дошли в Четец") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Tip(
                    "1. Добавете книга",
                    "С бутона „Добави книга“ отваряте файл (PDF, EPUB, FB2, DOCX, TXT) или снимате страниците на хартиена книга. " +
                        "После натиснете голямото копче за слушане – четенето продължава и при заключен екран.",
                )
                Tip(
                    "2. Изберете глас и начин на четене",
                    "Зъбното колело горе вдясно отваря настройките: глас, интонация, паузи, скорост, размер на текста и тема.",
                )
                Tip(
                    "3. Поправете дума, която звучи грешно",
                    "Задръжте пръст върху думата в текста: избирате къде пада ударението или как да се чете изцяло. " +
                        "Докосване на изречение започва четенето оттам.",
                )
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Разбрах") } },
    )
}

@Composable
private fun Tip(title: String, text: String) {
    Column(Modifier.padding(bottom = 14.dp).widthIn(max = 480.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
    }
}

private fun Float.step(size: Float): Float = (this / size).roundToInt() * size

/** "въ̀лна (вЪлна)": the mark the voice reads, and the same in capitals for fonts that draw the mark badly. */
internal fun stressShown(word: String, index: Int): String {
    if (index !in word.indices) return word
    val lower = word.lowercase()
    return Stress.mark(lower, index) + "  (" + lower.substring(0, index) + lower[index].uppercaseChar() + lower.substring(index + 1) + ")"
}

@Composable
private fun StyleSlider(
    title: String,
    value: String,
    low: String,
    high: String,
    position: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.padding(top = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
        Slider(
            value = position.coerceIn(range),
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "$title: $value" },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(low, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(high, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Opened by a long press on a word: where its stress falls, or what to say instead of it. */
@Composable
fun StressDialog(reader: ReaderController, word: String, onDismiss: () -> Unit) {
    val stress by reader.stress.collectAsStateWithLifecycle()
    val replacements by reader.replacements.collectAsStateWithLifecycle()
    val voice by reader.voice.collectAsStateWithLifecycle()
    val neural = voice.startsWith(ReaderController.NEURAL)
    val latin = remember(word) { Stress.isLatinWord(word) }
    // A word in Latin letters is shown the way the voice says it, in Bulgarian letters; the stress is chosen there.
    val reading by produceState<Pair<String, Int?>?>(if (latin) null else word to null, word) {
        if (latin) value = withContext(Dispatchers.Default) { Stress.parseReading(reader.latinReading(word)) }
    }
    val said = reading?.first ?: ""
    val vowels = remember(said) { if (' ' in said) emptyList() else Stress.vowels(said) }
    var choice by remember(word, said) { mutableStateOf(stress[word.lowercase()]?.takeIf { it in vowels }) }
    var spoken by remember(word) { mutableStateOf(replacements[word.lowercase()].orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Думата „${word.lowercase()}“") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (latin && said.isNotEmpty()) {
                    Text(
                        "Гласът я казва „${reading?.second?.let { Stress.mark(said, it) } ?: said}“.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (vowels.size >= 2) {
                    Text("Ударение", style = MaterialTheme.typography.titleSmall)
                    if (!neural) {
                        Text(
                            "Поправките на ударения действат при гласовете „Глас БГ“, а сега е избран системен глас.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    @Composable
                    fun option(index: Int?, label: String) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = choice == index, role = Role.RadioButton) { choice = index },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == index, onClick = null, modifier = Modifier.padding(vertical = 10.dp, horizontal = 4.dp))
                            Text(label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    option(null, "Както реши гласът")
                    vowels.forEach { option(it, stressShown(said, it)) }
                }
                OutlinedTextField(
                    value = spoken,
                    onValueChange = { spoken = it.take(80) },
                    label = { Text("Или чети думата като") },
                    singleLine = true,
                    modifier = Modifier.padding(top = 8.dp),
                )
                OutlinedButton(
                    onClick = {
                        val sample = spoken.trim().ifEmpty { choice?.let { Stress.mark(said, it) } ?: word }
                        reader.playSample(sample, applyCorrections = false)
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Чуй") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (vowels.size >= 2) reader.setStress(word, choice)
                reader.setReplacement(word, spoken)
                onDismiss()
            }) { Text("Запази") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
    )
}
