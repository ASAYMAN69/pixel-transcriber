package com.asayman69.pixeltranscriber

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    TranscriberScreen()
                }
            }
        }
    }
}

private data class PickedFile(
    val file: File,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val durationMs: Long?,
)

private fun formatDurationMs(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranscriberScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var modelInstalled by remember { mutableStateOf(false) }
    var modelSizeText by remember { mutableStateOf("") }
    var isDownloadingModel by remember { mutableStateOf(false) }
    var modelDownloadFraction by remember { mutableStateOf(0f) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    var pickedFile by remember { mutableStateOf<PickedFile?>(null) }
    var language by remember { mutableStateOf(TranscriptionLanguage.AUTO) }

    var isWorking by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var progressFraction by remember { mutableStateOf<Float?>(null) }
    var resultText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun refreshModelStatus() {
        val manager = ModelManager(context)
        modelInstalled = manager.isInstalled()
        modelSizeText = if (modelInstalled) {
            ModelSpec.formatSize(manager.installedSizeBytes()) + " on this device"
        } else {
            ""
        }
    }

    LaunchedEffect(Unit) { refreshModelStatus() }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null && resultText.isNotEmpty()) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(resultText.toByteArray(Charsets.UTF_8))
                        } ?: throw IllegalStateException("Could not open the chosen file for writing.")
                    }
                    errorText = null
                } catch (e: Exception) {
                    errorText = "Could not save the transcript: ${e.message}"
                }
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                errorText = null
                isWorking = true
                progressText = "Copying file into the app…"
                progressFraction = null
                try {
                    val picked = withContext(Dispatchers.IO) {
                        copyPickedFile(context, uri)
                    }
                    pickedFile = picked
                    resultText = ""
                    progressText = ""
                } catch (e: Exception) {
                    errorText = e.message ?: "Could not open that file."
                } finally {
                    isWorking = false
                    progressFraction = null
                }
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Pixel Transcriber") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // ---- Model card ------------------------------------------------
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Speech model",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "${ModelSpec.MODEL_NAME} · " +
                            ModelSpec.formatSize(ModelSpec.TOTAL_SIZE_BYTES) +
                            " · downloaded in-app, not bundled"
                    )
                    if (modelInstalled) {
                        Text("Downloaded ✓ $modelSizeText")
                        OutlinedButton(
                            onClick = { showDeleteConfirm = true },
                            enabled = !isDownloadingModel && !isWorking,
                            modifier = Modifier.padding(top = 8.dp)
                        ) { Text("Delete model") }
                    } else {
                        Text("Not downloaded yet. Transcription is blocked until it is.")
                        if (isDownloadingModel) {
                            LinearProgressIndicator(
                                progress = { modelDownloadFraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                            )
                            Text(
                                "Downloading… " +
                                    (modelDownloadFraction * 100).toInt() + "%"
                            )
                        } else {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isDownloadingModel = true
                                        errorText = null
                                        try {
                                            withContext(Dispatchers.IO) {
                                                ModelManager(context).download { done, total ->
                                                    modelDownloadFraction =
                                                        if (total > 0) {
                                                            done.toFloat() / total.toFloat()
                                                        } else {
                                                            0f
                                                        }
                                                }
                                            }
                                            refreshModelStatus()
                                        } catch (e: Exception) {
                                            errorText =
                                                "Model download failed: ${e.message}"
                                        } finally {
                                            isDownloadingModel = false
                                        }
                                    }
                                },
                                modifier = Modifier.padding(top = 8.dp)
                            ) { Text("Download model") }
                        }
                    }
                }
            }

            // ---- File card -------------------------------------------------
            Card(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Audio / video file", style = MaterialTheme.typography.titleMedium)
                    val picked = pickedFile
                    if (picked == null) {
                        Text("No file chosen yet.")
                    } else {
                        Text(picked.displayName)
                        val details = listOfNotNull(
                            picked.mimeType,
                            picked.sizeBytes?.let { ModelSpec.formatSize(it) },
                            picked.durationMs?.let { formatDurationMs(it) }
                        ).joinToString(" · ")
                        if (details.isNotEmpty()) Text(details)
                    }
                    Row(modifier = Modifier.padding(top = 8.dp)) {
                        Button(
                            onClick = {
                                pickLauncher.launch(arrayOf("audio/*", "video/*"))
                            },
                            enabled = !isWorking && !isDownloadingModel
                        ) { Text("Pick audio/video") }
                        if (picked != null) {
                            TextButton(
                                onClick = {
                                    pickedFile = null
                                    resultText = ""
                                    errorText = null
                                },
                                enabled = !isWorking
                            ) { Text("Clear / New") }
                        }
                    }
                }
            }

            // ---- Language --------------------------------------------------
            Text(
                "Language",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 16.dp)
            )
            Row(modifier = Modifier.selectableGroup()) {
                TranscriptionLanguage.entries.forEach { option ->
                    FilterChip(
                        selected = language == option,
                        onClick = { language = option },
                        label = { Text(option.displayName) },
                        modifier = Modifier.padding(end = 8.dp),
                        enabled = !isWorking
                    )
                }
            }
            Text("Auto-detect works for mixed Hindi + English audio.")

            // ---- Transcribe ------------------------------------------------
            Button(
                onClick = {
                    val source = pickedFile ?: return@Button
                    scope.launch {
                        isWorking = true
                        errorText = null
                        resultText = ""
                        try {
                            val wav = File(context.cacheDir, "extracted.wav")
                            progressText = "Extracting audio (16 kHz mono)…"
                            progressFraction = null
                            withContext(Dispatchers.IO) {
                                if (wav.exists()) wav.delete()
                                AudioExtractor.extract(source.file, wav) { fraction ->
                                    progressFraction = fraction
                                }
                            }
                            progressText = "Transcribing on-device…"
                            progressFraction = null
                            val text = withContext(Dispatchers.Default) {
                                Transcriber(context).transcribeWav(
                                    wavFile = wav,
                                    language = language
                                ) { segment, count ->
                                    progressText =
                                        "Transcribing… segment $segment of $count"
                                    progressFraction =
                                        segment.toFloat() / count.toFloat()
                                }
                            }
                            resultText = text.ifBlank {
                                "(No speech was detected in this file.)"
                            }
                            progressText = ""
                        } catch (e: Exception) {
                            errorText = e.message ?: "Transcription failed."
                        } finally {
                            isWorking = false
                            progressFraction = null
                        }
                    }
                },
                enabled = pickedFile != null && modelInstalled &&
                    !isWorking && !isDownloadingModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
            ) {
                Text(
                    when {
                        isWorking -> "Working…"
                        !modelInstalled -> "Transcribe (download model first)"
                        pickedFile == null -> "Transcribe (pick a file first)"
                        else -> "Transcribe"
                    }
                )
            }

            if (isWorking) {
                val fraction = progressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
                if (progressText.isNotEmpty()) Text(progressText)
            }

            errorText?.let { message ->
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            // ---- Result ----------------------------------------------------
            if (resultText.isNotEmpty()) {
                Text(
                    "Transcript",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 16.dp)
                )
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Text(
                        resultText,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                Row(modifier = Modifier.padding(top = 8.dp)) {
                    Button(
                        onClick = {
                            clipboard.setText(AnnotatedString(resultText))
                        }
                    ) { Text("Copy") }
                    OutlinedButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, resultText)
                            }
                            context.startActivity(
                                Intent.createChooser(send, "Share transcript")
                            )
                        },
                        modifier = Modifier.padding(start = 8.dp)
                    ) { Text("Share") }
                    OutlinedButton(
                        onClick = { saveLauncher.launch("transcript.txt") },
                        modifier = Modifier.padding(start = 8.dp)
                    ) { Text("Save .txt") }
                }
            }

            Text(
                "On-device only: your file never leaves the phone. " +
                    "Supported formats are whatever Android's media " +
                    "codecs on this device can decode. arm64-v8a only " +
                    "(Pixel 8 / Tensor G3).",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete speech model?") },
            text = {
                Text(
                    "This frees ${ModelSpec.formatSize(ModelSpec.TOTAL_SIZE_BYTES)} " +
                        "of storage. You can download the model again any time."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                ModelManager(context).deleteModel()
                            }
                            refreshModelStatus()
                        }
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Copies the SAF-picked file into app cache immediately, so transcription
 * still works even if the picker permission is later lost.
 */
private fun copyPickedFile(context: android.content.Context, uri: Uri): PickedFile {
    var displayName = "picked-file"
    var sizeBytes: Long? = null
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0) {
                displayName = cursor.getString(nameIndex) ?: displayName
            }
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                sizeBytes = cursor.getLong(sizeIndex)
            }
        }
    }
    val mimeType = context.contentResolver.getType(uri)

    val pickedDir = File(context.cacheDir, "picked")
    pickedDir.mkdirs()
    val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dest = File(pickedDir, "${System.currentTimeMillis()}_$safeName")
    context.contentResolver.openInputStream(uri)?.use { input ->
        dest.outputStream().use { output -> input.copyTo(output) }
    } ?: throw IllegalStateException("Could not open the chosen file.")

    if (sizeBytes == null) sizeBytes = dest.length()

    val durationMs = try {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, uri)
        val parsed = retriever.extractMetadata(
            MediaMetadataRetriever.METADATA_KEY_DURATION
        )?.toLongOrNull()
        retriever.release()
        parsed
    } catch (_: Exception) {
        null
    }

    return PickedFile(dest, displayName, mimeType, sizeBytes, durationMs)
}
