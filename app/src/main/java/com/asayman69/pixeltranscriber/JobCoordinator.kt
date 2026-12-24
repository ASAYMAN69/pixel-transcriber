package com.asayman69.pixeltranscriber

/**
 * Guards the "one heavy job at a time" rule (download XOR transcription)
 * within the app process. If the process is killed the in-process guard is
 * lost, but the persisted job record/state remains; the services use
 * START_STICKY/state to resume, and the UI shows persisted job state.
 */
object JobCoordinator {
    private val lock = Any()
    private var active: String? = null

    val busy: Boolean get() = synchronized(lock) { active != null }

    fun acquire(kind: String, id: String): Boolean = synchronized(lock) {
        if (active != null) false else {
            active = "$kind:$id"
            true
        }
    }

    fun release(kind: String, id: String) {
        synchronized(lock) {
            if (active == "$kind:$id") active = null
        }
    }
}