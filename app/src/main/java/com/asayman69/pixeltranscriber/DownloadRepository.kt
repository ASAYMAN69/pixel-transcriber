package com.asayman69.pixeltranscriber

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object DownloadRepository {
    private val _state = MutableStateFlow<DownloadState?>(null)
    val state: StateFlow<DownloadState?> = _state.asStateFlow()

    private var prefs: SharedPreferences? = null

    fun attach(context: Context) {
        if (prefs != null) return
        val shared = context.getSharedPreferences("download_state", Context.MODE_PRIVATE)
        prefs = shared
        _state.value = load(shared)
    }

    fun update(state: DownloadState) {
        val shared = prefs ?: return
        val editor = shared.edit()
        editor.putString("modelId", state.modelId)
        editor.putLong("downloaded", state.downloaded)
        editor.putLong("total", state.total)
        editor.putString("currentFile", state.currentFile)
        editor.putBoolean("running", state.running)
        editor.putString("error", state.error)
        editor.putLong("updatedAt", state.updatedAt)
        editor.apply()
        _state.value = state
    }

    fun clear() {
        prefs?.edit()?.clear()?.apply()
        _state.value = null
    }

    private fun load(shared: SharedPreferences): DownloadState? {
        if (!shared.contains("modelId")) return null
        val modelId = shared.getString("modelId", "") ?: return null
        if (modelId.isEmpty()) return null
        return DownloadState(
            modelId = modelId,
            downloaded = shared.getLong("downloaded", 0L),
            total = shared.getLong("total", 0L),
            currentFile = shared.getString("currentFile", "") ?: "",
            running = shared.getBoolean("running", false),
            error = shared.getString("error", null),
            updatedAt = shared.getLong("updatedAt", 0L),
        )
    }
}