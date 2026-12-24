package com.asayman69.pixeltranscriber

import android.content.Context
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory view of persisted jobs. The services and the UI run in the same
 * process, so they share this StateFlow; after a process death the UI calls
 * [attach] again and the list is reloaded from [JobStore].
 *
 * This holds only job metadata/text (not the native recognizer); the model
 * is owned by the per-job [ModelHolder] and released when the job ends.
 */
object JobRepository {
    private val _jobs = kotlinx.coroutines.flow.MutableStateFlow<List<JobRecord>>(emptyList())
    val jobs = _jobs.asStateFlow()

    private var store: JobStore? = null

    fun attach(context: Context) {
        if (store != null) return
        val created = JobStore(context)
        store = created
        _jobs.value = created.all()
    }

    fun upsert(record: JobRecord) {
        val current = store ?: return
        current.save(record)
        val updated = _jobs.value.map { if (it.id == record.id) record else it }
        val list = if (updated.any { it.id == record.id }) updated else updated + record
        _jobs.value = list.sortedByDescending { it.updatedAt }.take(50)
    }

    fun get(id: String): JobRecord? = _jobs.value.firstOrNull { it.id == id }

    fun all(): List<JobRecord> = _jobs.value

    fun latest(): JobRecord? = _jobs.value.firstOrNull()

    fun running(): JobRecord? = _jobs.value.firstOrNull { it.status == JobStatus.RUNNING }
}