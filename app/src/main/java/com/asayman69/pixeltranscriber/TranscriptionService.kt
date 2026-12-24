package com.asayman69.pixeltranscriber

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Foreground transcription service.
 *
 * - Starts a persistent notification with the file name and segment
 *   progress, plus a Cancel action.
 * - Loads the Whisper recognizer lazily, only when speech segments are
 *   about to be decoded (not for extraction/silence, and not at service
 *   start). One recognizer per job via [ModelHolder], released in finally
 *   on finish, cancel, failure or service destruction.
 * - Writes the job state/transcript to app storage (JobStore) and posts a
 *   completion notification. The result is also visible when the app is
 *   reopened.
 * - Cancel is checked between 30 s segments (and after extraction); the
 *   current segment's native decode cannot be preempted, but the job stops
 *   promptly after it and releases everything. Completed segments are kept
 *   and marked partial.
 */
class TranscriptionService : Service() {
    companion object {
        const val ACTION_START = "com.asayman69.pixeltranscriber.action.START_TRANSCRIPTION"
        const val ACTION_CANCEL = "com.asayman69.pixeltranscriber.action.CANCEL_TRANSCRIPTION"
        const val EXTRA_JOB_ID = "job_id"
        const val EXTRA_INPUT_PATH = "input_path"
        const val EXTRA_INPUT_NAME = "input_name"
        const val EXTRA_MODEL_ID = "model_id"
        const val EXTRA_LANGUAGE = "language"
        const val NOTIFICATION_ID = ServiceSupport.NOTIFICATION_TRANSCRIPTION

        /** Job id this service instance is processing (in-process view). */
        @Volatile
        var activeJobIdInProcess: String? = null

        fun start(
            context: Context,
            jobId: String,
            inputPath: String,
            inputName: String,
            modelId: String,
            language: String,
        ) {
            val intent = Intent(context, TranscriptionService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_JOB_ID, jobId)
                .putExtra(EXTRA_INPUT_PATH, inputPath)
                .putExtra(EXTRA_INPUT_NAME, inputName)
                .putExtra(EXTRA_MODEL_ID, modelId)
                .putExtra(EXTRA_LANGUAGE, language)
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context, jobId: String) {
            val intent = Intent(context, TranscriptionService::class.java)
                .setAction(ACTION_CANCEL)
                .putExtra(ServiceSupport.EXTRA_ID, jobId)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: JobStore
    private var jobId: String? = null
    private var activeJobId: String? = null
    private var cancelRequested = false
    private var activeHolder: ModelHolder<OfflineRecognizer>? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        store = JobStore(this)
        ServiceSupport.ensureChannels(this)
        JobRepository.attach(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_CANCEL -> {
                // startForegroundService requires a startForeground call quickly.
                ServiceSupport.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    ServiceSupport.transcriptionProgress(
                        this, "Transcription", "Canceling…", -1, -1, cancelId = null
                    ),
                )
                val id = intent.getStringExtra(ServiceSupport.EXTRA_ID) ?: jobId
                if (id == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                jobId = id
                val current = JobRepository.get(id) ?: store.load(id)
                if (current == null || current.status != JobStatus.RUNNING) {
                    activeJobIdInProcess = null
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (activeJobId == id && scope.isActive) {
                    cancelRequested = true
                    ServiceSupport.post(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.transcriptionProgress(
                            this, current.inputName, "Canceling…", -1, -1, cancelId = null
                        ),
                    )
                } else {
                    // No live job in this process: mark it canceled with any
                    // text already produced and stop.
                    val partial = current.resultText.orEmpty()
                    val path = store.writeTranscript(id, partial, partial = partial.isNotEmpty())
                    updateJob(id) {
                        it.copyWith(
                            status = JobStatus.CANCELED,
                            phase = JobPhase.FINISHING,
                            resultPath = path,
                            resultText = partial,
                            partial = partial.isNotEmpty(),
                        )
                    }
                    ServiceSupport.transcriptionDone(
                        this, "Transcription canceled",
                        if (partial.isNotEmpty()) "Partial transcript kept." else "No transcript was produced.",
                    )
                    stopSelf()
                }
                START_STICKY
            }

            ACTION_START -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: return START_NOT_STICKY
                val inputPath = intent.getStringExtra(EXTRA_INPUT_PATH) ?: return START_NOT_STICKY
                val inputName = intent.getStringExtra(EXTRA_INPUT_NAME) ?: "audio"
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID) ?: return START_NOT_STICKY
                val language = intent.getStringExtra(EXTRA_LANGUAGE) ?: ""

                if (!JobCoordinator.acquire("transcription", id)) {
                    ServiceSupport.startForegroundCompat(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.busy(
                            this, "Another download or transcription is already running."
                        )
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                jobId = id
                activeJobId = id
                activeJobIdInProcess = id
                cancelRequested = false
                ensureJob(id, inputName, inputPath, modelId, language)
                ServiceSupport.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    ServiceSupport.transcriptionProgress(
                        this, inputName, "Starting…", -1, -1, cancelId = id
                    ),
                )
                acquireWakeLock()
                scope.launch { runJob(id, inputPath, inputName, modelId, language) }
                START_STICKY
            }

            else -> {
                // START_STICKY after process death: resume the latest RUNNING job.
                val running = JobRepository.running()
                if (running == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!JobCoordinator.acquire("transcription", running.id)) {
                    ServiceSupport.startForegroundCompat(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.busy(
                            this, "Another download or transcription is already running."
                        )
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                jobId = running.id
                activeJobId = running.id
                activeJobIdInProcess = running.id
                cancelRequested = false
                ensureJob(running.id, running.inputName, running.inputPath, running.modelId, running.language)
                ServiceSupport.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    ServiceSupport.transcriptionProgress(
                        this, running.inputName, "Resuming…", -1, -1, cancelId = running.id
                    ),
                )
                acquireWakeLock()
                scope.launch { runJob(running.id, running.inputPath, running.inputName, running.modelId, running.language) }
                START_STICKY
            }
        }
    }

    private suspend fun runJob(
        id: String,
        inputPath: String,
        inputName: String,
        modelId: String,
        languageCode: String,
    ) {
        var holder: ModelHolder<OfflineRecognizer>? = null
        val heartbeat = scope.launch {
            while (true) {
                delay(5_000)
                // Keep the record fresh so the UI can tell a live job
                // from a stale RUNNING left behind by a killed process.
                updateJob(id) { it.copyWith() }
            }
        }
        try {
            val spec = ModelSpec.fromId(modelId)
            if (spec == null) {
                failJob(id, "Unknown model: $modelId")
                return
            }
            val jobDir = File(File(filesDir, "jobs"), id).apply { mkdirs() }
            val wav = File(jobDir, "audio.wav")

            updateJob(id) { it.copyWith(phase = JobPhase.EXTRACTING) }
            ServiceSupport.post(
                this,
                NOTIFICATION_ID,
                ServiceSupport.transcriptionProgress(this, inputName, "Extracting audio…", -1, -1, cancelId = id),
            )
            withContext(Dispatchers.IO) {
                if (wav.exists()) wav.delete()
                AudioExtractor.extract(File(inputPath), wav) { fraction ->
                    if (!cancelRequested) {
                        ServiceSupport.post(
                            this@TranscriptionService,
                            NOTIFICATION_ID,
                            ServiceSupport.transcriptionProgress(
                                this@TranscriptionService,
                                inputName,
                                "Extracting audio… ${((fraction ?: 0f) * 100).toInt()}%",
                                -1, -1, cancelId = id,
                            ),
                        )
                    }
                }
            }
            if (cancelRequested) {
                finishCanceled(id, "")
                return
            }

            val manager = ModelManager(this, spec)
            if (!manager.verifyIntegrity()) {
                failJob(id, "The speech model files failed their SHA-256 check. Delete the model and download it again.")
                return
            }

            val language =
                TranscriptionLanguage.entries.firstOrNull { it.whisperCode == languageCode }
                    ?: TranscriptionLanguage.AUTO

            holder = ModelHolder<OfflineRecognizer> { it.release() }
            activeHolder = holder
            updateJob(id) { it.copyWith(phase = JobPhase.LOADING_MODEL) }
            ServiceSupport.post(
                this,
                NOTIFICATION_ID,
                ServiceSupport.transcriptionProgress(this, inputName, "Loading model…", -1, -1, cancelId = id),
            )

            val outcome = withContext(Dispatchers.Default) {
                Transcriber(this@TranscriptionService, spec, holder).transcribeWavResult(
                    wavFile = wav,
                    language = language,
                    verifyIntegrity = false,
                    isCancelled = { cancelRequested },
                    onProgress = { segment, total ->
                        updateJob(id) {
                            it.copyWith(
                                phase = JobPhase.TRANSCRIBING,
                                processedSegments = segment,
                                totalSegments = total,
                            )
                        }
                        ServiceSupport.post(
                            this@TranscriptionService,
                            NOTIFICATION_ID,
                            ServiceSupport.transcriptionProgress(
                                this@TranscriptionService,
                                inputName,
                                "Transcribing… segment $segment of $total",
                                segment,
                                total,
                                cancelId = id,
                            ),
                        )
                    },
                )
            }

            if (outcome.canceled || cancelRequested) {
                finishCanceled(id, outcome.text)
            } else {
                val path = store.writeTranscript(id, outcome.text, partial = false)
                updateJob(id) {
                    it.copyWith(
                        status = JobStatus.FINISHED,
                        phase = JobPhase.FINISHING,
                        resultPath = path,
                        resultText = outcome.text,
                        partial = false,
                        error = null,
                    )
                }
                ServiceSupport.transcriptionDone(
                    this,
                    "Transcription complete",
                    if (outcome.text.isNotEmpty()) "Tap to view the transcript." else "No speech was detected.",
                )
            }
        } catch (e: CancellationException) {
            if (cancelRequested) {
                val current = JobRepository.get(id)
                val partial = current?.resultText.orEmpty()
                if (current?.status == JobStatus.RUNNING) {
                    val path = store.writeTranscript(id, partial, partial = partial.isNotEmpty())
                    updateJob(id) {
                        it.copyWith(
                            status = JobStatus.CANCELED,
                            phase = JobPhase.FINISHING,
                            resultPath = path,
                            resultText = partial,
                            partial = partial.isNotEmpty(),
                        )
                    }
                    ServiceSupport.transcriptionDone(
                        this, "Transcription canceled",
                        if (partial.isNotEmpty()) "Partial transcript kept." else "No transcript was produced.",
                    )
                }
            } else {
                throw e
            }
        } catch (e: Exception) {
            if (cancelRequested) {
                val current = JobRepository.get(id)
                val partial = current?.resultText.orEmpty()
                if (current?.status == JobStatus.RUNNING) {
                    val path = store.writeTranscript(id, partial, partial = partial.isNotEmpty())
                    updateJob(id) {
                        it.copyWith(
                            status = JobStatus.CANCELED,
                            phase = JobPhase.FINISHING,
                            resultPath = path,
                            resultText = partial,
                            partial = partial.isNotEmpty(),
                        )
                    }
                    ServiceSupport.transcriptionDone(
                        this, "Transcription canceled",
                        if (partial.isNotEmpty()) "Partial transcript kept." else "No transcript was produced.",
                    )
                }
            } else {
                failJob(id, e.message ?: "Transcription failed.")
            }
        } finally {
            activeHolder = null
            holder?.release()
            heartbeat.cancel()
            JobCoordinator.release("transcription", id)
            activeJobIdInProcess = null
            releaseWakeLock()
            activeJobId = null
            stopSelf()
        }
    }

    private fun finishCanceled(id: String, partialText: String) {
        val hasPartial = partialText.isNotEmpty()
        val path = store.writeTranscript(id, partialText, partial = hasPartial)
        updateJob(id) {
            it.copyWith(
                status = JobStatus.CANCELED,
                phase = JobPhase.FINISHING,
                resultPath = path,
                resultText = partialText,
                partial = hasPartial,
                error = null,
            )
        }
        ServiceSupport.transcriptionDone(
            this,
            "Transcription canceled",
            if (hasPartial) "Partial transcript kept. Open the app to view it." else "No transcript was produced.",
        )
    }

    private fun failJob(id: String, message: String) {
        updateJob(id) {
            it.copyWith(
                status = JobStatus.FAILED,
                phase = JobPhase.FINISHING,
                resultText = null,
                partial = false,
                error = message,
            )
        }
        ServiceSupport.transcriptionDone(this, "Transcription failed", message)
    }

    private fun updateJob(id: String, transform: (JobRecord) -> JobRecord) {
        val current = JobRepository.get(id) ?: store.load(id) ?: return
        JobRepository.upsert(transform(current))
    }

    private fun ensureJob(
        id: String,
        inputName: String,
        inputPath: String,
        modelId: String,
        language: String,
    ) {
        if (JobRepository.get(id) != null) return
        val now = System.currentTimeMillis()
        JobRepository.upsert(
            JobRecord(
                id = id,
                inputName = inputName,
                inputPath = inputPath,
                modelId = modelId,
                language = language,
                status = JobStatus.RUNNING,
                phase = JobPhase.EXTRACTING,
                createdAt = now,
                updatedAt = now,
            )
        )
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(PowerManager::class.java) ?: return
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pixel-transcriber:transcription")
            .apply { acquire(10 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        wakeLock?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        cancelRequested = true
        activeJobIdInProcess = null
        activeHolder?.release()
        activeHolder = null
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}