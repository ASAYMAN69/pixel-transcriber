package com.asayman69.pixeltranscriber

enum class JobStatus { RUNNING, FINISHED, CANCELED, FAILED }

enum class JobPhase { EXTRACTING, LOADING_MODEL, TRANSCRIBING, FINISHING }

/**
 * Result of one transcription attempt. [text] contains the segments that
 * completed before a cancel (empty if none); [canceled] distinguishes a
 * cancel/interrupt from a normal finish. The service writes this to app
 * storage and the UI labels a non-empty canceled result as partial.
 */
data class TranscriptionOutcome(
    val text: String,
    val canceled: Boolean,
) {
    val partial: Boolean get() = canceled && text.isNotEmpty()
}

/**
 * Persisted transcription job. Pure Kotlin (no Android types) so the state
 * machine/progress can be unit-tested. [JobStore] serializes this to JSON
 * under filesDir/jobs/<id>/job.json; transcripts are also written to
 * filesDir/transcripts/<id>.txt (or .partial.txt).
 */
data class JobRecord(
    val id: String,
    val inputName: String,
    val inputPath: String,
    val modelId: String,
    val language: String,
    val status: JobStatus,
    val phase: JobPhase,
    val createdAt: Long,
    val updatedAt: Long,
    val totalSegments: Int? = null,
    val processedSegments: Int = 0,
    val resultText: String? = null,
    val resultPath: String? = null,
    val partial: Boolean = false,
    val error: String? = null,
) {
    val progressFraction: Float
        get() = if (totalSegments != null && totalSegments > 0) {
            (processedSegments.toFloat() / totalSegments).coerceIn(0f, 1f)
        } else {
            0f
        }

    val isRunning: Boolean get() = status == JobStatus.RUNNING

    fun copyWith(
        status: JobStatus = this.status,
        phase: JobPhase = this.phase,
        processedSegments: Int = this.processedSegments,
        totalSegments: Int? = this.totalSegments,
        resultText: String? = this.resultText,
        resultPath: String? = this.resultPath,
        partial: Boolean = this.partial,
        error: String? = this.error,
        updatedAt: Long = System.currentTimeMillis(),
    ): JobRecord = copy(
        status = status,
        phase = phase,
        processedSegments = processedSegments,
        totalSegments = totalSegments,
        resultText = resultText,
        resultPath = resultPath,
        partial = partial,
        error = error,
        updatedAt = updatedAt,
    )
}