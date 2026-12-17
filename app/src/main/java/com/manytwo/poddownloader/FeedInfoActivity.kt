package com.manytwo.poddownloader

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Xml
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.DateFormat
import java.util.Date

/**
 * Feed details: everything that tells one feed from another — where it is listed, where it really lives
 * (redirects, server, hosting service), what the feed says about itself, its episodes, and fingerprints
 * that are equal only when two feeds are the same.
 */
class FeedInfoActivity : AppCompatActivity() {
    companion object {
        fun open(a: Activity, feed: String, showId: String? = null) = a.startActivity(
            Intent(a, FeedInfoActivity::class.java).putExtra("feed", feed).putExtra("show", showId))

        /** A feed address without the parts that don't make it a different feed. */
        fun norm(u: String) = u.trim().lowercase().substringAfter("://").removePrefix("www.").trimEnd('/')

        /** A short, readable fingerprint: 8 hex digits as XXXX-XXXX. */
        fun print(s: String) = sha(s, 8).uppercase().let { it.take(4) + "-" + it.drop(4) }

        private val HOSTS = listOf(
            "anchor.fm" to "Spotify for Creators (formerly Anchor)", "podcasters.spotify.com" to "Spotify for Creators",
            "megaphone.fm" to "Megaphone (Spotify)", "podbean.com" to "Podbean", "libsyn" to "Libsyn",
            "buzzsprout.com" to "Buzzsprout", "simplecast.com" to "Simplecast", "acast.com" to "Acast",
            "omnycontent.com" to "Omny Studio", "omny.fm" to "Omny Studio", "captivate.fm" to "Captivate",
            "transistor.fm" to "Transistor", "podomatic" to "Podomatic", "soundcloud.com" to "SoundCloud",
            "blubrry" to "Blubrry", "art19.com" to "ART19", "spreaker.com" to "Spreaker", "redcircle.com" to "RedCircle",
            "audioboom.com" to "Audioboom", "iono.fm" to "iono.fm", "podigee" to "Podigee", "feedburner" to "FeedBurner",
            "rss.com" to "RSS.com", "fireside.fm" to "Fireside", "squarespace" to "Squarespace", "substack" to "Substack",
            "patreon.com" to "Patreon", "castos.com" to "Castos", "ausha.co" to "Ausha", "pinecast" to "Pinecast",
            "bbc.co.uk" to "BBC", "npr.org" to "NPR", "podtrac.com" to "Podtrac (download counter)",
            "chrt.fm" to "Chartable (download counter)", "pdst.fm" to "Podsights (download counter)",
            "powerpress" to "WordPress + PowerPress", "wordpress" to "WordPress",
        )

        fun service(s: String): String? = s.lowercase().let { l -> HOSTS.firstOrNull { it.first in l }?.second }
    }

    private class Hop(val code: Int, val url: String)
    private class Fetch(val url: String, val hops: List<Hop>, val code: Int, val protocol: String,
                        val headers: List<Pair<String, String>>, val bytes: Int, val ms: Long, val body: String)
    private class Channel(val fields: LinkedHashMap<String, String>, val categories: List<String>,
                          val items: Int, val withGuid: Int, val withEnclosure: Int, val header: String)
    private class Report(val page: Fetch?, val fetch: Fetch, val channel: Channel?, val feed: FeedResult?, val error: String?)

    private lateinit var body: LinearLayout
    private val copy = StringBuilder()
    private val df = DateFormat.getDateInstance(DateFormat.MEDIUM)
    private val dtf = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val screen = Screen(this, "Feed details", back = true)
        screen.addButton("Copy all", tonal = true) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Feed details", copy.toString()))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), dp(96)) }
        screen.root.addView(ScrollView(this).apply { addView(body); clipToPadding = false },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val feed = intent.getStringExtra("feed").orEmpty()
        note("Reading the feed…")
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { diagnose(feed) }
            body.removeAllViews(); copy.clear()
            build(feed, r)
        }
    }

    // --- reading ---

    private fun get(url: String): Fetch {
        val t = SystemClock.elapsedRealtime()
        return try {
            Net.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val hops = generateSequence(r.priorResponse) { it.priorResponse }.toList().reversed()
                    .map { Hop(it.code, it.request.url.toString()) }
                val bytes = r.body?.bytes() ?: ByteArray(0)
                val cs = r.body?.contentType()?.charset() ?: Charsets.UTF_8
                val headers = listOf("Content-Type", "Content-Length", "ETag", "Last-Modified", "Cache-Control", "Age",
                    "Server", "Via", "X-Cache", "CF-Cache-Status", "Date").mapNotNull { h -> r.header(h)?.let { h to it } }
                Fetch(r.request.url.toString(), hops, r.code, r.protocol.toString(), headers, bytes.size,
                    SystemClock.elapsedRealtime() - t, String(bytes, cs))
            }
        } catch (e: Exception) {
            Fetch(url, emptyList(), 0, "", listOf("Error" to (e.message ?: e.javaClass.simpleName)), 0, SystemClock.elapsedRealtime() - t, "")
        }
    }

    private fun diagnose(asked: String): Report {
        var u = asked.trim()
        if (!u.startsWith("http")) u = "https://$u"
        Feed.podbeanFeed(u)?.let { u = it }
        var page: Fetch? = null
        var f = get(u)
        if (f.code in 200..299 && !Feed.isFeed(f.body)) {
            val link = Feed.feedLinkIn(f.url, f.body)
                ?: return Report(f, f, null, null, "That address is a web page without a podcast feed link.")
            page = f; f = get(link)
        }
        if (f.code !in 200..299) return Report(page, f, null, null,
            if (f.code == 0) "Could not read the feed: ${f.headers.firstOrNull()?.second}" else "The server replied ${f.code}.")
        val channel = runCatching { scan(f.body) }.getOrNull()
        val parsed = runCatching { Feed.parse(f.url, f.body) }
        return Report(page, f, channel, parsed.getOrNull(), parsed.exceptionOrNull()?.let { "Not readable as a podcast feed: ${it.message}" })
    }

    /** The feed's own description of itself: the channel's tags (not the episodes'), and item counts. */
    private fun scan(xml: String): Channel {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(StringReader(xml))
        val f = LinkedHashMap<String, String>()
        val cats = mutableListOf<String>()
        var items = 0; var withGuid = 0; var withEnc = 0
        var inItem = false; var inImage = false; var inOwner = false
        var hasGuid = false; var hasEnc = false
        var text = StringBuilder()
        fun pre(ns: String?) = when {
            ns == null || ns.isEmpty() -> ""
            "itunes" in ns -> "itunes:"
            "Atom" in ns -> "atom:"
            "podcastindex" in ns -> "podcast:"
            "google" in ns -> "googleplay:"
            else -> "?:"
        }
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    text = StringBuilder()
                    val n = pre(p.namespace) + p.name
                    when {
                        n == "item" || n == "entry" || n == "atom:entry" -> { inItem = true; items++; hasGuid = false; hasEnc = false }
                        inItem -> when (n) {
                            "guid", "atom:id" -> hasGuid = true
                            "enclosure" -> hasEnc = true
                            "atom:link" -> if (p.getAttributeValue(null, "rel") == "enclosure") hasEnc = true
                        }
                        n == "image" -> inImage = true
                        n == "itunes:owner" -> inOwner = true
                        n == "itunes:category" -> p.getAttributeValue(null, "text")?.let { cats += it.replace("&amp;", "&") }
                        n == "itunes:image" -> f.putIfAbsent("itunes:image", p.getAttributeValue(null, "href").orEmpty())
                        n == "atom:link" -> {
                            val rel = p.getAttributeValue(null, "rel") ?: "alternate"
                            f.putIfAbsent("atom:link $rel", p.getAttributeValue(null, "href").orEmpty())
                        }
                        n == "podcast:locked" -> p.getAttributeValue(null, "owner")?.let { f["podcast:locked owner"] = it }
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val n = pre(p.namespace) + p.name
                    val t = text.toString().trim().also { text = StringBuilder() }
                    when {
                        n == "item" || n == "entry" || n == "atom:entry" -> {
                            inItem = false; if (hasGuid) withGuid++; if (hasEnc) withEnc++
                        }
                        inItem -> {}
                        n == "image" -> inImage = false
                        n == "itunes:owner" -> inOwner = false
                        inOwner && n == "itunes:name" -> f.putIfAbsent("owner name", t)
                        inOwner && n == "itunes:email" -> f.putIfAbsent("owner email", t)
                        inImage -> {}
                        t.isNotEmpty() && n in setOf("title", "atom:title", "link", "language", "copyright", "generator",
                            "atom:generator", "lastBuildDate", "pubDate", "atom:updated", "ttl", "managingEditor", "webMaster",
                            "itunes:author", "itunes:type", "itunes:explicit", "itunes:block", "itunes:complete",
                            "itunes:new-feed-url", "podcast:guid", "podcast:locked", "podcast:medium") -> f.putIfAbsent(n, t)
                    }
                }
            }
        }
        val cut = Regex("<(item|entry)[\\s>]").find(xml)?.range?.first ?: xml.length
        return Channel(f, cats.distinct(), items, withGuid, withEnc, xml.take(minOf(cut, 8000)))
    }

    // --- showing ---

    private fun build(asked: String, r: Report) {
        val f = r.fetch
        val finalFeed = f.url
        val ch = r.channel
        val fd = r.feed

        // Apple's directory: every listing of this feed in the latest search.
        val listings = Directory.last.filter { norm(it.feedUrl) == norm(asked) || norm(it.feedUrl) == norm(finalFeed) }
        section("Apple Podcasts directory")
        if (listings.isEmpty()) note("Not in the latest search results. Search for the podcast to see how Apple lists it.")
        listings.forEachIndexed { i, l ->
            if (listings.size > 1) sub("Listing ${i + 1}")
            row("Apple ID", l.appleId.toString())
            row("Name", l.title)
            row("By", l.author)
            row("Apple's episode count", l.count.toString())
            row("Apple's latest", l.latest)
            row("Genre · country", listOf(l.genre, l.country, l.rating).filter { it.isNotEmpty() }.joinToString(" · "))
            wide("Apple page", l.page)
            wide("Feed address Apple gives", l.feedUrl)
        }
        if (listings.size > 1) {
            val same = listings.map { norm(it.feedUrl) }.distinct().size == 1
            note(if (same) "⚠ Apple lists this one feed ${listings.size} times, under different IDs. They are the same podcast: " +
                "subscribing to either gives exactly the same episodes. Apple's episode counts are its own and often lag behind the feed."
            else "These listings give different feed addresses; compare the fingerprints below.")
        }

        // The fetch.
        section("Reading the feed")
        wide("Address asked for", asked)
        r.page?.let {
            wide("Web page read", it.url)
            note("That address was a web page; its RSS link led to the feed.")
        }
        (r.page?.hops.orEmpty() + f.hops).forEach { wide("Redirect (${it.code})", it.url) }
        wide("Feed address", finalFeed)
        if (f.code > 0) row("Server reply", "${f.code} · ${f.protocol}")
        row("Time taken", "${f.ms} ms")
        if (f.bytes > 0) row("Size", formatSize(f.bytes.toLong()))
        f.headers.forEach { (k, v) -> if (v.length <= 24) row(k, v) else wide(k, v) }
        val host = finalFeed.toHttpUrlOrNull()?.host.orEmpty()
        row("Host", host)
        val generator = ch?.fields?.get("generator") ?: ch?.fields?.get("atom:generator") ?: ""
        val svc = service(host) ?: service(generator) ?: fd?.episodes?.firstNotNullOfOrNull { service(it.url) }
        row("Hosting service", svc ?: "not recognised")
        r.error?.let { note("⚠ $it") }

        // What the feed says about itself.
        if (ch != null) {
            section("What the feed says")
            val labels = linkedMapOf(
                "title" to "Title", "atom:title" to "Title", "itunes:author" to "Author", "owner name" to "Owner",
                "owner email" to "Owner email", "link" to "Web site", "language" to "Language", "copyright" to "Copyright",
                "generator" to "Made with", "atom:generator" to "Made with", "itunes:type" to "Type",
                "itunes:explicit" to "Explicit", "podcast:medium" to "Medium", "lastBuildDate" to "Last built",
                "pubDate" to "Published", "atom:updated" to "Updated", "ttl" to "Check every (min)",
                "managingEditor" to "Editor", "webMaster" to "Web master", "itunes:block" to "Blocked from directories",
                "itunes:complete" to "Complete (no more episodes)", "podcast:locked" to "Locked against moving",
                "podcast:locked owner" to "Lock owner", "podcast:guid" to "Podcast GUID",
                "itunes:new-feed-url" to "Moved to (new-feed-url)", "atom:link self" to "Calls itself",
                "atom:link hub" to "Push hub", "itunes:image" to "Picture",
            )
            for ((k, label) in labels) {
                val v = ch.fields[k] ?: continue
                if (v.length > 40 || k.startsWith("atom:link") || k == "itunes:image" || k == "itunes:new-feed-url") wide(label, v) else row(label, v)
            }
            if (ch.categories.isNotEmpty()) row("Categories", ch.categories.joinToString(", "))
            ch.fields["itunes:new-feed-url"]?.let { if (norm(it) != norm(finalFeed)) note("⚠ The feed says it has moved to another address.") }
            ch.fields["atom:link self"]?.let { if (norm(it) != norm(finalFeed)) note("The feed calls itself by a different address than the one it was read from.") }
        }

        // Episodes.
        if (fd != null) {
            val eps = fd.episodes
            section("Episodes")
            row("In the feed", "${eps.size}")
            if (ch != null) {
                row("Items in the file", "${ch.items}")
                row("…with an ID (guid)", "${ch.withGuid}")
                row("…with a file attached", "${ch.withEnclosure}")
                if (fd.noMedia > 0) row("…without audio or video", "${fd.noMedia}")
            }
            Podcasts.noMediaText(fd)?.let { note("⚠ This feed: $it") }
            val audio = eps.count { !it.isVideo }
            row("Audio / video", "$audio / ${eps.size - audio}")
            row("Media types", eps.groupingBy { it.type.ifEmpty { "(none given)" } }.eachCount().entries
                .sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" })
            val dated = eps.filter { it.date > 0 }
            if (dated.isNotEmpty()) {
                row("Oldest", df.format(Date(dated.minOf { it.date })))
                row("Newest", dtf.format(Date(dated.maxOf { it.date })))
            }
            eps.firstOrNull()?.let { wide("Newest title", it.title) }
            val durs = eps.filter { it.duration > 0 }
            if (durs.isNotEmpty()) {
                durs.sumOf { it.duration.toLong() }.let { t -> row("Total length", "${t / 3600} h ${t % 3600 / 60} min") }
                (durs.sumOf { it.duration.toLong() } / durs.size).let { a -> row("Average length", if (a >= 3600) "${a / 3600} h ${a % 3600 / 60} min" else "${a / 60} min") }
            }
            val sized = eps.filter { it.length > 0 }
            if (sized.isNotEmpty()) row("Average file size", formatSize(sized.sumOf { it.length } / sized.size))
            val media = eps.mapNotNull { it.url.toHttpUrlOrNull()?.host }.groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.take(5)
            media.forEach { (h, n) -> row("Files from", "$h ($n)") }
        }

        // Fingerprints.
        section("Fingerprints")
        note("Two feeds are the same if these match. Compare them with the other feed's details.")
        row("Feed address", print(norm(finalFeed)))
        if (fd != null && fd.episodes.isNotEmpty()) {
            row("Episode list", print(fd.episodes.map { it.id }.sorted().joinToString(",")))
            row("Newest episode", print(fd.episodes.first().id))
        }
        ch?.fields?.get("podcast:guid")?.let { row("Podcast GUID", it) }
        val subs = Store.shows().filter { norm(it.feedUrl) == norm(finalFeed) || norm(it.feedUrl) == norm(asked) }
        subs.forEach { note("✓ You are subscribed to this feed as “${it.title}”.") }

        // The subscription, if there is one.
        intent.getStringExtra("show")?.let { Store.show(it) }?.let { s ->
            section("Your subscription")
            row("Added", dtf.format(Date(s.added)))
            row("Last checked", if (s.lastChecked > 0) "${dtf.format(Date(s.lastChecked))} (${ago(s.lastChecked)})" else "never")
            s.lastError?.let { wide("Last problem", it) }
            row("Episodes known", Store.episodes(s.id).size.toString())
            row("Downloads", if (s.autoDownload) "automatic, keeps ${s.keep}" else "by hand")
            row("Internal ID", s.id)
            wide("Saved feed address", s.feedUrl)
        }

        // The top of the file, as sent.
        if (ch != null && ch.header.isNotEmpty()) {
            section("Feed file (top, as sent)")
            body.addView(TextView(this).apply {
                text = ch.header.trim(); textSize = 11f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
                alpha = 0.85f
            })
            copy.append("\n").append(ch.header.trim().take(3000)).append("\n")
        }

        body.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Open the feed in the browser"
            setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(finalFeed))) } }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        listings.forEachIndexed { i, l ->
            if (l.page.isEmpty()) return@forEachIndexed
            body.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = if (listings.size > 1) "Open Apple listing ${i + 1}" else "Open the Apple Podcasts page"
                setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.page))) } }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    // --- building blocks ---

    private fun section(t: String) {
        copy.append("\n== ").append(t).append(" ==\n")
        body.addView(TextView(this).apply {
            text = t; textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
            setPadding(0, dp(20), 0, dp(6))
        })
    }

    private fun sub(t: String) {
        copy.append("-- ").append(t).append("\n")
        body.addView(TextView(this).apply { text = t; textSize = 15f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(10), 0, dp(2)) })
    }

    /** A short value beside its label. */
    private fun row(label: String, value: String) {
        if (value.isEmpty()) return
        copy.append(label).append(": ").append(value).append("\n")
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3)) }
        r.addView(TextView(this).apply { text = label; textSize = 15f; alpha = 0.8f },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply {
            text = value; textSize = 15f; gravity = Gravity.END; setPadding(dp(12), 0, 0, 0); setTextIsSelectable(true)
            maxWidth = (resources.displayMetrics.widthPixels * 0.7).toInt()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(r)
    }

    /** A long value (an address) under its label, full width. */
    private fun wide(label: String, value: String) {
        if (value.isEmpty()) return
        copy.append(label).append(": ").append(value).append("\n")
        body.addView(TextView(this).apply { text = label; textSize = 13f; alpha = 0.7f; setPadding(0, dp(5), 0, 0) })
        body.addView(TextView(this).apply { text = value; textSize = 14f; setTextIsSelectable(true); setPadding(0, 0, 0, dp(3)) })
    }

    private fun note(t: String) {
        copy.append(t).append("\n")
        body.addView(TextView(this).apply { text = t; textSize = 13f; alpha = 0.7f; setPadding(0, dp(4), 0, dp(4)) })
    }
}
