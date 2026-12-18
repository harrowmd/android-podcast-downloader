package com.manytwo.poddownloader

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Statistics: what is subscribed and saved, storage per podcast, download history, clean-up and checks. */
class StatsActivity : AppCompatActivity() {
    private lateinit var body: LinearLayout
    private val df = DateFormat.getDateInstance(DateFormat.MEDIUM)
    private val dtf = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val screen = Screen(this, "Statistics", back = true)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(96)) }
        screen.root.addView(ScrollView(this).apply { addView(body); clipToPadding = false },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        lifecycleScope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(this@StatsActivity).getWorkInfosForUniqueWork(Podcasts.CHECK_WORK).get()
                        .firstOrNull { !it.state.isFinished }?.nextScheduleTimeMillis
                }.getOrNull()
            }
            build(next)
        }
    }

    // --- building blocks ---

    private fun section(t: String) = body.addView(TextView(this).apply {
        text = t; textSize = 18f; setTypeface(typeface, Typeface.BOLD)
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
        setPadding(0, dp(20), 0, dp(6))
    })

    private fun row(label: String, value: String) {
        if (value.isEmpty()) return
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3)) }
        r.addView(TextView(this).apply { text = label; textSize = 15f; alpha = 0.8f },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = value; textSize = 15f; gravity = Gravity.END; setPadding(dp(12), 0, 0, 0)
            maxWidth = (resources.displayMetrics.widthPixels * 0.7).toInt() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(r)
    }

    /** "3 · 294 MB", or just "0" when there is nothing. */
    private fun nSize(n: Int, bytes: Long, suffix: String = "") = if (n == 0) "0" else "$n · ${formatSize(bytes)}$suffix"

    private fun note(t: String) = body.addView(TextView(this).apply { text = t; textSize = 13f; alpha = 0.65f; setPadding(0, dp(2), 0, dp(4)) })

    /** A label, a value, and a bar [fraction] of the full width. */
    private fun bar(label: String, value: String, fraction: Double) {
        body.addView(TextView(this).apply {
            text = "$label  ·  $value"; textSize = 14f; setPadding(0, dp(6), 0, dp(2))
        })
        val track = FrameLayout(this).apply {
            setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant))
        }
        val fill = View(this).apply {
            setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
        }
        track.addView(fill, FrameLayout.LayoutParams(0, dp(8)))
        body.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
        track.post { fill.layoutParams = fill.layoutParams.apply { width = (track.width * fraction.coerceIn(0.0, 1.0)).toInt().coerceAtLeast(dp(2)) } }
    }

    private fun hours(sec: Long) = when {
        sec <= 0 -> ""
        sec >= 3600 -> "%d h %02d min".format(sec / 3600, sec / 60 % 60)
        sec >= 60 -> "${sec / 60} min"
        else -> "$sec s"
    }

    private fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

    // --- the page ---

    private fun build(nextCheck: Long?) {
        val prefs = Prefs(this)
        val shows = Store.shows()
        val eps = shows.associateWith { s -> synchronized(Store) { Store.episodes(s.id).toList() } }
        val all = eps.values.flatten()
        val on = all.filter { it.onPhone }
        val log = EventLog.all()
        val now = System.currentTimeMillis()
        val day = 86_400_000L

        if (shows.isEmpty()) {
            note("No podcasts yet: add some with ＋ Add, and the statistics fill up as episodes download.")
        }

        // Overview
        section("Overview")
        row("Podcasts", "${shows.size}  (${shows.count { it.autoDownload }} automatic, ${shows.count { !it.autoDownload }} by hand)")
        row("Episodes in their feeds", "${all.size}")
        row("Episodes on the phone", nSize(on.size, on.sumOf { it.size }))
        val audio = on.filter { !it.isVideo }; val video = on.filter { it.isVideo }
        row("   audio", nSize(audio.size, audio.sumOf { it.size }))
        row("   video", nSize(video.size, video.sumOf { it.size }))
        row("Listening time on the phone", hours(on.sumOf { it.duration.toLong() }).ifEmpty { "–" })
        row("Downloaded automatically / by hand", "${on.count { it.auto }} / ${on.count { !it.auto }}")
        row("Pinned (📌 kept)", "${on.count { it.pinned }}")
        row("New, not yet looked at", "${all.count { it.isNew }}")
        row("Waiting to download", "${all.count { it.state == Episode.QUEUED || it.state == Episode.DOWNLOADING }}")
        row("Failed downloads", "${all.count { it.state == Episode.FAILED }}")

        // Storage
        section("Storage")
        val vol = Storage.current(this)
        row("Saving to", vol.label)
        row("Free", "${formatSize(vol.free)} of ${formatSize(vol.total)}")
        val used = on.sumOf { it.size }
        row("Used by podcasts", formatSize(used).ifEmpty { "nothing" } +
            if (vol.total > 0 && used > 0) "  (%.1f%%)".format(used * 100.0 / vol.total) else "")
        val bySize = shows.map { s -> s to (eps[s]!!.filter { it.onPhone }) }.filter { it.second.isNotEmpty() }
            .sortedByDescending { p -> p.second.sumOf { it.size } }
        if (bySize.isNotEmpty()) {
            note("Space per podcast:")
            val max = bySize.first().second.sumOf { it.size }.toDouble()
            for ((s, l) in bySize) {
                val b = l.sumOf { it.size }
                bar(s.title, "${count(l.size, "episode")} · ${formatSize(b)}", b / max)
            }
        }

        // Download history (from the event log)
        section("Downloads")
        val downloads = log.filter { it.type == EventLog.DOWNLOAD }
        fun period(label: String, since: Long) {
            val l = downloads.filter { it.t >= since }
            row(label, if (l.isEmpty()) "–" else "${l.size} · ${formatSize(l.sumOf { it.bytes })}")
        }
        period("Today", now - now % day)
        period("Last 7 days", now - 7 * day)
        period("Last 30 days", now - 30 * day)
        period("All time", 0)
        if (downloads.isNotEmpty()) {
            row("Automatic / by hand", "${downloads.count { it.auto }} / ${downloads.count { !it.auto }}")
            row("Audio / video", "${downloads.count { !it.video }} / ${downloads.count { it.video }}")
            val timed = downloads.filter { it.ms > 1000 && it.bytes > 0 }
            if (timed.isNotEmpty()) {
                val mbps = timed.sumOf { it.bytes } * 8.0 / 1e6 / (timed.sumOf { it.ms } / 1000.0)
                row("Average speed", "%.1f Mbit/s".format(mbps))
                val fastest = timed.maxOf { it.bytes * 8.0 / 1e6 / (it.ms / 1000.0) }
                row("Fastest", "%.1f Mbit/s".format(fastest))
            }
            downloads.maxByOrNull { it.bytes }?.let { row("Largest", "${formatSize(it.bytes)} · ${it.title.take(40)}") }
            row("Average size", formatSize(downloads.sumOf { it.bytes } / downloads.size))
        }
        val failed = log.filter { it.type == EventLog.FAILED }
        row("Failed attempts", "${failed.size}" + (failed.lastOrNull()?.let { " (last ${df.format(Date(it.t))})" } ?: ""))
        if (log.isNotEmpty()) note("History recorded since ${df.format(Date(log.first().t))}.")
        else note("History is recorded from version 0.2 on.")

        // Clean-up and deleting
        section("Clean-up and deleting")
        val cleaned = log.filter { it.type == EventLog.CLEANUP }
        val deleted = log.filter { it.type == EventLog.DELETED }
        row("Deleted by the clean-up", nSize(cleaned.size, cleaned.sumOf { it.bytes }, " freed"))
        row("Deleted by you", nSize(deleted.size, deleted.sumOf { it.bytes }, " freed"))
        row("Default to keep (new podcasts)", "${prefs.keepDefault}")

        // Checks
        section("Checking for new episodes")
        row("Automatic check", if (prefs.dailyCheck) "6, 10, 15, 20 h" + if (prefs.wifiOnly) ", Wi-Fi only" else ", any network" else "off")
        row("Last check", if (prefs.lastCheck > 0) dtf.format(Date(prefs.lastCheck)) + " (${ago(prefs.lastCheck)})" else "never")
        if (prefs.dailyCheck && nextCheck != null && nextCheck > 0 && nextCheck < Long.MAX_VALUE)
            row("Next check (about)", dtf.format(Date(nextCheck)))
        val checks = log.filter { it.type == EventLog.CHECK }
        row("Checks in the last 30 days", "${checks.count { it.t >= now - 30 * day }}")
        row("New episodes found (30 days)", "${checks.filter { it.t >= now - 30 * day }.sumOf { it.n }}")
        row("Podcasts with feed errors", "${shows.count { it.lastError != null }}")

        // Per podcast
        if (shows.isNotEmpty()) section("Podcasts")
        for (s in shows) {
            val l = eps[s]!!
            val dated = l.filter { it.date > 0 }.sortedByDescending { it.date }
            body.addView(TextView(this).apply {
                text = s.title; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(14), 0, dp(2))
            })
            row("Episodes in feed", "${l.size}" + (dated.lastOrNull()?.let { " since ${df.format(Date(it.date))}" } ?: ""))
            dated.firstOrNull()?.let { row("Newest episode", df.format(Date(it.date)) + " (${ago(it.date)})") }
            // How often: the median gap between the last 11 episodes.
            val gaps = dated.take(11).zipWithNext { a, b -> (a.date - b.date) / day.toDouble() }.sorted()
            if (gaps.isNotEmpty()) {
                val g = gaps[gaps.size / 2]
                row("New episode about every", when {
                    g < 1.5 -> "day"
                    g < 6 -> "%.0f days".format(g)
                    g < 9 -> "week"
                    g < 20 -> "%.0f days".format(g)
                    else -> "%.0f weeks".format(g / 7)
                })
            }
            val lens = l.filter { it.duration > 0 }
            if (lens.isNotEmpty()) row("Average length", hours(lens.sumOf { it.duration.toLong() } / lens.size))
            val mine = l.filter { it.onPhone }
            row("On the phone", nSize(mine.size, mine.sumOf { it.size }) +
                (if (mine.isNotEmpty()) " · ${hours(mine.sumOf { it.duration.toLong() }).ifEmpty { "?" }}" else ""))
            row("Downloads (all time)", "${downloads.count { it.show == s.title }}")
            row("Settings", if (s.autoDownload) "automatic, keeps ${s.keep}" else "by hand")
            row("Last checked", ago(s.lastChecked))
            s.lastError?.let { row("Feed problem", it) }
        }

        // Latest downloads
        if (downloads.isNotEmpty()) {
            section("Latest downloads")
            for (d in downloads.takeLast(15).reversed()) {
                body.addView(TextView(this).apply {
                    text = "${d.title}\n${d.show} · ${dtf.format(Date(d.t))} · ${formatSize(d.bytes)}" +
                        (if (d.ms > 1000) " in ${hours(d.ms / 1000).ifEmpty { "${d.ms / 1000} s" }}" else "") +
                        (if (d.auto) " · automatic" else " · by hand")
                    textSize = 14f; setPadding(0, dp(4), 0, dp(6))
                })
            }
        }
    }
}
