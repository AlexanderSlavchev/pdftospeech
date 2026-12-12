import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0" apply false
}

val onnxVersion by extra("1.22.0")

/**
 * The bgmtts voice and stress models (MIT, https://huggingface.co/monydochev/bgmtts), pinned to one
 * revision and checked by SHA-256. They are fetched once into models/bgmtts and packed into the APK.
 */
val bgmttsRevision = "ab2c14f57baddbf6364a3d734555210df9bde4c1"
val bgmttsFiles = mapOf(
    "text.int8.onnx" to "86fdbb36cbc359360f94dd4b9ca253f064c7195b630457d1764ce3f530ce9a37",
    "decoder.int8.onnx" to "f2e99b82dd11496a70b982754d73af21e28f004e68944d6d816755db58ed4169",
    "stress_small.onnx" to "608529df8a9050bb18e2c2ba586b0d5bc7aa095ad91cf0c470b20d3cfef6f5c8",
)

tasks.register("downloadBgmttsModels") {
    val dir = layout.projectDirectory.dir("models/bgmtts").asFile
    val files = bgmttsFiles
    val revision = bgmttsRevision
    outputs.dir(dir)
    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        dir.mkdirs()
        for ((name, expected) in files) {
            val target = File(dir, name)
            if (target.exists() && sha256(target) == expected) continue
            val tmp = File(dir, "$name.part")
            URI("https://huggingface.co/monydochev/bgmtts/resolve/$revision/$name").toURL().openStream().use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            check(sha256(tmp) == expected) { "Checksum mismatch for $name" }
            tmp.renameTo(target)
        }
    }
}

/**
 * Bulgarian data for the Tesseract text recognizer (Apache 2.0, tesseract-ocr/tessdata_fast 4.1.0), used for
 * scanned PDFs and photographed pages. Fetched once into models/tessdata and packed into the APK.
 */
val ocrDataUrl = "https://cdn.jsdelivr.net/gh/tesseract-ocr/tessdata_fast@4.1.0/bul.traineddata"
val ocrDataSha256 = "aebc9b0fcc8cfaf8a9f38a02bb7b85052bd850744696a2c11cf0081820e5b21e"

tasks.register("downloadOcrData") {
    val target = layout.projectDirectory.file("models/tessdata/bul.traineddata").asFile
    val url = ocrDataUrl
    val expected = ocrDataSha256
    outputs.file(target)
    doLast {
        fun sha256(file: File): String =
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        if (target.exists() && sha256(target) == expected) return@doLast
        target.parentFile.mkdirs()
        val tmp = File(target.parentFile, target.name + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        check(sha256(tmp) == expected) { "Checksum mismatch for ${target.name}" }
        tmp.renameTo(target)
    }
}
