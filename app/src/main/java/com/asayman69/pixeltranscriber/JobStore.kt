package com.asayman69.pixeltranscriber

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Persists transcription jobs as JSON under filesDir/jobs/<id>/job.json and
 * transcripts under filesDir/transcripts/<id>.txt (or .partial.txt).
 *
 * The record keeps the input file path, model, language, status/phase,
 * progress and the result text/file so the UI can show running/finished/
 * canceled jobs after the app is closed and reopened.
 */
class JobStore(context: Context) {
    private val root = File(File(context.filesDir, "jobs"), "records")
    private val transcripts = File(context.filesDir, "transcripts")

    init {
        root.mkdirs()
        transcripts.mkdirs()
    }

    fun save(record: JobRecord) {
        val dir = File(root, record.id)
        dir.mkdirs()
        val json = JSONObject()
        json.put("id", record.id)
        json.put("inputName", record.inputName)
        json.put("inputPath", record.inputPath)
        json.put("modelId", record.modelId)
        json.put("language", record.language)
        json.put("status", record.status.name)
        json.put("phase", record.phase.name)
        json.put("createdAt", record.createdAt)
        json.put("updatedAt", record.updatedAt)
        json.put("totalSegments", record.totalSegments ?: -1)
        json.put("processedSegments", record.processedSegments)
        json.put("resultPath", record.resultPath ?: "")
        json.put("partial", record.partial)
        json.put("error", record.error ?: "")
        dir.resolve("job.json").writeText(json.toString(2))
    }

    fun load(id: String): JobRecord? = parse(File(File(root, id), "job.json"))

    fun all(): List<JobRecord> {
        val dirs = root.listFiles()?.filter { it.isDirectory && File(it, "job.json").isFile }
            ?: emptyList()
        return dirs.mapNotNull { parse(File(it, "job.json")) }
            .sortedByDescending { it.updatedAt }
            .take(50)
    }

    fun latest(): JobRecord? = all().firstOrNull()

    /** Writes the transcript/partial and returns its absolute path. */
    fun writeTranscript(id: String, text: String, partial: Boolean): String {
        transcripts.mkdirs()
        val file = File(transcripts, "$id${if (partial) ".partial.txt" else ".txt"}")
        file.writeText(text)
        return file.absolutePath
    }

    private fun parse(file: File): JobRecord? {
        if (!file.isFile) return null
        return try {
            val json = JSONObject(file.readText())
            val resultPath = if (json.isNull("resultPath")) null else json.getString("resultPath")
            val text = resultPath?.let { path ->
                File(path).takeIf { it.isFile }?.readText()
            }
            JobRecord(
                id = json.getString("id"),
                inputName = json.getString("inputName"),
                inputPath = json.getString("inputPath"),
                modelId = json.getString("modelId"),
                language = json.getString("language"),
                status = JobStatus.valueOf(json.getString("status")),
                phase = JobPhase.valueOf(json.getString("phase")),
                createdAt = json.getLong("createdAt"),
                updatedAt = json.getLong("updatedAt"),
                totalSegments = if (json.optInt("totalSegments", -1) < 0) null else json.getInt("totalSegments"),
                processedSegments = json.getInt("processedSegments"),
                resultPath = json.optString("resultPath", "").ifEmpty { null },
                resultText = text,
                partial = json.optBoolean("partial"),
                error = json.optString("error", "").ifEmpty { null },
            )
        } catch (_: Exception) {
            null
        }
    }
}