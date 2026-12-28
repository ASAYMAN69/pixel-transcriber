package com.asayman69.pixeltranscriber

import android.util.Log

/**
 * Logcat diagnostics for the Bengali/empty-transcript investigation.
 *
 * Two per-job summary lines are always logged (language code, model, segment
 * count, result length) so the plumbing can be verified in any build.
 * Per-segment ranges/previews are enabled in debug builds and in release
 * builds assembled with `-PbengaliDiagnostics`; that keeps normal release
 * logs quiet while giving a way to capture the detailed evidence.
 */
object Diagnostics {
    const val TAG = "PixelTranscriber"

    val enabled: Boolean
        get() = BuildConfig.DEBUG || BuildConfig.BENGALI_DIAGNOSTICS

    fun jobStart(
        modelId: String,
        language: TranscriptionLanguage,
        segments: Int,
        audioSamples: Int? = null,
    ) {
        val extra = audioSamples?.let { " audioSamples=$it" } ?: ""
        Log.d(
            TAG,
            "job start: model=$modelId " +
                "language=${language.displayName}(code='${language.whisperCode}') " +
                "segments=$segments$extra",
        )
    }

    fun segment(index: Int, total: Int, range: IntRange, text: String) {
        if (!enabled) return
        val duration = (range.last - range.first) / AudioSegmenter.SAMPLE_RATE.toFloat()
        Log.d(
            TAG,
            "segment ${index + 1}/$total range=${range.first}-${range.last} " +
                "(${duration}s) textLen=${text.length} empty=${text.isEmpty()} " +
                "preview=\"${preview(text)}\"",
        )
    }

    fun jobDone(
        modelId: String,
        language: TranscriptionLanguage,
        segments: Int,
        emptySegments: Int,
        text: String,
        canceled: Boolean,
    ) {
        Log.d(
            TAG,
            "job done: model=$modelId " +
                "language=${language.displayName}(code='${language.whisperCode}') " +
                "segments=$segments emptySegments=$emptySegments " +
                "textChars=${text.length} canceled=$canceled " +
                "preview=\"${preview(text)}\"",
        )
        if (text.isEmpty() && !canceled) {
            Log.w(
                TAG,
                "job produced EMPTY text: every non-canceled segment decoded " +
                    "to empty (model=$modelId, language='${language.whisperCode}'). " +
                    "Rerun with -PbengaliDiagnostics to see per-segment ranges/previews.",
            )
        }
    }

    fun serviceJob(
        jobId: String,
        languageCode: String,
        language: TranscriptionLanguage,
        modelId: String,
    ) {
        if (!enabled) return
        Log.d(
            TAG,
            "service job=$jobId languageCode='$languageCode' " +
                "resolved=${language.displayName}(code='${language.whisperCode}') " +
                "model=$modelId",
        )
    }

    private fun preview(text: String, max: Int = 120): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ')
        return if (flat.length <= max) flat else flat.take(max) + "…"
    }
}