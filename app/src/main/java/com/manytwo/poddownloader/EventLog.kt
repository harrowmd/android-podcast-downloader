package com.manytwo.poddownloader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What has happened, for Statistics: downloads (size, time taken, automatic or by hand), failures,
 * deletions (by hand or by the clean-up) and checks. Kept in files/events.json, the last 5000.
 */
object EventLog {
    const val DOWNLOAD = "download"
    const val FAILED = "failed"
    const val DELETED = "deleted"
    const val CLEANUP = "cleanup"
    const val CHECK = "check"

    class Event(val t: Long, val type: String, val show: String, val title: String,
                val bytes: Long, val ms: Long, val auto: Boolean, val video: Boolean, val n: Int)

    private lateinit var file: File
    private val events = mutableListOf<Event>()

    @Synchronized
    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "events.json")
        runCatching {
            val a = JSONArray(file.readText())
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                events += Event(it.optLong("t"), it.optString("type"), it.optString("show"), it.optString("title"),
                    it.optLong("bytes"), it.optLong("ms"), it.optBoolean("auto"), it.optBoolean("video"), it.optInt("n"))
            }
        }
    }

    @Synchronized
    fun add(type: String, show: String = "", title: String = "", bytes: Long = 0, ms: Long = 0,
            auto: Boolean = false, video: Boolean = false, n: Int = 0) {
        if (!::file.isInitialized) return
        events += Event(System.currentTimeMillis(), type, show, title, bytes, ms, auto, video, n)
        if (events.size > 5000) events.subList(0, events.size - 5000).clear()
        val a = JSONArray()
        for (e in events) a.put(JSONObject().apply {
            put("t", e.t); put("type", e.type); put("show", e.show); put("title", e.title); put("bytes", e.bytes)
            put("ms", e.ms); put("auto", e.auto); put("video", e.video); put("n", e.n)
        })
        val tmp = File(file.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file)
    }

    @Synchronized fun all(): List<Event> = events.toList()
}
