package com.asayman69.pixeltranscriber

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads and manages the on-device speech model.
 *
 * Hard rule for this app: NO model file is bundled in the APK or the repo.
 * The model is fetched in-app from Hugging Face, verified (exact byte size
 * and SHA-256 from the upstream LFS pointers), stored in app-private
 * storage, and can be deleted / re-downloaded at any time.
 *
 * Model: csukuangfj/sherpa-onnx-whisper-base, multilingual Whisper "base"
 * with int8-quantized encoder + decoder. Multilingual Whisper is what makes
 * mixed Hindi + English (Hinglish) audio work; an English-only model would
 * mangle the Hindi parts.
 */
object ModelSpec {
    const val MODEL_NAME = "Whisper base (multilingual, int8)"
    const val MODEL_DIR_NAME = "whisper-base-int8"
    const val BASE_URL =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main"

    data class ModelFile(
        val fileName: String,
        val expectedSizeBytes: Long,
        val expectedSha256: String,
    ) {
        val url: String get() = "$BASE_URL/$fileName"
    }

    // Sizes and SHA-256 values are the upstream Hugging Face LFS values for
    // csukuangfj/sherpa-onnx-whisper-base @ main (verified 2026-12-24).
    // base-tokens.txt is not an LFS file upstream; its SHA-256 below was
    // computed from the file served at the URL above on the same date.
    val FILES: List<ModelFile> = listOf(
        ModelFile(
            fileName = "base-encoder.int8.onnx",
            expectedSizeBytes = 29_120_534L,
            expectedSha256 = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
        ),
        ModelFile(
            fileName = "base-decoder.int8.onnx",
            expectedSizeBytes = 130_672_026L,
            expectedSha256 = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
        ),
        ModelFile(
            fileName = "base-tokens.txt",
            expectedSizeBytes = 816_730L,
            expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
        ),
    )

    val TOTAL_SIZE_BYTES: Long = FILES.sumOf { it.expectedSizeBytes }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024.0 && unitIndex < units.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return "%.1f %s".format(value, units[unitIndex])
    }
}

class ModelManager(context: Context) {
    private val appContext = context.applicationContext

    val modelDir: File
        get() = File(File(appContext.filesDir, "models"), ModelSpec.MODEL_DIR_NAME)

    fun fileFor(spec: ModelSpec.ModelFile): File = File(modelDir, spec.fileName)

    /** Fast presence check: every expected file exists with the exact size. */
    fun isInstalled(): Boolean =
        ModelSpec.FILES.all { spec ->
            val f = fileFor(spec)
            f.isFile && f.length() == spec.expectedSizeBytes
        }

    /** Full integrity check: size + SHA-256 of every file. */
    fun verifyIntegrity(): Boolean =
        ModelSpec.FILES.all { spec ->
            val f = fileFor(spec)
            f.isFile && f.length() == spec.expectedSizeBytes &&
                sha256Hex(f) == spec.expectedSha256
        }

    fun installedSizeBytes(): Long =
        ModelSpec.FILES.sumOf { spec ->
            fileFor(spec).let { if (it.isFile) it.length() else 0L }
        }

    /**
     * Download every missing/invalid file to a `.part` temp file, verify
     * size + SHA-256, then atomically rename into place.
     * [onProgress] receives (bytesDownloadedSoFar, totalBytes).
     * Must be called from a background thread.
     */
    fun download(onProgress: (downloaded: Long, total: Long) -> Unit) {
        modelDir.mkdirs()
        var downloadedSoFar = 0L
        // Count already-valid files toward progress.
        for (spec in ModelSpec.FILES) {
            val f = fileFor(spec)
            if (f.isFile && f.length() == spec.expectedSizeBytes &&
                sha256Hex(f) == spec.expectedSha256
            ) {
                downloadedSoFar += spec.expectedSizeBytes
            }
        }
        onProgress(downloadedSoFar, ModelSpec.TOTAL_SIZE_BYTES)

        for (spec in ModelSpec.FILES) {
            val dest = fileFor(spec)
            if (dest.isFile && dest.length() == spec.expectedSizeBytes &&
                sha256Hex(dest) == spec.expectedSha256
            ) {
                continue
            }
            val part = File(modelDir, spec.fileName + ".part")
            if (part.exists()) part.delete()
            downloadTo(spec, part) { fileBytes ->
                onProgress(downloadedSoFar + fileBytes, ModelSpec.TOTAL_SIZE_BYTES)
            }
            // Verify before it becomes the real model file.
            val actualSize = part.length()
            check(actualSize == spec.expectedSizeBytes) {
                "Downloaded ${spec.fileName} has wrong size " +
                    "($actualSize, expected ${spec.expectedSizeBytes}). Please try again."
            }
            val actualSha = sha256Hex(part)
            check(actualSha == spec.expectedSha256) {
                "Downloaded ${spec.fileName} failed its integrity check " +
                    "(SHA-256 mismatch). Please delete the model and download again."
            }
            if (dest.exists()) dest.delete()
            check(part.renameTo(dest)) {
                "Could not save ${spec.fileName} to app storage."
            }
            downloadedSoFar += spec.expectedSizeBytes
            onProgress(downloadedSoFar, ModelSpec.TOTAL_SIZE_BYTES)
        }
    }

    private fun downloadTo(
        spec: ModelSpec.ModelFile,
        destPart: File,
        onFileProgress: (bytesInThisFile: Long) -> Unit,
    ) {
        val connection = (URL(spec.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "pixel-transcriber-android")
        }
        try {
            val code = connection.responseCode
            check(code in 200..299) {
                "Download of ${spec.fileName} failed (HTTP $code). Check your connection and try again."
            }
            var totalInFile = 0L
            connection.inputStream.use { input ->
                destPart.outputStream().use { out ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        totalInFile += read
                        onFileProgress(totalInFile)
                    }
                    out.flush()
                }
            }
        } catch (e: Exception) {
            destPart.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    fun deleteModel() {
        modelDir.listFiles()?.forEach { it.delete() }
        modelDir.delete()
    }

    companion object {
        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
