package bg.pdftospeech.bgmtts

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Makes the melody of the voice adjustable. Inside the decoder model the pitch curve and the loudness
 * curve of a sentence are plain tensors on their way to the vocoder; this rewrites the model file so that
 * both pass through a few extra operations steered by three new inputs:
 *
 *  - [RANGE]: how far the pitch moves away from the sentence's average (1 = as the model reads),
 *  - [SHIFT]: natural logarithm of a factor for the whole pitch (0 = unchanged),
 *  - [ENERGY]: the same as [RANGE] for loudness.
 *
 * Only the few protobuf fields that are touched are understood here; everything else is copied as it is.
 */
internal object DecoderPatch {
    const val RANGE = "f0_range"
    const val SHIFT = "f0_shift"
    const val ENERGY = "n_range"

    private const val F0 = "/Squeeze_output_0"
    private const val N = "/Squeeze_1_output_0"
    private const val RAW = "_raw"

    /** The patched model, or null when the model is not built the way this expects. */
    fun apply(model: ByteArray): ByteArray? {
        var patched = 0
        val out = Writer()
        for (f in fields(model, 0, model.size)) {
            if (f.number == 7 && f.wire == 2) { // ModelProto.graph
                val graph = graph(model, f.start, f.end) ?: return null
                out.bytes(7, graph)
                patched++
            } else {
                out.raw(model, f.recordStart, f.end)
            }
        }
        return if (patched == 1) out.toByteArray() else null
    }

    private fun graph(b: ByteArray, from: Int, to: Int): ByteArray? {
        val out = Writer()
        var f0 = 0
        var n = 0
        for (f in fields(b, from, to)) {
            if (f.number != 1 || f.wire != 2) { // not a node
                out.raw(b, f.recordStart, f.end)
                continue
            }
            val outputs = fields(b, f.start, f.end).filter { it.number == 2 && it.wire == 2 }.map { String(b, it.start, it.end - it.start) }.toList()
            val target = outputs.firstOrNull { it == F0 || it == N }
            if (target == null) {
                out.raw(b, f.recordStart, f.end)
                continue
            }
            // The node now produces "<name>_raw"; the operations added after it produce the old name.
            val node = Writer()
            for (nf in fields(b, f.start, f.end)) {
                if (nf.number == 2 && nf.wire == 2 && String(b, nf.start, nf.end - nf.start) == target) {
                    node.string(2, target + RAW)
                } else {
                    node.raw(b, nf.recordStart, nf.end)
                }
            }
            out.bytes(1, node.toByteArray())
            if (target == F0) {
                f0++
                pitchNodes().forEach { out.bytes(1, it) }
            } else {
                n++
                energyNodes().forEach { out.bytes(1, it) }
            }
        }
        if (f0 != 1 || n != 1) return null
        for (name in listOf(RANGE, SHIFT, ENERGY)) out.bytes(11, floatInput(name))
        out.bytes(5, scalar("bgm_voiced", 10f)) // the vocoder's own limit between voiced and unvoiced, in Hz
        out.bytes(5, scalar("bgm_one", 1f))
        return out.toByteArray()
    }

    /** Voiced frames: pitch = exp(mean + range * (log pitch - mean) + shift); other frames stay as they are. */
    private fun pitchNodes(): List<ByteArray> {
        val raw = F0 + RAW
        return listOf(
            node("Greater", listOf(raw, "bgm_voiced"), "bgm_f0_voiced"),
            node("Cast", listOf("bgm_f0_voiced"), "bgm_f0_mask", castTo = 1),
            node("Max", listOf(raw, "bgm_one"), "bgm_f0_pos"),
            node("Log", listOf("bgm_f0_pos"), "bgm_f0_log"),
            node("Mul", listOf("bgm_f0_log", "bgm_f0_mask"), "bgm_f0_masked"),
            node("ReduceSum", listOf("bgm_f0_masked"), "bgm_f0_sum"),
            node("ReduceSum", listOf("bgm_f0_mask"), "bgm_f0_count"),
            node("Max", listOf("bgm_f0_count", "bgm_one"), "bgm_f0_count1"),
            node("Div", listOf("bgm_f0_sum", "bgm_f0_count1"), "bgm_f0_mean"),
            node("Sub", listOf("bgm_f0_log", "bgm_f0_mean"), "bgm_f0_dev"),
            node("Mul", listOf("bgm_f0_dev", RANGE), "bgm_f0_scaled"),
            node("Add", listOf("bgm_f0_scaled", "bgm_f0_mean"), "bgm_f0_moved"),
            node("Add", listOf("bgm_f0_moved", SHIFT), "bgm_f0_shifted"),
            node("Exp", listOf("bgm_f0_shifted"), "bgm_f0_new"),
            node("Where", listOf("bgm_f0_voiced", "bgm_f0_new", raw), F0),
        )
    }

    private fun energyNodes(): List<ByteArray> {
        val raw = N + RAW
        return listOf(
            node("ReduceMean", listOf(raw), "bgm_n_mean"),
            node("Sub", listOf(raw, "bgm_n_mean"), "bgm_n_dev"),
            node("Mul", listOf("bgm_n_dev", ENERGY), "bgm_n_scaled"),
            node("Add", listOf("bgm_n_scaled", "bgm_n_mean"), N),
        )
    }

    private fun node(op: String, inputs: List<String>, output: String, castTo: Int? = null): ByteArray {
        val w = Writer()
        inputs.forEach { w.string(1, it) }
        w.string(2, output)
        w.string(3, "bgm/$output")
        w.string(4, op)
        if (castTo != null) { // AttributeProto { name: "to", i: castTo, type: INT }
            val a = Writer()
            a.string(1, "to")
            a.varint(3, castTo.toLong())
            a.varint(20, 2)
            w.bytes(5, a.toByteArray())
        }
        return w.toByteArray()
    }

    /** ValueInfoProto of a float tensor with one element. */
    private fun floatInput(name: String): ByteArray {
        val dim = Writer().apply { varint(1, 1) }
        val shape = Writer().apply { bytes(1, dim.toByteArray()) }
        val tensor = Writer().apply {
            varint(1, 1) // FLOAT
            bytes(2, shape.toByteArray())
        }
        val type = Writer().apply { bytes(1, tensor.toByteArray()) }
        return Writer().apply {
            string(1, name)
            bytes(2, type.toByteArray())
        }.toByteArray()
    }

    /** TensorProto holding one float. */
    private fun scalar(name: String, value: Float): ByteArray = Writer().apply {
        varint(2, 1) // FLOAT
        string(8, name)
        bytes(9, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array())
    }.toByteArray()

    /** One field of a protobuf message: [recordStart] is where its tag begins, [start]..[end] is its payload. */
    private class Field(val number: Int, val wire: Int, val recordStart: Int, val start: Int, val end: Int)

    private fun fields(b: ByteArray, from: Int, to: Int): Sequence<Field> = sequence {
        var at = from
        while (at < to) {
            val recordStart = at
            var tag = 0L
            var shift = 0
            while (true) {
                val x = b[at++].toInt()
                tag = tag or ((x and 0x7f).toLong() shl shift)
                if (x >= 0) break
                shift += 7
            }
            val wire = (tag and 7).toInt()
            val number = (tag ushr 3).toInt()
            when (wire) {
                0 -> {
                    val start = at
                    while (b[at++] < 0) Unit
                    yield(Field(number, wire, recordStart, start, at))
                }
                1 -> {
                    at += 8
                    yield(Field(number, wire, recordStart, at - 8, at))
                }
                5 -> {
                    at += 4
                    yield(Field(number, wire, recordStart, at - 4, at))
                }
                2 -> {
                    var length = 0L
                    shift = 0
                    while (true) {
                        val x = b[at++].toInt()
                        length = length or ((x and 0x7f).toLong() shl shift)
                        if (x >= 0) break
                        shift += 7
                    }
                    val start = at
                    at += length.toInt()
                    yield(Field(number, wire, recordStart, start, at))
                }
                else -> throw IllegalArgumentException("unsupported protobuf wire type $wire")
            }
        }
    }

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun raw(b: ByteArray, from: Int, to: Int) = out.write(b, from, to - from)

        private fun number(value: Long) {
            var v = value
            while (v and 0x7fL.inv() != 0L) {
                out.write(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }

        fun varint(field: Int, value: Long) {
            number((field.toLong() shl 3) or 0)
            number(value)
        }

        fun bytes(field: Int, value: ByteArray) {
            number((field.toLong() shl 3) or 2)
            number(value.size.toLong())
            out.write(value, 0, value.size)
        }

        fun string(field: Int, value: String) = bytes(field, value.toByteArray())

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
