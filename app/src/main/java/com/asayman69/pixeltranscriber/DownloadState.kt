package com.asayman69.pixeltranscriber

/**
 * Persisted progress for the single detached model download. Pure Kotlin
 * (no Android types) so the progress math can be unit-tested; the
 * SharedPreferences persistence lives in [DownloadRepository].
 */
data class DownloadState(
    val modelId: String,
    val downloaded: Long,
    val total: Long,
    val currentFile: String,
    val running: Boolean,
    val error: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val fraction: Float
        get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
}