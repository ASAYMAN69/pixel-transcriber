package com.asayman69.pixeltranscriber

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val PREFS_NAME = "pixel_transcriber_settings"
private const val KEY_SELECTED_MODEL = "selected_model_id"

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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TranscriberScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val prefs = remember {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    var selectedModelId by remember {
        mutableStateOf(prefs.getString(KEY_SELECTED_MODEL, null) ?: ModelSpec.DEFAULT.id)
    }
    val selectedSpec = ModelSpec.fromId(selectedModelId) ?: ModelSpec.DEFAULT

    var modelCorrupt by remember(selectedSpec) { mutableStateOf(false) }
    var isDownloadingModel by remember { mutableStateOf(false) }
    var modelDownloadFraction by remember { mutableStateOf(0f) }
    var modelDownloadText by remember { mutableStateOf("") }
    var pendingDownload by remember { mutableStateOf<ModelSpec.Model?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }

    var pickedFile by remember { mutableStateOf<PickedFile?>(null) }
    var language by remember { mutableStateOf(TranscriptionLanguage.AUTO) }

    var isWorking by remember { mutableStateOf(false) }
    var isPreparing by remember { mutableStateOf(false) }
    var staleJob by remember { mutableStateOf<JobRecord?>(null) }
    var progressText by remember { mutableStateOf("") }
    var progressFraction by remember { mutableStateOf<Float?>(null) }
    var resultText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeJobId by remember { mutableStateOf<String?>(null) }
    var jobStatusLabel by remember { mutableStateOf("") }
    var notificationsGranted by remember { mutableStateOf<Boolean?>(null) }

    val selectedManager = remember(selectedSpec) { ModelManager(context, selectedSpec) }
    val selectedInstalled = selectedManager.isInstalled()
    val freeSpaceBytes = remember(selectedSpec, refreshKey) {
        selectedManager.availableFreeSpaceBytes()
    }

    LaunchedEffect(selectedSpec) {
        modelCorrupt = false
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notificationsGranted = granted }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            notificationsGranted = true
        }
    }

    // Jobs run in TranscriptionService; this only mirrors persisted state so
    // the UI (and a returned app) shows progress/results.
    LaunchedEffect(Unit) {
        JobRepository.attach(context)
        JobRepository.jobs.collect { jobs ->
            val newest = jobs.firstOrNull()
            val running = jobs.firstOrNull { it.status == JobStatus.RUNNING }
            activeJobId = running?.id
            isWorking = running != null
            staleJob = if (running != null &&
                TranscriptionService.activeJobIdInProcess != running.id &&
                System.currentTimeMillis() - running.updatedAt > 15_000L
            ) running else null
            progressFraction = running?.takeIf { it.totalSegments != null }?.progressFraction
            progressText = when {
                running == null -> ""
                running.phase == JobPhase.EXTRACTING -> "Extracting audio…"
                running.phase == JobPhase.LOADING_MODEL -> "Loading model…"
                else ->
                    "Transcribing… segment ${running.processedSegments} of ${running.totalSegments ?: "?"}"
            }
            when (newest?.status) {
                JobStatus.FINISHED -> {
                    resultText = newest.resultText ?: ""
                    jobStatusLabel = if (newest.partial) "Partial (canceled)" else "Finished"
                    errorText = null
                }
                JobStatus.CANCELED -> {
                    resultText = newest.resultText ?: ""
                    jobStatusLabel = if (newest.partial) "Partial (canceled)" else "Canceled"
                    errorText = null
                }
                JobStatus.FAILED -> {
                    resultText = ""
                    jobStatusLabel = "Failed"
                    errorText = newest.error ?: "Transcription failed."
                    modelCorrupt = newest.error?.contains("SHA-256", ignoreCase = true) == true ||
                        newest.error?.contains("integrity", ignoreCase = true) == true
                }
                JobStatus.RUNNING -> {
                    resultText = ""
                    jobStatusLabel = "Running in background"
                }
                null -> {
                    resultText = ""
                    jobStatusLabel = ""
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        DownloadRepository.attach(context)
        DownloadRepository.state.collect { state ->
            isDownloadingModel = state?.running == true
            modelDownloadFraction = state?.fraction ?: 0f
            modelDownloadText = if (state == null) {
                ""
            } else {
                buildString {
                    append(ModelSpec.formatSize(state.downloaded))
                    append(" / ")
                    append(ModelSpec.formatSize(state.total))
                    if (state.currentFile.isNotEmpty()) {
                        append(" · ")
                        append(state.currentFile)
                    }
                    state.error?.let {
                        append(" — ")
                        append(it)
                    }
                }
            }
        }
    }

    fun selectModel(spec: ModelSpec.Model) {
        selectedModelId = spec.id
        prefs.edit().putString(KEY_SELECTED_MODEL, spec.id).apply()
        modelDownloadFraction = 0f
        modelDownloadText = ""
    }

    fun downloadSelected(spec: ModelSpec.Model) {
        // The actual download runs in DownloadService (survives app/screen
        // close); the UI observes DownloadRepository for progress.
        DownloadService.start(context, spec.id)
    }

    fun startTranscription(
        source: PickedFile,
        spec: ModelSpec.Model,
        lang: TranscriptionLanguage,
    ) {
        scope.launch {
            errorText = null
            modelCorrupt = false
            val started = withContext(Dispatchers.IO) {
                if (JobRepository.running() != null ||
                    DownloadRepository.state.value?.running == true
                ) {
                    null
                } else {
                    val id = UUID.randomUUID().toString()
                    val jobDir = File(File(context.filesDir, "jobs"), id).apply { mkdirs() }
                    val input = File(jobDir, "input.bin")
                    source.file.inputStream().use { input.outputStream().use { out -> it.copyTo(out) } }
                    val now = System.currentTimeMillis()
                    JobRepository.upsert(
                        JobRecord(
                            id = id,
                            inputName = source.displayName,
                            inputPath = input.absolutePath,
                            modelId = spec.id,
                            language = lang.whisperCode,
                            status = JobStatus.RUNNING,
                            phase = JobPhase.EXTRACTING,
                            createdAt = now,
                            updatedAt = now,
                        )
                    )
                    id to input.absolutePath
                }
            }
            if (started == null) {
                errorText = "Another download or transcription is already running."
            } else {
                TranscriptionService.start(
                    context = context,
                    jobId = started.first,
                    inputPath = started.second,
                    inputName = source.displayName,
                    modelId = spec.id,
                    language = lang.whisperCode,
                )
            }
        }
    }

    fun restartJob(job: JobRecord) {
        scope.launch {
            errorText = null
            if (JobRepository.running() != null ||
                DownloadRepository.state.value?.running == true
            ) {
                errorText = "Another job is already running."
                return@launch
            }
            staleJob = null
            TranscriptionService.start(
                context = context,
                jobId = job.id,
                inputPath = job.inputPath,
                inputName = job.inputName,
                modelId = job.modelId,
                language = job.language,
            )
        }
    }

    fun deleteSelected() {
        scope.launch {
            if (JobRepository.running() != null || DownloadRepository.state.value?.running == true) {
                errorText = "Cannot delete while a job or download is running."
                return@launch
            }
            val manager = ModelManager(context, selectedSpec)
            val freed = manager.installedSizeBytes()
            withContext(Dispatchers.IO) { manager.deleteModel() }
            refreshKey++
            modelCorrupt = false
            errorText = if (freed > 0) {
                "Model deleted (freed ${ModelSpec.formatSize(freed)})."
            } else {
                "Model files were already gone."
            }
        }
    }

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
                isPreparing = true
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
                    isPreparing = false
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
            // ---- Model card -----------------------------------------------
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
                        "Pick a model. It is downloaded in-app, SHA-256 verified, " +
                            "and never bundled in the APK.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp)
                    )

                    ModelSpec.ALL.forEach { spec ->
                        val installed = ModelManager(context, spec).isInstalled()
                        val selected = spec.id == selectedModelId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    enabled = !isDownloadingModel && !isWorking && !isPreparing
                                ) { selectModel(spec) }
                                .padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { selectModel(spec) },
                                enabled = !isDownloadingModel && !isWorking && !isPreparing
                            )
                            Column(
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        spec.displayName,
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    if (spec.isDefault) {
                                        Text(
                                            "  default",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Text(
                                    buildString {
                                        append(ModelSpec.formatSize(spec.totalSizeBytes))
                                        append(" · ")
                                        append(if (installed) "Downloaded" else "Not downloaded")
                                        if (installed) {
                                            append(
                                                " (" +
                                                    ModelSpec.formatSize(
                                                        ModelManager(context, spec)
                                                            .installedSizeBytes()
                                                    ) +
                                                    " on this device)"
                                            )
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    spec.description,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    // Selected model actions / storage used.
                    Text(
                        if (selectedInstalled) {
                            if (modelCorrupt) {
                                "⚠ Downloaded, but the SHA-256 check failed. " +
                                    "Re-download to fix it."
                            } else {
                                "Downloaded ✓ ${ModelSpec.formatSize(selectedManager.installedSizeBytes())} on this device"
                            }
                        } else {
                            "Not downloaded yet. Transcription is blocked until it is."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                    Text(
                        "Free storage: " +
                            if (freeSpaceBytes >= 0) {
                                ModelSpec.formatSize(freeSpaceBytes)
                            } else {
                                "unknown"
                            },
                        style = MaterialTheme.typography.bodySmall
                    )

                    when {
                        isDownloadingModel -> {
                            LinearProgressIndicator(
                                progress = { modelDownloadFraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp)
                            )
                            Text(
                                "Downloading… $modelDownloadText " +
                                    "(${(modelDownloadFraction * 100).toInt()}%)",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }

                        selectedInstalled && modelCorrupt -> {
                            Button(
                                onClick = { pendingDownload = selectedSpec },
                                enabled = !isWorking && !isPreparing,
                                modifier = Modifier.padding(top = 8.dp)
                            ) { Text("Download again") }
                            OutlinedButton(
                                onClick = { showDeleteConfirm = true },
                                enabled = !isWorking && !isPreparing,
                                modifier = Modifier.padding(top = 8.dp)
                            ) { Text("Delete model") }
                        }

                        selectedInstalled -> {
                            OutlinedButton(
                                onClick = { showDeleteConfirm = true },
                                enabled = !isWorking && !isPreparing,
                                modifier = Modifier.padding(top = 8.dp)
                            ) { Text("Delete model") }
                        }

                        else -> {
                            Button(
                                onClick = { pendingDownload = selectedSpec },
                                enabled = !isWorking && !isPreparing,
                                modifier = Modifier.padding(top = 8.dp)
                            ) {
                                Text(
                                    "Download ${ModelSpec.formatSize(selectedSpec.totalSizeBytes)}"
                                )
                            }
                        }
                    }
                }
            }

            // ---- Interrupted job ---------------------------------------------------
            val stale = staleJob
            if (stale != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Previous job interrupted",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            "“${stale.inputName}” was still running when the app " +
                                "stopped. Restart it to transcribe the file again.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        Button(
                            onClick = { restartJob(stale) },
                            modifier = Modifier.padding(top = 8.dp)
                        ) { Text("Restart job") }
                    }
                }
            }

            // ---- File card --------------------------------------------------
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
                            enabled = !isWorking && !isPreparing && !isDownloadingModel
                        ) { Text("Pick audio/video") }
                        if (picked != null) {
                            TextButton(
                                onClick = {
                                    pickedFile = null
                                    resultText = ""
                                    errorText = null
                                },
                                enabled = !isWorking && !isPreparing
                            ) { Text("Clear / New") }
                        }
                    }
                }
            }

            // ---- Language ---------------------------------------------------
            Text(
                "Language",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 16.dp)
            )
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TranscriptionLanguage.entries.forEach { option ->
                    FilterChip(
                        selected = language == option,
                        onClick = { language = option },
                        label = { Text(option.displayName) },
                        enabled = !isWorking && !isPreparing
                    )
                }
            }
            Text(
                "Auto-detect works for mixed Hindi, English and Bengali audio.",
                style = MaterialTheme.typography.bodySmall
            )

            // ---- Transcribe --------------------------------------------------
            Button(
                onClick = {
                    val source = pickedFile ?: return@Button
                    startTranscription(source, selectedSpec, language)
                },
                enabled = pickedFile != null && selectedInstalled &&
                    !isWorking && !isPreparing && !isDownloadingModel,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
            ) {
                Text(
                    when {
                        isWorking -> "Working…"
                        !selectedInstalled -> "Transcribe (download model first)"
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

            if (activeJobId != null) {
                OutlinedButton(
                    onClick = { activeJobId?.let { TranscriptionService.cancel(context, it) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) { Text("Cancel job") }
            }
            if (jobStatusLabel.isNotEmpty()) {
                Text(
                    jobStatusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            if (notificationsGranted == false && Build.VERSION.SDK_INT >= 33) {
                Text(
                    "Notifications are off, so background jobs won't post a " +
                        "notification. Progress and results are still visible " +
                        "in this app.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // ---- Result ------------------------------------------------------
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
                    "(Pixel 8 / Tensor G3). " +
                    "Decoding: sherpa-onnx Whisper uses greedy search " +
                    "(its backend does not expose beam search or temperature); " +
                    "VAD-segmented 30-second windows keep output clean.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }

    pendingDownload?.let { spec ->
        val total = spec.totalSizeBytes
        val free = ModelManager(context, spec).availableFreeSpaceBytes()
        val enough = free < 0 || free >= total
        AlertDialog(
            onDismissRequest = { pendingDownload = null },
            title = { Text("Download ${spec.displayName}?") },
            text = {
                Column {
                    Text("Size: ${ModelSpec.formatSize(total)}")
                    Text(
                        "Free storage now: " +
                            if (free >= 0) ModelSpec.formatSize(free) else "unknown"
                    )
                    Text(
                        if (enough) {
                            "Stored in app-private storage. Transcription is blocked " +
                                "until the download finishes."
                        } else {
                            "Warning: not enough free space. You need about " +
                                "${ModelSpec.formatSize(total)}; free at least that much first."
                        }
                    )
                    Text(
                        spec.description,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDownload = null
                        downloadSelected(spec)
                    },
                    enabled = enough
                ) { Text("Download") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDownload = null }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete speech model?") },
            text = {
                Text(
                    "This frees ${ModelSpec.formatSize(selectedSpec.totalSizeBytes)} " +
                        "of storage. You can download the model again any time."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        deleteSelected()
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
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