package com.asayman69.pixeltranscriber

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * Downloads and manages on-device speech models.
 *
 * Hard rule for this app: NO model file is bundled in the APK or the repo.
 * Models are downloaded in-app from Hugging Face, verified (exact byte size
 * and SHA-256, streamed so a 1 GB file never sits in RAM), stored in
 * app-private storage, and can be deleted / re-downloaded at any time.
 *
 * Catalogue (all multilingual Whisper, int8):
 *  - whisper-turbo    : csukuangfj/sherpa-onnx-whisper-turbo     (DEFAULT)
 *  - whisper-large-v3 : csukuangfj/sherpa-onnx-whisper-large-v3  (max accuracy)
 *  - whisper-base     : csukuangfj/sherpa-onnx-whisper-base      (fast fallback)
 *
 * Sizes and SHA-256 values are the upstream Hugging Face LFS values for the
 * repos' `main` branch (checked 2026-12-24). The three Whisper repos share
 * one byte-identical tokens.txt (same Whisper tokenizer), so its hash is
 * shared too.
 */
object ModelSpec {
    data class ModelFile(
        val fileName: String,
        val expectedSizeBytes: Long,
        val expectedSha256: String,
    ) {
        fun url(repo: String): String =
            "https://huggingface.co/$repo/resolve/main/$fileName"
    }

    data class Model(
        val id: String,
        val displayName: String,
        val description: String,
        val repo: String,
        val dirName: String,
        val files: List<ModelFile>,
        val isDefault: Boolean = false,
    ) {
        val totalSizeBytes: Long = files.sumOf { it.expectedSizeBytes }

        fun fileUrl(file: ModelFile): String = file.url(repo)
    }

    /**
     * Whisper large-v3-turbo: a pruned 4-decoder-layer variant of large-v3,
     * multilingual, int8. Much stronger than base and ~4x faster than
     * large-v3. Default.
     */
    val whisperTurbo = Model(
        id = "whisper-turbo",
        displayName = "Whisper large-v3-turbo (multilingual, int8)",
        description = "Default. Much stronger than base; about 4x faster than large-v3.",
        repo = "csukuangfj/sherpa-onnx-whisper-turbo",
        dirName = "whisper-turbo-int8",
        files = listOf(
            ModelFile(
                fileName = "turbo-encoder.int8.onnx",
                expectedSizeBytes = 674_716_297L,
                expectedSha256 = "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b",
            ),
            ModelFile(
                fileName = "turbo-decoder.int8.onnx",
                expectedSizeBytes = 361_080_764L,
                expectedSha256 = "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547",
            ),
            ModelFile(
                fileName = "turbo-tokens.txt",
                expectedSizeBytes = 816_730L,
                expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            ),
        ),
        isDefault = true,
    )

    /**
     * Whisper large-v3, multilingual, int8. Highest accuracy of the three,
     * but slower and ~1.78 GB. Optional "most accurate" choice.
     */
    val whisperLargeV3 = Model(
        id = "whisper-large-v3",
        displayName = "Whisper large-v3 (multilingual, int8)",
        description = "Max accuracy. Slower than turbo; needs about 1.78 GB.",
        repo = "csukuangfj/sherpa-onnx-whisper-large-v3",
        dirName = "whisper-large-v3-int8",
        files = listOf(
            ModelFile(
                fileName = "large-v3-encoder.int8.onnx",
                expectedSizeBytes = 766_671_985L,
                expectedSha256 = "d531cf17248acc43e8c09b472a0877055e770877857a5332fc1304b36534ec85",
            ),
            ModelFile(
                fileName = "large-v3-decoder.int8.onnx",
                expectedSizeBytes = 1_008_265_203L,
                expectedSha256 = "ebc6bfd88e162a46cb3edee8a7e727e1dcbc65cabecb19e2573695e4d495e1af",
            ),
            ModelFile(
                fileName = "large-v3-tokens.txt",
                expectedSizeBytes = 816_730L,
                expectedSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            ),
        ),
    )

    /**
     * Whisper base, multilingual, int8. Optional "fast/low-storage"
     * fallback only — NOT the default. It is the weakest of the three and
     * is the model most likely to loop or hallucinate.
     */
    val whisperBase = Model(
        id = "whisper-base",
        displayName = "Whisper base (multilingual, int8)",
        description = "Fast fallback (~161 MB). Weaker; can loop or hallucinate.",
        repo = "csukuangfj/sherpa-onnx-whisper-base",
        dirName = "whisper-base-int8",
        files = listOf(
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
        ),
    )

    val ALL: List<Model> = listOf(whisperTurbo, whisperLargeV3, whisperBase)

    val DEFAULT: Model = whisperTurbo

    fun fromId(id: String?): Model? = ALL.firstOrNull { it.id == id }

    /**
     * Decimal units (1 KB = 1000 B, 1 GB = 1,000,000,000 B) so the numbers
     * match the byte sizes on Hugging Face / the download dialog.
     */
    fun formatSize(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1000.0 && unitIndex < units.lastIndex) {
            value /= 1000.0
            unitIndex++
        }
        return "%.2f %s".format(Locale.ROOT, value, units[unitIndex])
    }
}

/**
 * Per-model download/integrity manager.
 *
 * Large files (>1 GB) are downloaded with streaming + HTTP Range resume:
 * a `.part` file holds whatever arrived, and a retry continues from the
 * last complete byte instead of starting over. Each file is verified
 * (size + SHA-256, computed while streaming) and only then atomically
 * renamed to its final name, so a partially downloaded model is never
 * visible to the transcriber.
 */
class ModelManager(context: Context, val spec: ModelSpec.Model) {
    private val appContext = context.applicationContext

    val modelDir: File
        get() = File(File(appContext.filesDir, "models"), spec.dirName)

    private fun fileFor(file: ModelSpec.ModelFile): File =
        File(modelDir, file.fileName)

    /** Fast presence check: every expected file exists with the exact size. */
    fun isInstalled(): Boolean = spec.files.all { file ->
        val f = fileFor(file)
        f.isFile && f.length() == file.expectedSizeBytes
    }

    /** Full integrity check: size + SHA-256 of every file. */
    fun verifyIntegrity(): Boolean = spec.files.all { file ->
        val f = fileFor(file)
        f.isFile && f.length() == file.expectedSizeBytes &&
            sha256Hex(f) == file.expectedSha256
    }

    fun installedSizeBytes(): Long = spec.files.sumOf { file ->
        fileFor(file).let { if (it.isFile) it.length() else 0L }
    }

    /** Free bytes on the app's storage volume, or -1 if unknown. */
    fun availableFreeSpaceBytes(): Long =
        runCatching {
            StatFs(appContext.filesDir.absolutePath).availableBytes
        }.getOrDefault(-1L)

    /**
     * Download every missing/corrupt file to a `.part` temp file, verify
     * size + SHA-256, then atomically rename it into place. Partial
     * downloads are resumed with HTTP Range when the server supports it.
     * The transfer is streamed in 256 KiB chunks (no whole-file buffering).
     *
     * [onProgress] receives (downloadedTotalBytes, totalBytes, currentFile).
     * Must be called from a background thread.
     */
    fun download(
        onProgress: (downloaded: Long, total: Long, currentFile: String) -> Unit = { _, _, _ -> },
    ) {
        require(spec.files.isNotEmpty()) { "Model has no files." }
        modelDir.mkdirs()

        // One pass: count already-verified files and collect the rest.
        val toFetch = mutableListOf<ModelSpec.ModelFile>()
        var downloadedSoFar = 0L
        for (file in spec.files) {
            val dest = fileFor(file)
            if (dest.isFile && dest.length() == file.expectedSizeBytes &&
                sha256Hex(dest) == file.expectedSha256
            ) {
                downloadedSoFar += file.expectedSizeBytes
            } else {
                toFetch += file
            }
        }
        onProgress(downloadedSoFar, spec.totalSizeBytes, "")

        for (file in toFetch) {
            val dest = fileFor(file)
            val part = File(modelDir, file.fileName + ".part")
            var attempts = 0
            var succeeded = false

            while (!succeeded) {
                // A previous attempt may have left a complete part file.
                if (part.isFile && part.length() == file.expectedSizeBytes) {
                    if (sha256Hex(part) == file.expectedSha256) {
                        promote(part, dest, file)
                        downloadedSoFar += file.expectedSizeBytes
                        onProgress(downloadedSoFar, spec.totalSizeBytes, "")
                        succeeded = true
                        break
                    }
                    // Complete but wrong bytes: start this file over.
                    part.delete()
                }

                val resumeFrom =
                    if (part.isFile && part.length() in 1 until file.expectedSizeBytes) {
                        part.length()
                    } else {
                        if (part.exists()) part.delete()
                        0L
                    }
                val base = downloadedSoFar + resumeFrom

                try {
                    downloadToFile(file, part, resumeFrom) { written ->
                        onProgress(base + written, spec.totalSizeBytes, file.fileName)
                    }

                    val actualSize = part.length()
                    if (actualSize != file.expectedSizeBytes) {
                        throw IllegalStateException(
                            "Downloaded ${file.fileName} has the wrong size " +
                                "($actualSize, expected ${file.expectedSizeBytes})."
                        )
                    }
                    if (sha256Hex(part) == file.expectedSha256) {
                        promote(part, dest, file)
                        downloadedSoFar += file.expectedSizeBytes
                        onProgress(downloadedSoFar, spec.totalSizeBytes, "")
                        succeeded = true
                        break
                    }
                    // Complete but corrupt: drop it and fetch again.
                    part.delete()
                    throw IllegalStateException("SHA-256 mismatch for ${file.fileName}")
                } catch (e: Exception) {
                    attempts++
                    if (attempts >= 2) {
                        throw IllegalStateException(
                            "Download of ${file.fileName} was interrupted or failed " +
                                "its integrity check. Tap Download again to resume/retry.",
                            e,
                        )
                    }
                    // Keep a partial .part so the next attempt resumes it;
                    // a corrupt complete part was deleted above and will be
                    // re-fetched from byte 0.
                }
            }
        }
    }

    private fun promote(part: File, dest: File, file: ModelSpec.ModelFile) {
        if (dest.exists()) dest.delete()
        check(part.renameTo(dest)) {
            "Could not save ${file.fileName} to app storage."
        }
    }

    /**
     * One HTTP attempt. If [resumeFrom] > 0 and the server answers 206,
     * append at that offset. If it answers 200 (no Range support or a
     * redirect that dropped the header), restart the file cleanly. On a
     * network error the partial `.part` is kept so the caller can resume.
     */
    private fun downloadToFile(
        file: ModelSpec.ModelFile,
        part: File,
        resumeFrom: Long,
        onBytes: (writtenInThisAttempt: Long) -> Unit,
    ) {
        val connection = (URL(file.url(spec.repo)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "pixel-transcriber-android")
            // Prevent a proxy from compressing the body: that would break
            // both the byte count and the SHA-256.
            setRequestProperty("Accept-Encoding", "identity")
            if (resumeFrom > 0) {
                setRequestProperty("Range", "bytes=$resumeFrom-")
            }
        }

        try {
            val code = connection.responseCode
            when {
                code == 206 && resumeFrom > 0 -> {
                    val contentRange = connection.getHeaderField("Content-Range")
                    val start = contentRange
                        ?.substringAfter("bytes ")
                        ?.substringBefore('-')
                        ?.toLongOrNull()
                    if (start != resumeFrom) {
                        // The server ignored/resized the range: restart the
                        // file cleanly (the caller retries if needed).
                        part.delete()
                        throw IllegalStateException(
                            "Server did not resume at byte $resumeFrom " +
                                "(Content-Range: $contentRange)."
                        )
                    } else {
                        appendToFile(part, connection.inputStream, onBytes)
                    }
                }

                code in 200..299 -> {
                    if (resumeFrom > 0) part.delete()
                    FileOutputStream(part).use { out ->
                        connection.inputStream.use { input ->
                            copyWithProgress(input, out, onBytes)
                        }
                    }
                }

                else -> throw IllegalStateException(
                    "Download of ${file.fileName} failed (HTTP $code). " +
                        "Check your connection and try again."
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun copyWithProgress(
        input: InputStream,
        out: OutputStream,
        onBytes: (Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
            onBytes(total)
        }
        out.flush()
    }

    private fun appendToFile(
        file: File,
        input: InputStream,
        onBytes: (Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        FileOutputStream(file, true).use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
                onBytes(total)
            }
            out.flush()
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