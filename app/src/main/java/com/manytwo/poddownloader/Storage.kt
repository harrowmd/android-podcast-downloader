package com.manytwo.poddownloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pod", Context.MODE_PRIVATE)

    /** MediaStore volume to save into: "external_primary" (phone) or an SD card's volume name. */
    var volume: String
        get() = sp.getString("volume", MediaStore.VOLUME_EXTERNAL_PRIMARY)!!
        set(v) = sp.edit().putString("volume", v).apply()
    /** Automatic checks and downloads only on Wi-Fi (or another unmetered network). */
    var wifiOnly: Boolean
        get() = sp.getBoolean("wifiOnly", true)
        set(v) = sp.edit().putBoolean("wifiOnly", v).apply()
    /** Check subscribed shows for new episodes once a day. */
    var dailyCheck: Boolean
        get() = sp.getBoolean("dailyCheck", true)
        set(v) = sp.edit().putBoolean("dailyCheck", v).apply()
    /** "Keep the latest N" for newly added shows. */
    var keepDefault: Int
        get() = sp.getInt("keepDefault", 10)
        set(v) = sp.edit().putInt("keepDefault", v).apply()
    var lastCheck: Long
        get() = sp.getLong("lastCheck", 0)
        set(v) = sp.edit().putLong("lastCheck", v).apply()
    var askedNotify: Boolean
        get() = sp.getBoolean("askedNotify", false)
        set(v) = sp.edit().putBoolean("askedNotify", v).apply()
}

/**
 * Where episodes are saved: public Podcasts/<Show>/ folders, written through MediaStore so every
 * player (Nextcloud Player included) finds them, on the phone or an SD card.
 */
object Storage {
    class Volume(val name: String, val label: String, val root: File, val appDir: File) {
        val free get() = runCatching { StatFs(root.path).availableBytes }.getOrDefault(0)
        val total get() = runCatching { StatFs(root.path).totalBytes }.getOrDefault(0)
    }

    /** Phone storage first, then SD cards (only those mounted now). */
    fun volumes(context: Context): List<Volume> {
        val sm = context.getSystemService(StorageManager::class.java)
        return context.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
            val sv = sm.getStorageVolume(dir) ?: return@mapNotNull null
            val name = if (sv.isPrimary) MediaStore.VOLUME_EXTERNAL_PRIMARY else sv.uuid?.lowercase() ?: return@mapNotNull null
            val root = File(dir.path.substringBefore("/Android/"))
            val label = if (sv.isPrimary) "Phone storage" else "SD card (${sv.getDescription(context)})"
            Volume(name, label, root, dir)
        }
    }

    /** The chosen volume, or the phone if that SD card isn't there now. */
    fun current(context: Context): Volume {
        val all = volumes(context)
        return all.firstOrNull { it.name == Prefs(context).volume } ?: all.first()
    }

    /** Where unfinished downloads wait (on the same storage, so a big file never needs room twice elsewhere). */
    fun partialDir(context: Context): File = File(current(context).appDir, "partial").apply { mkdirs() }

    class Saved(val uri: Uri, val path: String?, val size: Long)

    /** Moves a finished download into Podcasts/<folder>/<name> on the chosen storage. */
    fun save(context: Context, temp: File, folder: String, name: String, video: Boolean): Saved {
        val vol = current(context)
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (video) "video/mp4" else "audio/mpeg"
        val cr = context.contentResolver
        val collection = if (video) MediaStore.Video.Media.getContentUri(vol.name) else MediaStore.Audio.Media.getContentUri(vol.name)
        fun insert(relPath: String): Uri? = runCatching {
            cr.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (!video) put(MediaStore.Audio.Media.IS_PODCAST, 1)
            })
        }.getOrNull()
        // Android may refuse videos outside Movies/DCIM: then they go to Movies/Podcasts/<Show>/.
        val uri = insert("Podcasts/$folder/")
            ?: (if (video) insert("Movies/Podcasts/$folder/") else null)
            ?: throw java.io.IOException("Android refused to create the file")
        try {
            cr.openOutputStream(uri)!!.use { out -> temp.inputStream().use { it.copyTo(out, 256 * 1024) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
        val size = temp.length()
        temp.delete()
        return Saved(uri, pathOf(context, uri), size)
    }

    fun pathOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    /** False if the file is gone (deleted in a file manager, SD card removed). */
    fun exists(e: Episode): Boolean {
        val p = e.path ?: return true
        val f = File(p)
        // A missing SD card: don't call the file gone, it may come back.
        val root = p.split('/').take(4).joinToString("/")
        if (p.startsWith("/storage/") && !p.startsWith("/storage/emulated/") && !File(root).exists()) return true
        return f.exists()
    }

    /**
     * Deletes a saved episode. Returns false if Android wants the user to confirm (a file this app
     * didn't create, e.g. after reinstalling): then the screen asks with [deleteRequest].
     */
    fun delete(context: Context, e: Episode): Boolean {
        val u = e.uri?.let(Uri::parse) ?: return true
        return try {
            context.contentResolver.delete(u, null, null)
            true
        } catch (x: SecurityException) {
            if (Build.VERSION.SDK_INT < 30) e.path?.let { File(it).delete() } ?: false else false
        }
    }

    fun deleteRequest(context: Context, eps: List<Episode>) =
        if (Build.VERSION.SDK_INT >= 30) MediaStore.createDeleteRequest(context.contentResolver, eps.mapNotNull { it.uri?.let(Uri::parse) })
        else null
}

fun formatSize(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.0f MB".format(b / 1e6)
    b >= 1_000 -> "%.0f KB".format(b / 1e3)
    b > 0 -> "$b B"
    else -> ""
}

fun formatDuration(s: Int): String = when {
    s <= 0 -> ""
    s >= 3600 -> "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else -> "%d:%02d".format(s / 60, s % 60)
}

fun ago(t: Long): String {
    if (t <= 0) return "never"
    val m = (System.currentTimeMillis() - t) / 60000
    return when {
        m < 1 -> "just now"
        m < 60 -> "${m} min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        m < 60L * 1440 -> "${m / 1440} days ago"
        m < 730L * 1440 -> "${m / (30L * 1440)} months ago"
        else -> "${m / (365L * 1440)} years ago"
    }
}
