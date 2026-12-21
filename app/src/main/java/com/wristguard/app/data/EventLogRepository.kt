package com.wristguard.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class EventLogRepository(private val context: Context) {
    private val file = File(context.filesDir, "event_logs.json")
    private val idGen = AtomicLong(System.currentTimeMillis())
    private val _logs = MutableStateFlow<List<EventLogEntry>>(emptyList())
    val logs: StateFlow<List<EventLogEntry>> = _logs.asStateFlow()

    init {
        loadFromDisk()
    }

    fun add(category: LogCategory, title: String, detail: String = "") {
        val entry = EventLogEntry(
            id = idGen.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            category = category,
            title = title,
            detail = detail
        )
        synchronized(this) {
            val updated = (listOf(entry) + _logs.value).take(MAX_LOGS)
            _logs.value = updated
            saveToDisk(updated)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(this@EventLogRepository) {
            _logs.value = emptyList()
            runCatching { file.delete() }
        }
    }

    private fun loadFromDisk() {
        runCatching {
            if (!file.exists()) return
            val arr = JSONArray(file.readText())
            val list = mutableListOf<EventLogEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val cat = runCatching {
                    LogCategory.valueOf(obj.optString("category", LogCategory.SYSTEM.name))
                }.getOrDefault(LogCategory.SYSTEM)
                list.add(
                    EventLogEntry(
                        id = obj.optLong("id", i.toLong()),
                        timestampMs = obj.optLong("timestampMs", 0L),
                        category = cat,
                        title = obj.optString("title", ""),
                        detail = obj.optString("detail", "")
                    )
                )
            }
            _logs.value = list
        }
    }

    private fun saveToDisk(entries: List<EventLogEntry>) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("timestampMs", e.timestampMs)
                        put("category", e.category.name)
                        put("title", e.title)
                        put("detail", e.detail)
                    }
                )
            }
            file.writeText(arr.toString())
        }
    }

    companion object {
        private const val MAX_LOGS = 200
    }
}
