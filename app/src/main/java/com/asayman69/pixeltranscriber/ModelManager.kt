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
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Downloads and manages on-device speech models.
 *
 * Hard rule for this app: NO model file is bundled in the APK or the repo.
 * Models are downloaded in-app from Hugging Face, verified (exact byte size
 * and SHA-256, streamed so a 1 GB file never sits in RAM), stored in
 * app-private storage, and can be deleted / re-downloaded at any time.
 *
 * Catalogue (all multilingual Whisper/Parakeet models, int8):
 *  - parakeet-tdt-0.6b-v2-int8 : NVIDIA Parakeet TDT 0.6B v2, English (DEFAULT)
 *  - whisper-base     : csukuangfj/sherpa-onnx-whisper-base      (fast fallback)
 *
 * Sizes and SHA-256 values are the upstream Hugging Face LFS values for the
 * repos' `main` branch (checked 2026-12-24). The two Whisper repos share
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
        val archiveUrl: String? = null,
        val archiveFileName: String? = null,
        val archiveSizeBytes: Long = 0L,
        val archiveSha256: String? = null,
    ) {
        val totalSizeBytes: Long = files.sumOf { it.expectedSizeBytes }
        val isArchive: Boolean get() = archiveUrl != null
        /** Peak disk need: archive + extracted files for archive models. */
        val requiredDiskBytes: Long
            get() = if (isArchive) archiveSizeBytes + totalSizeBytes else totalSizeBytes

        fun fileUrl(file: ModelFile): String = file.url(repo)
    }

    /**
     * Whisper turbo: a pruned 4-decoder-layer multilingual Whisper int8
     * model. Much stronger than base. Default.
     */
    val whisperTurbo = Model(
        id = "whisper-turbo",
        displayName = "Whisper turbo (multilingual, int8)",
        description = "Default. Much stronger than base.",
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
     * Whisper base, multilingual, int8. Optional "fast/low-storage"
     * fallback only — NOT the default. It is the weakest of the two and
     * is the model most likely to loop or hallucinate.
     */
    val whisperBase = Model(
        id = "whisper-base",
        displayName = "Whisper base (multilingual, int8)",
        description = "Fast fallback (~161 MB). Weaker; can loop or hallucinate. " +
                "Apache-2.0 (Whisper).",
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

    /**
     * NVIDIA Parakeet TDT 0.6B v2 int8 (English-only) — the primary model.
     * Downloaded as the official sherpa-onnx tar.bz2 archive, verified by
     * archive SHA-256, extracted to filesDir/parakeet-v2-int8, and every
     * extracted file (including encoder.int8.weights and ort.config) is
     * SHA-256 verified. The encoder uses ONNX external data, so the weights
     * must stay beside encoder.int8.onnx.
     */
    val parakeet = Model(
        id = "parakeet-tdt-0.6b-v2-int8",
        displayName = "Parakeet TDT 0.6B v2 (English, int8)",
        description = "Default English model. ~482 MB archive / ~631 MB extracted. " +
            "Strong English accuracy (sherpa-onnx harness 6.48% FLEURS WER), " +
            "punctuation/casing. 2 threads, CPU. Weights CC-BY-4.0 (NVIDIA); " +
            "export Apache-2.0 (sherpa-onnx).",
        repo = "",
        dirName = "parakeet-v2-int8",
        files = listOf(
            ModelFile(
                fileName = "encoder.int8.onnx",
                expectedSizeBytes = 42_502_569L,
                expectedSha256 = "742e2e690c0e3c4196a7563c78152828e6c11a8c91f8c9152844ea8541355837",
            ),
            ModelFile(
                fileName = "encoder.int8.weights",
                expectedSizeBytes = 609_820_416L,
                expectedSha256 = "b6678f0e972a038eb45f0f891c3a6be4a810131570e1d4b4702112a7b5aacfbb",
            ),
            ModelFile(
                fileName = "decoder.int8.onnx",
                expectedSizeBytes = 7_257_753L,
                expectedSha256 = "4d097bae3bac5c96018d5293ba39f1b657296102b142affda40378f38b020f41",
            ),
            ModelFile(
                fileName = "joiner.int8.onnx",
                expectedSizeBytes = 1_739_080L,
                expectedSha256 = "77a29f3e5ac7d37074e0af465391b80f314015d5b97f0f90c6c7767f1d56f428",
            ),
            ModelFile(
                fileName = "tokens.txt",
                expectedSizeBytes = 9_384L,
                expectedSha256 = "ec182b70dd42113aff6c5372c75cac58c952443eb22322f57bbd7f53977d497d",
            ),
            ModelFile(
                fileName = "ort.config",
                expectedSizeBytes = 43L,
                expectedSha256 = "50e7833bd35c72db4196a611dfa432ad0446a7c2fa06dbaa93b6d4ae2c864b14",
            ),
        ),
        archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
        archiveFileName = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
        archiveSizeBytes = 482_423_982L,
        archiveSha256 = "32138e576b4f074155bb3c51f3a7c242c741948b5fce2c6e670cfbf43ccd4775",
        isDefault = true,
    )

    val ALL: List<Model> = listOf(parakeet, whisperBase)

    val DEFAULT: Model = parakeet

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

        if (spec.isArchive) {
            downloadArchive(spec, onProgress)
            return
        }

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

    /**
     * Downloads the official tar.bz2 archive (resumable via Range), verifies
     * its size + SHA-256, extracts/verifies every required file into the
     * model dir, then removes the archive. Extraction uses commons-compress
     * and the ONNX external-data weights must stay beside the graph.
     */
    private fun downloadArchive(
        spec: ModelSpec.Model,
        onProgress: (downloaded: Long, total: Long, currentFile: String) -> Unit,
    ) {
        val downloadsDir = File(appContext.filesDir, "model-downloads").apply { mkdirs() }
        val archiveName = spec.archiveFileName!!
        val archive = File(downloadsDir, archiveName)
        val part = File(downloadsDir, archiveName + ".part")

        // Already extracted and verified?
        if (spec.files.all { file ->
                val dest = fileFor(file)
                dest.isFile && dest.length() == file.expectedSizeBytes &&
                    sha256Hex(dest) == file.expectedSha256
            }
        ) {
            onProgress(spec.totalSizeBytes, spec.totalSizeBytes, "")
            return
        }

        var downloaded = if (part.isFile && part.length() == spec.archiveSizeBytes &&
            sha256Hex(part) == spec.archiveSha256
        ) spec.archiveSizeBytes else 0L
        var attempts = 0
        while (true) {
            if (downloaded == spec.archiveSizeBytes &&
                part.isFile && sha256Hex(part) == spec.archiveSha256
            ) break

            val resumeFrom =
                if (part.isFile && part.length() in 1 until spec.archiveSizeBytes) part.length() else 0L
            if (resumeFrom == 0L && part.exists()) part.delete()
            try {
                downloadUrlToFile(
                    url = spec.archiveUrl!!,
                    part = part,
                    resumeFrom = resumeFrom,
                    expectedSize = spec.archiveSizeBytes,
                    expectedSha256 = spec.archiveSha256!!,
                ) { written ->
                    downloaded = resumeFrom + written
                    onProgress(downloaded, spec.archiveSizeBytes, archiveName)
                }
                if (part.length() != spec.archiveSizeBytes) {
                    throw IllegalStateException("Archive has the wrong size.")
                }
                if (sha256Hex(part) != spec.archiveSha256) {
                    throw IllegalStateException("Archive SHA-256 mismatch.")
                }
                downloaded = spec.archiveSizeBytes
                if (archive.exists()) archive.delete()
                check(part.renameTo(archive)) { "Could not save the model archive." }
                break
            } catch (e: Exception) {
                attempts++
                if (attempts >= 2) {
                    throw IllegalStateException(
                        "Download of the Parakeet archive was interrupted or failed " +
                            "its integrity check. Tap Download again to resume/retry.",
                        e,
                    )
                }
                // Keep the .part for the next attempt.
            }
        }

        extractParakeetArchive(archive, spec, modelDir) { done, total, name ->
            onProgress(done, total, name)
        }
        archive.delete()
    }

    /** One HTTP download/resume attempt for an arbitrary URL. */
    private fun downloadUrlToFile(
        url: String,
        part: File,
        resumeFrom: Long,
        expectedSize: Long,
        expectedSha256: String,
        onBytes: (writtenInThisAttempt: Long) -> Unit,
    ) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "pixel-transcriber-android")
            setRequestProperty("Accept-Encoding", "identity")
            if (resumeFrom > 0) setRequestProperty("Range", "bytes=$resumeFrom-")
        }
        try {
            val code = connection.responseCode
            when {
                code == 206 && resumeFrom > 0 -> {
                    val contentRange = connection.getHeaderField("Content-Range")
                    val start = contentRange?.substringAfter("bytes ")?.substringBefore('-')?.toLongOrNull()
                    if (start != resumeFrom) {
                        part.delete()
                        throw IllegalStateException(
                            "Server did not resume at byte $resumeFrom (Content-Range: $contentRange)."
                        )
                    }
                    appendToFile(part, connection.inputStream, onBytes)
                }
                code in 200..299 -> {
                    if (resumeFrom > 0) part.delete()
                    FileOutputStream(part).use { out ->
                        connection.inputStream.use { input -> copyWithProgress(input, out, onBytes) }
                    }
                }
                else -> throw IllegalStateException("Download failed (HTTP $code). Check your connection and try again.")
            }
            if (part.length() != expectedSize) {
                throw IllegalStateException("Downloaded file has the wrong size (${part.length()}, expected $expectedSize).")
            }
            if (sha256Hex(part) != expectedSha256) {
                throw IllegalStateException("SHA-256 mismatch for the downloaded file.")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Extracts the required Parakeet files from the tar.bz2 and verifies each. */
    private fun extractParakeetArchive(
        archive: File,
        spec: ModelSpec.Model,
        targetDir: File,
        onProgress: (done: Long, total: Long, currentFile: String) -> Unit,
    ) {
        targetDir.mkdirs()
        val required = spec.files.associateBy { it.fileName }
        val done = mutableListOf<ModelSpec.ModelFile>()
        val buffer = ByteArray(64 * 1024)

        BZip2CompressorInputStream(archive.inputStream().buffered()).use { bz ->
            TarArchiveInputStream(bz).use { tar ->
                var entry = tar.nextTarEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val name = entry.name.substringAfterLast('/')
                        val file = required[name]
                        if (file != null) {
                            val dest = File(targetDir, name)
                            if (dest.isFile && dest.length() == file.expectedSizeBytes &&
                                sha256Hex(dest) == file.expectedSha256
                            ) {
                                done += file
                            } else {
                                val tmp = File(targetDir, name + ".tmp")
                                tmp.outputStream().use { out ->
                                    while (true) {
                                        val read = tar.read(buffer)
                                        if (read < 0) break
                                        out.write(buffer, 0, read)
                                    }
                                }
                                if (tmp.length() != file.expectedSizeBytes ||
                                    sha256Hex(tmp) != file.expectedSha256
                                ) {
                                    tmp.delete()
                                    throw IllegalStateException(
                                        "Extracted ${file.fileName} failed its size/SHA-256 check."
                                    )
                                }
                                if (dest.exists()) dest.delete()
                                check(tmp.renameTo(dest)) { "Could not move ${file.fileName} into place." }
                                done += file
                            }
                        }
                    }
                    entry = tar.nextTarEntry
                }
            }
        }

        val missing = spec.files.filter { it.fileName !in done.map { f -> f.fileName } }
        if (missing.isNotEmpty()) {
            throw IllegalStateException(
                "The Parakeet archive is missing required files: ${missing.joinToString { it.fileName }}"
            )
        }
        onProgress(spec.totalSizeBytes, spec.totalSizeBytes, "")
    }

    fun deleteModel() {
        modelDir.listFiles()?.forEach { it.delete() }
        modelDir.delete()
        // Remove any archived/partial Parakeet download so a retry starts clean.
        File(appContext.filesDir, "model-downloads").listFiles()?.forEach { it.delete() }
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