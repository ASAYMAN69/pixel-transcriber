package com.asayman69.pixeltranscriber

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground model-download service.
 *
 * Keeps downloading when the activity/UI is closed, posts progress in a
 * notification, persists the progress (and leaves the .part file in place)
 * so the next attempt can resume/verify with the existing SHA-256 logic.
 * A system restart (START_STICKY) or a "Resume/Continue" tap resumes from
 * the .part file. The download is single-job with transcription.
 */
class DownloadService : Service() {
    companion object {
        const val ACTION_START = "com.asayman69.pixeltranscriber.action.START_DOWNLOAD"
        const val EXTRA_MODEL_ID = "model_id"
        const val NOTIFICATION_ID = ServiceSupport.NOTIFICATION_DOWNLOAD

        fun start(context: Context, modelId: String) {
            val intent = Intent(context, DownloadService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MODEL_ID, modelId)
            ContextCompat.startForegroundService(context, intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeModelId: String? = null
    private var running = false

    override fun onCreate() {
        super.onCreate()
        ServiceSupport.ensureChannels(this)
        DownloadRepository.attach(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getStringExtra(EXTRA_MODEL_ID) ?: return START_NOT_STICKY
                // Same download already running in this service instance: no-op.
                if (activeModelId == id && running) {
                    val spec = ModelSpec.fromId(id)
                    val existing = DownloadRepository.state.value?.takeIf { it.modelId == id }
                    ServiceSupport.post(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.downloadProgress(
                            this,
                            spec?.displayName ?: id,
                            "Download in progress…",
                            existing?.downloaded ?: 0L,
                            existing?.total ?: spec?.totalSizeBytes ?: 0L,
                        ),
                    )
                    return START_STICKY
                }
                if (!JobCoordinator.acquire("download", id)) {
                    ServiceSupport.startForegroundCompat(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.busy(this, "A transcription or another download is already running.")
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                activeModelId = id
                running = true
                val spec = ModelSpec.fromId(id)
                val existing = DownloadRepository.state.value?.takeIf { it.modelId == id }
                val total = existing?.total ?: spec?.totalSizeBytes ?: 0L
                ServiceSupport.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    ServiceSupport.downloadProgress(
                        this,
                        spec?.displayName ?: id,
                        "Starting download…",
                        existing?.downloaded ?: 0L,
                        total,
                    ),
                )
                scope.launch { runDownload(id) }
                return START_STICKY
            }

            else -> {
                // START_STICKY after process death: resume the latest running download.
                val runningState = DownloadRepository.state.value?.takeIf { it.running }
                if (runningState == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val id = runningState.modelId
                if (!JobCoordinator.acquire("download", id)) {
                    ServiceSupport.startForegroundCompat(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.busy(this, "A transcription or another download is already running.")
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                activeModelId = id
                running = true
                val spec = ModelSpec.fromId(id)
                ServiceSupport.startForegroundCompat(
                    this,
                    NOTIFICATION_ID,
                    ServiceSupport.downloadProgress(
                        this,
                        spec?.displayName ?: id,
                        "Resuming download…",
                        runningState.downloaded,
                        runningState.total,
                    ),
                )
                scope.launch { runDownload(id) }
                return START_STICKY
            }
        }
    }

    private suspend fun runDownload(id: String) {
        val spec = ModelSpec.fromId(id)
        if (spec == null) {
            DownloadRepository.update(DownloadState(id, 0, 0, "", false, "Unknown model: $id"))
            ServiceSupport.downloadError(this, id, "Unknown model")
            stopSelf()
            return
        }
        val manager = ModelManager(this, spec)
        var lastUiUpdate = 0L
        var lastDownloaded = 0L
        var lastTotal = spec.totalSizeBytes
        try {
            DownloadRepository.update(DownloadState(id, 0, spec.totalSizeBytes, "", true, null))
            ServiceSupport.post(
                this,
                NOTIFICATION_ID,
                ServiceSupport.downloadProgress(this, spec.displayName, "Starting download…", 0, spec.totalSizeBytes),
            )
            manager.download { done, total, fileName ->
                lastDownloaded = done
                lastTotal = total
                val now = System.currentTimeMillis()
                if (now - lastUiUpdate >= 500 || done >= total) {
                    lastUiUpdate = now
                    DownloadRepository.update(
                        DownloadState(id, done, total, fileName, true, null)
                    )
                    val text = if (fileName.isEmpty()) {
                        "${ModelSpec.formatSize(done)} / ${ModelSpec.formatSize(total)}"
                    } else {
                        "${ModelSpec.formatSize(done)} / ${ModelSpec.formatSize(total)} · $fileName"
                    }
                    ServiceSupport.post(
                        this,
                        NOTIFICATION_ID,
                        ServiceSupport.downloadProgress(
                            this, spec.displayName, text, done, total
                        ),
                    )
                }
            }
            DownloadRepository.update(
                DownloadState(id, spec.totalSizeBytes, spec.totalSizeBytes, "", false, null)
            )
            ServiceSupport.downloadDone(this, spec.displayName)
        } catch (e: Exception) {
            DownloadRepository.update(
                DownloadState(
                    id,
                    lastDownloaded,
                    lastTotal,
                    "",
                    false,
                    e.message ?: "Download failed",
                )
            )
            ServiceSupport.downloadError(this, spec.displayName, e.message ?: "Download failed")
        } finally {
            running = false
            activeModelId = null
            JobCoordinator.release("download", id)
            stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        activeModelId = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}