package com.manytwo.poddownloader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** A subscribed podcast. */
class Show(
    val id: String,
    var feedUrl: String,
    var title: String,
    var author: String = "",
    var image: String = "",
    var description: String = "",
    var link: String = "",
    /** New episodes download by themselves (after the daily check). */
    var autoDownload: Boolean = true,
    /** How many automatic downloads to keep; older ones are deleted. */
    var keep: Int = 10,
    /** Date of the newest episode seen so far: anything newer is new. */
    var newestSeen: Long = 0,
    var lastChecked: Long = 0,
    var lastError: String? = null,
    var added: Long = System.currentTimeMillis(),
    /** Apple Podcasts ID, looked up when the podcast is first shared (0 = not known). */
    var appleId: Long = 0,
) {
    /** The folder name under Podcasts/. */
    val folder get() = safeName(title).ifEmpty { id }

    fun toJson() = JSONObject().apply {
        put("id", id); put("feedUrl", feedUrl); put("title", title); put("author", author); put("image", image)
        put("description", description); put("link", link); put("autoDownload", autoDownload); put("keep", keep)
        put("newestSeen", newestSeen); put("lastChecked", lastChecked); put("lastError", lastError ?: ""); put("added", added)
        put("appleId", appleId)
    }

    companion object {
        fun from(o: JSONObject) = Show(
            o.getString("id"), o.getString("feedUrl"), o.optString("title"), o.optString("author"), o.optString("image"),
            o.optString("description"), o.optString("link"), o.optBoolean("autoDownload", true), o.optInt("keep", 10),
            o.optLong("newestSeen"), o.optLong("lastChecked"), o.optString("lastError").ifEmpty { null }, o.optLong("added"),
            o.optLong("appleId"))
    }
}

/** One episode of a show, and what has happened to its download. */
class Episode(
    val id: String,
    var title: String,
    var date: Long,
    var url: String,
    var type: String,
    var length: Long,
    var duration: Int,
    var description: String,
    var link: String = "",
    var state: Int = NONE,
    /** MediaStore content URI and file path of the saved copy. */
    var uri: String? = null,
    var path: String? = null,
    var size: Long = 0,
    /** Downloaded by the daily check (so the clean-up may delete it), not by hand. */
    var auto: Boolean = false,
    /** Never deleted by the clean-up. */
    var pinned: Boolean = false,
    var isNew: Boolean = false,
    var error: String? = null,
    var queuedAt: Long = 0,
    var downloadedAt: Long = 0,
    /** The episode's own ID in the feed (<guid> or Atom <id>), as published: used for share links. */
    var guid: String = "",
) {
    val ext get() = extFor(url, type)
    val isVideo get() = type.startsWith("video/") || ext in VIDEO_EXT
    val onPhone get() = state == DONE

    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("date", date); put("url", url); put("type", type); put("length", length)
        put("duration", duration); put("description", description); put("link", link); put("state", state)
        put("uri", uri ?: ""); put("path", path ?: ""); put("size", size); put("auto", auto); put("pinned", pinned)
        put("isNew", isNew); put("error", error ?: ""); put("queuedAt", queuedAt); put("downloadedAt", downloadedAt)
        put("guid", guid)
    }

    companion object {
        const val NONE = 0
        const val QUEUED = 1
        const val DOWNLOADING = 2
        const val DONE = 3
        const val FAILED = 4
        val VIDEO_EXT = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp")

        fun from(o: JSONObject) = Episode(
            o.getString("id"), o.optString("title"), o.optLong("date"), o.optString("url"), o.optString("type"),
            o.optLong("length"), o.optInt("duration"), o.optString("description"), o.optString("link"), o.optInt("state"),
            o.optString("uri").ifEmpty { null }, o.optString("path").ifEmpty { null }, o.optLong("size"),
            o.optBoolean("auto"), o.optBoolean("pinned"), o.optBoolean("isNew"), o.optString("error").ifEmpty { null },
            o.optLong("queuedAt"), o.optLong("downloadedAt"), o.optString("guid"))
    }
}

/**
 * Shows and episodes, kept as JSON in the app's files: shows.json and episodes/<show id>.json.
 * All access goes through this object's lock; [changes] ticks whenever something changes, for the screens.
 */
object Store {
    private lateinit var dir: File
    private val shows = mutableListOf<Show>()
    private val episodes = HashMap<String, MutableList<Episode>>()
    val changes = MutableStateFlow(0L)

    @Synchronized
    fun init(context: Context) {
        if (::dir.isInitialized) return
        EventLog.init(context)
        dir = context.filesDir
        File(dir, "episodes").mkdirs()
        runCatching {
            val a = JSONArray(File(dir, "shows.json").readText())
            for (i in 0 until a.length()) shows += Show.from(a.getJSONObject(i))
        }
        // A download cut off when the app was stopped goes back in the queue.
        for (s in shows) {
            var fixed = false
            for (e in episodes(s.id)) if (e.state == Episode.DOWNLOADING) { e.state = Episode.QUEUED; fixed = true }
            if (fixed) saveEpisodes(s.id)
        }
    }

    fun bump() { changes.value = changes.value + 1 }

    @Synchronized fun shows(): List<Show> = shows.sortedBy { it.title.lowercase() }
    @Synchronized fun show(id: String): Show? = shows.firstOrNull { it.id == id }
    @Synchronized fun showByFeed(url: String): Show? = shows.firstOrNull { it.feedUrl == url }

    @Synchronized
    fun addShow(s: Show, eps: List<Episode>) {
        shows.removeAll { it.id == s.id }
        shows += s
        episodes[s.id] = eps.toMutableList()
        saveShows(); saveEpisodes(s.id)
    }

    @Synchronized
    fun removeShow(id: String) {
        shows.removeAll { it.id == id }
        episodes.remove(id)
        File(dir, "episodes/$id.json").delete()
        saveShows()
    }

    /** The show's episodes, newest first (the live list: change it only inside synchronized(Store)). */
    @Synchronized
    fun episodes(showId: String): MutableList<Episode> = episodes.getOrPut(showId) {
        runCatching {
            val a = JSONArray(File(dir, "episodes/$showId.json").readText())
            MutableList(a.length()) { Episode.from(a.getJSONObject(it)) }
        }.getOrDefault(mutableListOf())
    }

    @Synchronized
    fun setEpisodes(showId: String, list: List<Episode>) {
        episodes[showId] = list.sortedByDescending { it.date }.toMutableList()
        saveEpisodes(showId)
    }

    @Synchronized
    fun saveShows() {
        val a = JSONArray(); shows.forEach { a.put(it.toJson()) }
        write(File(dir, "shows.json"), a.toString())
        bump()
    }

    @Synchronized
    fun saveEpisodes(showId: String) {
        val a = JSONArray(); episodes(showId).forEach { a.put(it.toJson()) }
        write(File(dir, "episodes/$showId.json"), a.toString())
        bump()
    }

    /** The oldest queued episode, across all shows. */
    @Synchronized
    fun nextQueued(skip: Set<String> = emptySet()): Pair<Show, Episode>? =
        shows.flatMap { s -> episodes(s.id).filter { it.state == Episode.QUEUED && it.id !in skip }.map { s to it } }
            .minByOrNull { it.second.queuedAt }

    @Synchronized
    fun all(state: Int): List<Pair<Show, Episode>> =
        shows.flatMap { s -> episodes(s.id).filter { it.state == state }.map { s to it } }

    private fun write(f: File, text: String) {
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }
}

fun sha(s: String, n: Int = 12): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(n)

/** A name that is safe as a file or folder name on any phone storage (including FAT SD cards). */
fun safeName(s: String, max: Int = 100): String =
    s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').take(max).trim()

/** The file extension for an episode, from its URL (ignoring ?query) or else its MIME type. */
fun extFor(url: String, type: String): String {
    val path = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val e = path.substringAfterLast('.', "").lowercase()
    if (e.length in 2..4 && e.all { it.isLetterOrDigit() }) return e
    return when (type.lowercase()) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a", "audio/aac" -> "m4a"
        "audio/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "video/mp4" -> "mp4"
        "video/quicktime" -> "mov"
        "video/x-m4v" -> "m4v"
        "video/webm" -> "webm"
        else -> if (type.startsWith("video/")) "mp4" else "mp3"
    }
}
