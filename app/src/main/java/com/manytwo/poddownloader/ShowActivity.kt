package com.manytwo.poddownloader

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import coil.load
import coil.transform.RoundedCornersTransformation
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * One podcast: its episodes and their downloads. Opened for a subscribed show, or as a preview of a
 * feed found by search (with a Subscribe button).
 */
class ShowActivity : AppCompatActivity() {
    companion object {
        fun open(a: Activity, id: String) = a.startActivity(Intent(a, ShowActivity::class.java).putExtra("show", id))
        fun preview(a: Activity, feed: String, title: String, image: String) = a.startActivity(
            Intent(a, ShowActivity::class.java).putExtra("feed", feed).putExtra("title", title).putExtra("image", image))
    }

    private lateinit var screen: Screen
    private lateinit var image: ImageView
    private lateinit var about: TextView
    private lateinit var info: TextView
    private lateinit var mainBtn: MaterialButton
    private lateinit var filterBtn: MaterialButton
    private var show: Show? = null
    /** Preview: the feed as read, before subscribing. */
    private var feed: FeedResult? = null
    private var onlyOnPhone = false
    private var aboutOpen = false
    private var pendingDelete: List<Episode> = emptyList()
    private val df = DateFormat.getDateInstance(DateFormat.MEDIUM)

    private val adapter = RowAdapter(onClick = { r -> episode(r.key)?.let(::details) }, onAction = { r -> episode(r.key)?.let(::act) },
        onLong = { r -> episode(r.key)?.let(::playOrFetch) })

    /** An episode to play as soon as its download finishes (while this screen is open). */
    private var playWhenReady: String? = null
    /** From a pod.link episode link: the episode to open once the feed is read (a guid, or "md5:<hex>"). */
    private var wantEpisode: String? = null

    private val confirmDelete = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val s = show
        if (res.resultCode == RESULT_OK && s != null) pendingDelete.forEach { Podcasts.forget(s, it) }
        pendingDelete = emptyList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        show = intent.getStringExtra("show")?.let { Store.show(it) }
            ?: intent.getStringExtra("feed")?.let { Store.showByFeed(it) }
        screen = Screen(this, show?.title ?: intent.getStringExtra("title").orEmpty().ifEmpty { "Podcast" }, back = true)
        screen.titleView.textSize = 19f
        screen.more.isVisible = true
        screen.more.setOnClickListener { v ->
            android.widget.PopupMenu(this, v).apply {
                menu.add(0, 1, 0, "Feed details")
                if (show != null) menu.add(0, 2, 0, "Check for new episodes")
                if (show != null || feed != null) menu.add(0, 3, 0, "Share podcast…")
                setOnMenuItemClickListener {
                    if (it.itemId == 2) refresh()
                    else if (it.itemId == 3) sharePodcast()
                    else FeedInfoActivity.open(this@ShowActivity, show?.feedUrl ?: intent.getStringExtra("feed").orEmpty(), show?.id)
                    true
                }
            }.show()
        }

        // Picture, author and description; under it the buttons.
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        image = ImageView(this)
        head.addView(image, LinearLayout.LayoutParams(dp(88), dp(88)).apply { marginEnd = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info = TextView(this).apply { textSize = 14f }
        about = TextView(this).apply {
            textSize = 13f; alpha = 0.75f; maxLines = 3
            setOnClickListener { aboutOpen = !aboutOpen; maxLines = if (aboutOpen) 200 else 3 }
        }
        texts.addView(info); texts.addView(about)
        head.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        screen.root.addView(head)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(16), dp(4)) }
        mainBtn = MaterialButton(this).apply { setOnClickListener { if (show == null) subscribe() else settings() } }
        filterBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setOnClickListener { onlyOnPhone = !onlyOnPhone; render() }
        }
        val refreshBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "↻"; contentDescription = "Refresh"; setOnClickListener { refresh() }
        }
        for (b in listOf(mainBtn, filterBtn, refreshBtn)) { b.maxLines = 1; b.setPadding(dp(12), b.paddingTop, dp(12), b.paddingBottom) }
        buttons.addView(mainBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(filterBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        buttons.addView(refreshBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        screen.root.addView(buttons)
        screen.list.adapter = adapter
        screen.addList()

        val s = show
        if (s == null) loadPreview()
        else if (System.currentTimeMillis() - s.lastChecked > 3 * 3600_000L) refresh()
        lifecycleScope.launch { Store.changes.collect { render() } }
        render()
    }

    override fun onPause() {
        super.onPause()
        // Seen: the 🆕 marks go once the show has been looked at.
        val s = show ?: return
        synchronized(Store) {
            val eps = Store.episodes(s.id)
            if (eps.any { it.isNew }) { eps.forEach { it.isNew = false }; Store.saveEpisodes(s.id) }
        }
    }

    private fun episodes(): List<Episode> {
        val s = show
        return if (s != null) synchronized(Store) { Store.episodes(s.id).toList() } else feed?.episodes.orEmpty()
    }

    private fun episode(id: String) = episodes().firstOrNull { it.id == id }

    private fun loadPreview() {
        val url0 = intent.getStringExtra("feed") ?: return
        info.text = if (PodLink.isPodLink(url0)) "Reading the shared link…" else "Reading the feed…"
        lifecycleScope.launch {
            var url = url0
            if (PodLink.isPodLink(url0)) {
                val t = withContext(Dispatchers.IO) {
                    runCatching { PodLink.resolve(url0, intent.getStringExtra("rss")) }.onFailure { android.util.Log.w("PodLink", "resolve $url0", it) }.getOrNull() }
                    ?: run { info.text = "Couldn't read this pod.link link (no internet, or the podcast isn't on Apple Podcasts)."; return@launch }
                url = t.feedUrl; wantEpisode = t.episode
                // Already subscribed: show it straight away while the feed is read for the episode.
                Store.showByFeed(url)?.let { show = it; render() }
            }
            val f = try { withContext(Dispatchers.IO) { Feed.fetch(url) } } catch (e: Exception) {
                info.text = "Couldn't read this podcast: ${e.message}"
                return@launch
            }
            // The address may have led to a feed already subscribed (a web page, a redirect).
            Store.showByFeed(f.url)?.let { show = it; render(); openWanted(f); return@launch }
            feed = f
            render()
            openWanted(f)
        }
    }

    /** Opens the episode a pod.link link pointed at (found in the feed just read, by its guid). */
    private fun openWanted(f: FeedResult) {
        val key = wantEpisode ?: return
        wantEpisode = null
        val hit = f.episodes.firstOrNull { PodLink.matches(it, key) }
            ?: run { toast("The shared episode isn't in the feed any more – showing the podcast"); return }
        // A subscribed show has its own stored copy (same id): use that, so download state is right.
        val e = show?.let { s -> synchronized(Store) { Store.episodes(s.id).firstOrNull { it.id == hit.id } } } ?: hit
        details(e)
    }

    private fun refresh() {
        val s = show ?: run { loadPreview(); return }
        info.text = "Checking for new episodes…"
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { Podcasts.refresh(this@ShowActivity, s).also { Podcasts.kick(this@ShowActivity) } }
            render()
            if (s.lastError != null) toast("Couldn't read the feed: ${s.lastError}")
            else toast(if (n == 0) "No new episodes" else "$n new")
        }
    }

    private fun render() {
        val s = show
        val f = feed
        val title = s?.title ?: f?.title ?: intent.getStringExtra("title").orEmpty()
        if (title.isNotEmpty()) screen.titleView.text = title
        val img = s?.image ?: f?.image ?: intent.getStringExtra("image")
        if (!img.isNullOrEmpty() && image.tag != img) {
            image.tag = img
            image.load(img) { crossfade(true); transformations(RoundedCornersTransformation(dp(10).toFloat())) }
        }
        val eps = episodes()
        val on = eps.filter { it.onPhone }
        about.text = plain(s?.description ?: f?.description ?: "")
        about.isVisible = about.text.isNotEmpty()
        if (s != null) {
            info.text = listOfNotNull(
                s.author.ifEmpty { null },
                if (s.autoDownload) "New episodes download automatically · keeps latest ${s.keep}" else "Download by hand",
                "${on.size} on phone" + (formatSize(on.sumOf { it.size }).let { if (it.isEmpty()) "" else " · $it" }),
                s.lastError?.let { "⚠ feed: $it" },
            ).joinToString("\n")
            mainBtn.text = "Settings"
        } else if (f != null) {
            info.text = listOfNotNull(f.author.ifEmpty { null }, "${f.episodes.size} episodes",
                Podcasts.noMediaText(f)?.let { "⚠ This feed: $it" }).joinToString("\n")
            mainBtn.text = "Subscribe"
        } else {
            mainBtn.text = "Subscribe"
        }
        mainBtn.isEnabled = s != null || (f != null && f.episodes.isNotEmpty())
        filterBtn.text = if (onlyOnPhone) "On phone (${on.size})" else "All (${eps.size})"
        val list = if (onlyOnPhone) on else eps
        adapter.submitList(list.map { row(it) })
        playWhenReady?.let { id ->
            val e = episode(id) ?: return@let
            when (e.state) {
                Episode.DONE -> { playWhenReady = null; play(e) }
                Episode.FAILED, Episode.NONE -> { playWhenReady = null; toast("The download didn't finish, so it can't play") }
            }
        }
    }

    /** Plays a downloaded episode, or downloads it first and then plays it. */
    private fun playOrFetch(e: Episode) {
        if (e.onPhone) { play(e); return }
        if (e.state != Episode.QUEUED && e.state != Episode.DOWNLOADING) {
            if (e.state == Episode.FAILED) synchronized(Store) { e.state = Episode.NONE }
            download(e)
        }
        playWhenReady = e.id
        toast("Downloading – it will play when it's ready")
        render()
    }

    /** Opens the saved file in the phone's default player for its type (Android asks which, the first time). */
    private fun play(e: Episode) {
        val uri = e.uri?.let(Uri::parse) ?: run { toast("The file isn't on the phone"); return }
        val type = runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: e.type.ifEmpty { if (e.isVideo) "video/mp4" else "audio/mpeg" }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try { startActivity(i) } catch (_: android.content.ActivityNotFoundException) {
            toast("No app on this phone plays $type files")
        }
    }

    private fun row(e: Episode): Row {
        val meta = listOf(if (e.date > 0) df.format(Date(e.date)) else "", formatDuration(e.duration),
            formatSize(if (e.onPhone) e.size else e.length)).filter { it.isNotEmpty() }.joinToString(" · ")
        val (state, action) = when (e.state) {
            Episode.DOWNLOADING -> {
                val (d, t) = Podcasts.progress[e.id] ?: (0L to 0L)
                (if (t > 0) "⬇ ${d * 100 / t}% of ${formatSize(t)}" else "⬇ starting…") to "✕"
            }
            Episode.QUEUED -> "waiting to download" + (if (e.auto) " (automatic)" else "") to "✕"
            Episode.DONE -> ("✓ on phone" + (if (e.pinned) " · 📌 kept" else if (e.auto) " · automatic" else "")) to "🗑"
            Episode.FAILED -> "⚠ ${e.error}" to "↻"
            else -> "" to "⬇"
        }
        val new = if (e.isNew) "🆕 " else ""
        return Row(e.id, new + e.title, meta, state, icon = if (e.isVideo) "🎬" else "🎧", action = action)
    }

    /** The row's button: download, cancel, delete or retry. */
    private fun act(e: Episode) {
        when (e.state) {
            Episode.QUEUED, Episode.DOWNLOADING -> show?.let { Podcasts.cancel(this, it, e) }
            Episode.DONE -> confirmDelete(e)
            Episode.FAILED -> show?.let { s -> synchronized(Store) { e.state = Episode.NONE }; Podcasts.download(this, s, e) }
            else -> download(e)
        }
    }

    private fun download(e: Episode) {
        val s = show ?: subscribeFor(e) ?: return
        Podcasts.download(this, s, e)
    }

    /** Downloading from a preview adds the show, without automatic downloads. */
    private fun subscribeFor(e: Episode): Show? {
        val f = feed ?: return null
        val s = Podcasts.subscribe(this, f, autoDownload = false)
        show = s
        toast("Added ${s.title} (download by hand: change in Settings)")
        return s
    }

    private fun subscribe() {
        val f = feed ?: return
        show = Podcasts.subscribe(this, f, autoDownload = true)
        toast("Subscribed. The newest episode is downloading.")
        render()
    }

    private fun confirmDelete(e: Episode) {
        AlertDialog.Builder(this)
            .setMessage("Delete “${e.title}” from the phone?")
            .setPositiveButton("Delete") { _, _ -> delete(listOf(e)) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun delete(list: List<Episode>) {
        val s = show ?: return
        val refused = list.filter { !Podcasts.deleteFile(this, s, it) }
        if (refused.isEmpty()) return
        // Files this app didn't create (e.g. after reinstalling): Android asks the user.
        val req = Storage.deleteRequest(this, refused) ?: run { toast("Android didn't allow deleting ${refused.size} files"); return }
        pendingDelete = refused
        confirmDelete.launch(IntentSenderRequest.Builder(req.intentSender).build())
    }

    private fun details(e: Episode) {
        val tv = TextView(this).apply {
            setPadding(dp(20), dp(8), dp(20), dp(8)); textSize = 15f
            text = listOf(row(e).meta, row(e).meta2).filter { it.isNotEmpty() }.joinToString("\n") +
                (if (e.path != null && e.onPhone) "\n${e.path}" else "") + "\n\n" + plain(e.description)
            setTextIsSelectable(true)
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)
        }
        var dlg: AlertDialog? = null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(MaterialButton(this).apply {
            text = if (e.onPhone) "▶ Play" else "▶ Download and play"
            setOnClickListener { dlg?.dismiss(); playOrFetch(e) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(20), dp(8), dp(20), 0)
        })
        box.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Share…"
            setOnClickListener { dlg?.dismiss(); shareEpisode(e) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(20), 0, dp(20), 0)
        })
        box.addView(tv)
        val b = AlertDialog.Builder(this).setTitle(e.title).setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Close", null)
        when (e.state) {
            Episode.DONE -> {
                b.setPositiveButton("Delete") { _, _ -> confirmDelete(e) }
                b.setNeutralButton(if (e.pinned) "Unpin" else "📌 Keep") { _, _ ->
                    show?.let { s -> synchronized(Store) { e.pinned = !e.pinned; Store.saveEpisodes(s.id) } }
                    toast(if (e.pinned) "Kept: the clean-up won't delete it" else "No longer kept")
                }
            }
            Episode.QUEUED, Episode.DOWNLOADING -> b.setPositiveButton("Cancel download") { _, _ -> act(e) }
            else -> b.setPositiveButton("Download") { _, _ -> act(e) }
        }
        if (e.state != Episode.DONE && e.link.startsWith("http")) b.setNeutralButton("Web page") { _, _ ->
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.link))) }
        }
        dlg = b.show()
    }

    /** The podcast being shown: subscribed, or a preview of a feed (then nothing is saved). */
    private fun shareShow(): Show? = show ?: feed?.let { f -> Show("", f.url, f.title, f.author, f.image, f.description, f.link) }

    /** Finds the Apple ID (once, network) and the episode's feed ID if this episode was stored before 0.6. */
    private fun withLinks(e: Episode?, then: (Show, Episode?, Long) -> Unit) {
        // Since 0.6.2 links are made from the feed address: no Apple lookup needed (appleId stays 0).
        val s = shareShow() ?: return
        lifecycleScope.launch {
            var ep = e
            val id = withContext(Dispatchers.IO) {
                if (ep != null && ep!!.guid.isEmpty() && show != null) {
                    Podcasts.refresh(this@ShowActivity, s)
                    ep = Store.episodes(s.id).firstOrNull { it.id == e!!.id } ?: ep
                }
                0L
            }
            then(s, ep, id)
        }
    }

    /** One choice in a share window: [hint] is the smaller second line; the [main] one is drawn as a filled button. */
    private class Opt(val icon: String, val label: String, val hint: String, val main: Boolean = false, val go: () -> Unit)

    private fun short(u: String) = u.substringAfter("://").removePrefix("www.").let { if (it.length > 42) it.take(40) + "…" else it }

    /** A share window whose choices look like buttons: the recommended one filled, the others outlined. */
    private fun choices(title: String, opts: List<Opt>) {
        var dlg: AlertDialog? = null
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        for (o in opts) {
            val b = if (o.main) MaterialButton(this)
                    else MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            val text = android.text.SpannableStringBuilder("${o.icon}  ${o.label}")
            if (o.hint.isNotEmpty()) {
                val at = text.length
                text.append("\n").append(o.hint)
                text.setSpan(android.text.style.RelativeSizeSpan(0.82f), at, text.length, 0)
                text.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.NORMAL), at, text.length, 0)
            }
            b.text = text
            b.isAllCaps = false
            b.gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            b.textAlignment = android.view.View.TEXT_ALIGNMENT_VIEW_START
            b.setPadding(dp(16), dp(12), dp(16), dp(12))
            b.cornerRadius = dp(14)
            if (!o.main) b.strokeWidth = dp(2)
            b.setOnClickListener { dlg?.dismiss(); o.go() }
            box.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, dp(5), 0, dp(5)) })
        }
        dlg = AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancel", null).show()
    }

    private fun sharePodcast() = withLinks(null) { s, _, apple ->
        val opts = mutableListOf(
            Opt("📲", "Link to open in their podcast app", "Recommended · works with Spotify, Apple, Pocket Casts …", main = true) {
                Share.text(this, s.title, Share.podcastText(s, apple)) },
            Opt("📡", "RSS feed address only", "For \"add by URL\" in a podcast app") { Share.text(this, s.title, s.feedUrl) },
        )
        if (s.link.startsWith("http")) opts += Opt("🌐", "Podcast website", short(s.link)) {
            Share.text(this, s.title, s.link) }
        opts += Opt("📄", "Subscription file (OPML)", "A small file podcast apps can import") { Share.opml(this, s) }
        choices("Share ${s.title}", opts)
    }

    private fun shareEpisode(e: Episode) = withLinks(e) { s, ep0, apple ->
        val ep = ep0 ?: e
        val opts = mutableListOf(
            if (ep.guid.isNotEmpty())
                Opt("📲", "Link to open this episode in their podcast app", "Recommended · works with Spotify, Apple, Pocket Casts …", main = true) {
                    Share.text(this, ep.title, Share.episodeText(s, ep, apple)) }
            else
                Opt("📲", "Link to the podcast in their podcast app", "This feed gives episodes no ID, so the podcast opens", main = true) {
                    Share.text(this, ep.title, Share.episodeText(s, ep, apple)) },
            Opt("📡", "Episode RSS details", "Feed address, episode ID and audio file") {
                Share.text(this, ep.title, Share.episodeRssText(s, ep)) },
        )
        if (ep.link.startsWith("http")) opts += Opt("🌐", "Episode web page", short(ep.link)) {
            Share.text(this, ep.title, ep.link) }
        if (ep.url.startsWith("http")) opts += Opt("🔗", "Direct audio link", "Plays in any browser or player") {
            Share.text(this, ep.title, ep.url) }
        if (ep.onPhone) ep.uri?.let { u ->
            opts += Opt("📎", "Send the downloaded file", "${formatSize(ep.size)} · by WhatsApp, email, Bluetooth …") {
                val uri = Uri.parse(u)
                val type = runCatching { contentResolver.getType(uri) }.getOrNull() ?: ep.type.ifEmpty { "audio/mpeg" }
                Share.file(this, uri, type, ep.title)
            }
        }
        choices("Share episode", opts)
    }

    private fun settings() {
        val s = show ?: return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val auto = CheckBox(this).apply { text = "Download new episodes automatically"; isChecked = s.autoDownload }
        box.addView(auto)
        box.addView(TextView(this).apply { text = "Keep the latest (older automatic downloads are deleted; episodes you downloaded by hand or pinned stay):"; setPadding(0, dp(12), 0, 0) })
        val keep = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(s.keep.toString()) }
        box.addView(keep)
        box.addView(TextView(this).apply {
            alpha = 0.7f; setPadding(0, dp(12), 0, 0); textSize = 13f
            text = "Saved in Podcasts/${s.folder}\nFeed: ${s.feedUrl}\nChecked ${ago(s.lastChecked)}"
            setTextIsSelectable(true)
        })
        AlertDialog.Builder(this)
            .setTitle(s.title)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                synchronized(Store) {
                    s.autoDownload = auto.isChecked
                    keep.text.toString().toIntOrNull()?.takeIf { it > 0 }?.let { s.keep = it }
                    Store.saveShows()
                }
                Podcasts.cleanUp(this)
                render()
            }
            .setNeutralButton("Unsubscribe") { _, _ -> unsubscribe(s) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun unsubscribe(s: Show) {
        val on = episodes().filter { it.onPhone }
        val b = AlertDialog.Builder(this).setTitle("Unsubscribe from ${s.title}?")
        fun done(deleteFiles: Boolean) {
            for (e in episodes()) if (e.state == Episode.QUEUED || e.state == Episode.DOWNLOADING) Podcasts.cancel(this, s, e)
            if (deleteFiles) on.forEach {
                if (Storage.delete(this, it)) EventLog.add(EventLog.DELETED, s.title, it.title, it.size, auto = it.auto, video = it.isVideo)
            }
            Store.removeShow(s.id)
            finish()
        }
        if (on.isEmpty()) b.setPositiveButton("Unsubscribe") { _, _ -> done(false) }
        else {
            b.setMessage("${on.size} episodes (${formatSize(on.sumOf { it.size })}) are on the phone.")
            b.setPositiveButton("Unsubscribe, delete them") { _, _ -> done(true) }
            b.setNeutralButton("Unsubscribe, keep them") { _, _ -> done(false) }
        }
        b.setNegativeButton("Cancel", null).show()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
