package com.manytwo.poddownloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Subscribing, checking feeds, the download queue and the clean-up. */
object Podcasts {
    /** Bytes done / total of downloads running now, by episode id. */
    val progress = ConcurrentHashMap<String, Pair<Long, Long>>()
    /** Episodes the user cancelled while they were downloading. */
    val cancelled: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Adds a show from a feed already read. Queues its newest episode if [queueNewest]. */
    fun subscribe(context: Context, f: FeedResult, autoDownload: Boolean = true, queueNewest: Boolean = autoDownload): Show {
        Store.init(context)
        Store.showByFeed(f.url)?.let { return it }
        val s = Show(sha(f.url), f.url, f.title, f.author, f.image, f.description, f.link,
            autoDownload = autoDownload, keep = Prefs(context).keepDefault,
            newestSeen = f.episodes.maxOfOrNull { it.date } ?: 0, lastChecked = System.currentTimeMillis())
        val eps = f.episodes
        if (queueNewest) eps.firstOrNull()?.let { queueEp(it, auto = true) }
        Store.addShow(s, eps)
        kick(context)
        return s
    }

    /**
     * Reads a show's feed again: adds new episodes and (if the show downloads automatically) queues them,
     * as automatic downloads that the clean-up may delete later.
     */
    /** Why a feed has nothing to download, or null if it has episodes. */
    fun noMediaText(f: FeedResult): String? =
        if (f.episodes.isEmpty() && f.noMedia > 0) "its ${f.noMedia} posts have no audio or video files (pictures only) – " +
            "this isn't a podcast feed. Search for the podcast itself." else null

    fun refresh(context: Context, s: Show): Int {
        val f = try { Feed.fetch(s.feedUrl) } catch (e: Exception) {
            synchronized(Store) { s.lastError = e.message ?: e.toString(); s.lastChecked = System.currentTimeMillis(); Store.saveShows() }
            return 0
        }
        var fresh = 0
        synchronized(Store) {
            val old = Store.episodes(s.id).associateBy { it.id }
            val merged = f.episodes.map { n ->
                old[n.id]?.also { o ->
                    // Keep the download state; take the feed's current text and address.
                    o.title = n.title; o.date = if (n.date > 0) n.date else o.date; o.description = n.description
                    o.duration = if (n.duration > 0) n.duration else o.duration; o.link = n.link
                    if (n.guid.isNotEmpty()) o.guid = n.guid
                    if (!o.onPhone) { o.url = n.url; o.type = n.type; o.length = n.length }
                } ?: n.also { if (it.date > s.newestSeen) { it.isNew = true; fresh++ } }
            }.toMutableList()
            // Downloaded episodes that dropped out of the feed stay listed (failed ones, e.g. a post's picture, go).
            val ids = merged.map { it.id }.toSet()
            merged += old.values.filter { it.id !in ids && it.onPhone }
            // Episodes deleted outside the app.
            for (e in merged) if (e.onPhone && !Storage.exists(e)) { e.state = Episode.NONE; e.uri = null; e.path = null }
            if (s.autoDownload) {
                merged.filter { it.isNew && it.state == Episode.NONE && it.date > s.newestSeen }
                    .sortedByDescending { it.date }.take(s.keep.coerceAtLeast(1))
                    .forEach { queueEp(it, auto = true) }
            }
            s.newestSeen = maxOf(s.newestSeen, merged.maxOfOrNull { it.date } ?: 0)
            if (f.url != s.feedUrl) s.feedUrl = f.url
            if (f.image.isNotEmpty()) s.image = f.image
            if (f.author.isNotEmpty()) s.author = f.author
            if (f.description.isNotEmpty()) s.description = f.description
            s.lastChecked = System.currentTimeMillis()
            s.lastError = noMediaText(f)
            Store.setEpisodes(s.id, merged)
            Store.saveShows()
        }
        return fresh
    }

    /** Checks every show; returns how many new episodes were found. */
    fun refreshAll(context: Context): Int {
        Store.init(context)
        val n = Store.shows().sumOf { refresh(context, it) }
        Prefs(context).lastCheck = System.currentTimeMillis()
        EventLog.add(EventLog.CHECK, n = n)
        kick(context)
        return n
    }

    private fun queueEp(e: Episode, auto: Boolean) {
        e.state = Episode.QUEUED
        e.auto = auto
        e.error = null
        e.queuedAt = System.currentTimeMillis()
    }

    /** Queues an episode chosen by hand (the clean-up never deletes those). */
    fun download(context: Context, s: Show, e: Episode) {
        synchronized(Store) {
            if (e.state == Episode.QUEUED || e.state == Episode.DOWNLOADING || e.onPhone) return
            queueEp(e, auto = false)
            Store.saveEpisodes(s.id)
        }
        kick(context)
    }

    fun cancel(context: Context, s: Show, e: Episode) {
        synchronized(Store) {
            if (e.state == Episode.DOWNLOADING) cancelled += e.id
            if (e.state == Episode.QUEUED || e.state == Episode.DOWNLOADING || e.state == Episode.FAILED) {
                e.state = Episode.NONE; e.error = null
            }
            Store.saveEpisodes(s.id)
        }
        File(Storage.partialDir(context), "${e.id}.part").delete()
    }

    /** Deletes the saved file. False: Android wants the user to confirm (see Storage.deleteRequest). */
    fun deleteFile(context: Context, s: Show, e: Episode): Boolean {
        if (!Storage.delete(context, e)) return false
        forget(s, e)
        return true
    }

    /** Marks an episode as not on the phone (after its file was deleted). */
    fun forget(s: Show, e: Episode) = synchronized(Store) {
        EventLog.add(EventLog.DELETED, s.title, e.title, e.size, auto = e.auto, video = e.isVideo)
        e.state = Episode.NONE; e.uri = null; e.path = null; e.size = 0; e.pinned = false
        Store.saveEpisodes(s.id)
    }

    /** Keeps the newest [Show.keep] automatic downloads of each show; deletes older ones unless pinned. */
    fun cleanUp(context: Context) {
        for (s in Store.shows()) synchronized(Store) {
            val autos = Store.episodes(s.id).filter { it.onPhone && it.auto && !it.pinned }.sortedByDescending { it.date }
            var changed = false
            for (e in autos.drop(s.keep.coerceAtLeast(1))) {
                if (Storage.delete(context, e)) {
                    EventLog.add(EventLog.CLEANUP, s.title, e.title, e.size, auto = true, video = e.isVideo)
                    e.state = Episode.NONE; e.uri = null; e.path = null; e.size = 0; changed = true
                }
            }
            if (changed) Store.saveEpisodes(s.id)
        }
    }

    /** Space used by a show's saved episodes. */
    fun used(s: Show): Long = synchronized(Store) { Store.episodes(s.id).filter { it.onPhone }.sumOf { it.size } }

    /** Starts (or continues) the download queue. */
    fun kick(context: Context) {
        if (Store.nextQueued() == null) return
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("downloads", ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    /** Automatic downloads waiting for Wi-Fi: try again once an unmetered network is there. */
    fun kickOnWifi(context: Context) {
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("downloads-wifi", ExistingWorkPolicy.REPLACE, req)
    }

    /** Hours of the day the automatic check runs (about: Android may hold it back a little to save battery). */
    val CHECK_HOURS = intArrayOf(6, 10, 15, 20)
    const val CHECK_WORK = "check-times"

    /** The next check time after [now]: the next of [CHECK_HOURS], today or tomorrow. */
    fun nextCheckTime(now: Long = System.currentTimeMillis()): Long {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        for (day in 0..1) for (h in CHECK_HOURS) {
            val t = (c.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, day); set(java.util.Calendar.HOUR_OF_DAY, h) }.timeInMillis
            if (t > now + 60_000) return t
        }
        return now + 24 * 3600_000L
    }

    /**
     * The automatic check, set up (or changed, or stopped) to match the settings. Each check is one job for the
     * next of [CHECK_HOURS]; the job queues the following one when it runs ([fromCheck]). [force]: the settings
     * changed, so the waiting job is replaced.
     */
    fun schedule(context: Context, force: Boolean = false, fromCheck: Boolean = false) {
        val p = Prefs(context)
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork("check")   // the once-a-day job of versions up to 0.4
        if (!p.dailyCheck) { wm.cancelUniqueWork(CHECK_WORK); return }
        val at = nextCheckTime()
        val tag = "at:$at"
        if (!force && !fromCheck) {
            // Already waiting for the right time, or running (it queues the next itself): leave it.
            val infos = runCatching { wm.getWorkInfosForUniqueWork(CHECK_WORK).get() }.getOrNull().orEmpty()
            if (infos.any { it.state == androidx.work.WorkInfo.State.RUNNING ||
                    (it.state == androidx.work.WorkInfo.State.ENQUEUED && tag in it.tags) }) return
        }
        val req = androidx.work.OneTimeWorkRequestBuilder<CheckWorker>()
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .addTag(tag)
            .setConstraints(Constraints.Builder()
                .setRequiredNetworkType(if (p.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).build())
            .build()
        // From the running check: queue after it (replacing would stop the check itself).
        wm.enqueueUniqueWork(CHECK_WORK, if (fromCheck) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, req)
    }

    fun fileName(e: Episode): String {
        val day = if (e.date > 0) SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(e.date)) + " " else ""
        return safeName(day + e.title, 120) + "." + e.ext
    }

    // --- notifications ---

    const val CH_PROGRESS = "progress"
    const val CH_DONE = "done"

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Downloading", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "New episodes downloaded", NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/** Works through the download queue, one episode at a time, resuming broken downloads. */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val ctx = context
    private var lastNote = 0L

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { work() }

    private suspend fun work(): Result {
        Store.init(ctx)
        Podcasts.channels(ctx)
        runCatching { setForeground(info("Starting downloads…", 0, 0)) }
        val prefs = Prefs(ctx)
        val done = mutableListOf<String>()
        val skipped = mutableSetOf<String>()
        while (!isStopped) {
            val (s, e) = Store.nextQueued(skipped) ?: break
            // Automatic downloads wait for Wi-Fi if the setting says so.
            if (e.auto && prefs.wifiOnly && metered()) { skipped += e.id; continue }
            synchronized(Store) { e.state = Episode.DOWNLOADING; Store.saveEpisodes(s.id) }
            val started = System.currentTimeMillis()
            try {
                val temp = fetch(s, e)
                val saved = Storage.save(ctx, temp, s.folder, Podcasts.fileName(e), e.isVideo)
                synchronized(Store) {
                    e.state = Episode.DONE; e.uri = saved.uri.toString(); e.path = saved.path; e.size = saved.size
                    e.downloadedAt = System.currentTimeMillis(); e.error = null
                    Store.saveEpisodes(s.id)
                }
                done += "${s.title}: ${e.title}"
                EventLog.add(EventLog.DOWNLOAD, s.title, e.title, saved.size, System.currentTimeMillis() - started, e.auto, e.isVideo)
            } catch (x: Exception) {
                synchronized(Store) {
                    when {
                        Podcasts.cancelled.remove(e.id) -> { e.state = Episode.NONE }
                        isStopped -> e.state = Episode.QUEUED       // network lost etc.: carries on later
                        else -> {
                            e.state = Episode.FAILED; e.error = x.message ?: x.toString()
                            EventLog.add(EventLog.FAILED, s.title, e.title, auto = e.auto, video = e.isVideo)
                        }
                    }
                    Store.saveEpisodes(s.id)
                }
            } finally {
                Podcasts.progress.remove(e.id)
                Store.bump()
            }
        }
        if (skipped.isNotEmpty()) Podcasts.kickOnWifi(ctx)
        Podcasts.cleanUp(ctx)
        if (done.isNotEmpty()) notifyDone(done)
        return Result.success()
    }

    private fun metered(): Boolean = ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Downloads into Podcasts' partial folder, continuing where a previous try stopped. */
    private suspend fun fetch(s: Show, e: Episode): File {
        val part = File(Storage.partialDir(ctx), "${e.id}.part")
        var have = part.length()
        val req = Request.Builder().url(e.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        Net.http.newCall(req).execute().use { r ->
            if (r.code == 416 && have > 0) return part      // already complete
            if (!r.isSuccessful) throw IOException("the server replied ${r.code}")
            if (r.code != 206) have = 0                    // no resume support: start again
            val body = r.body!!
            val total = if (body.contentLength() > 0) have + body.contentLength() else e.length
            FileOutputStream(part, have > 0).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(128 * 1024)
                    var done = have
                    while (true) {
                        if (isStopped || e.id in Podcasts.cancelled) throw IOException("stopped")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        Podcasts.progress[e.id] = done to total
                        val now = System.currentTimeMillis()
                        if (now - lastNote > 1000) {
                            lastNote = now
                            Store.bump()
                            runCatching { setForeground(info("${s.title}: ${e.title}", done, total)) }
                        }
                    }
                }
            }
        }
        return part
    }

    private fun info(text: String, done: Long, total: Long): ForegroundInfo {
        val left = Store.all(Episode.QUEUED).size
        val n = NotificationCompat.Builder(ctx, Podcasts.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (left > 0) "Downloading · $left more waiting" else "Downloading")
            .setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(Podcasts.openApp(ctx))
            .apply { if (total > 0) setProgress(1000, (done * 1000 / total).toInt(), false) else setProgress(0, 0, true) }
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(1, n)
    }

    private fun notifyDone(done: List<String>) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val title = if (done.size == 1) "1 episode downloaded" else "${done.size} episodes downloaded"
        nm.notify(2, NotificationCompat.Builder(ctx, Podcasts.CH_DONE)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(done.first())
            .setStyle(NotificationCompat.InboxStyle().also { st -> done.take(6).forEach { st.addLine(it) } })
            .setContentIntent(Podcasts.openApp(ctx))
            .setAutoCancel(true)
            .build())
    }
}

/** The daily check: reads every feed, queues new episodes, then the queue runs. */
class CheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        try { withContext(Dispatchers.IO) { Podcasts.refreshAll(applicationContext) } }
        finally { runCatching { Podcasts.schedule(applicationContext, fromCheck = true) } }
        return Result.success()
    }
}
