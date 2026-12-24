package com.asayman69.pixeltranscriber

/**
 * Holds one optional native resource (for the Whisper app, an
 * [com.k2fsa.sherpa.onnx.OfflineRecognizer]) and creates it lazily on first
 * use, so the model is never loaded at app start or while idle.
 *
 * This is intentionally NOT a global singleton: each transcription job owns
 * a holder (or passes one in) and releases it in a finally block. Releasing
 * on finish, cancel, interruption and activity-finish-while-idle is what
 * keeps native VRAM/RAM from being held indefinitely. There is no resident
 * cache and therefore no idle timeout required; if a caller keeps a holder
 * alive, it should release it after its own idle window.
 */
class ModelHolder<T>(
    private val releaseResource: (T) -> Unit,
) {
    private val lock = Any()
    private var value: T? = null

    val isLoaded: Boolean get() = synchronized(lock) { value != null }

    /** Returns the cached instance, creating it on the first call. */
    fun getOrCreate(create: () -> T): T = synchronized(lock) {
        value ?: create().also { value = it }
    }

    /** Releases the resource and forgets it. Safe to call more than once. */
    fun release() {
        val current = synchronized(lock) {
            val v = value
            value = null
            v
        } ?: return
        releaseResource(current)
    }
}