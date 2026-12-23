package com.manytwo.poddownloader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Sharing a podcast or an episode (0.6).
 *
 * The main link is a Podlink smart link (pod.link, free): on the other person's phone it opens a page listing their
 * podcast apps (Spotify, Apple Podcasts, Pocket Casts, Podbean, AntennaPod, …) and opens the podcast or the exact
 * episode in the one they pick; Podlink remembers that choice. Link formats (Podlink help, "Create links for shows
 * and episodes"): https://pod.link/<Apple ID or base64 feed URL>[/episode/<base64 or MD5 of the episode's GUID>].
 * We use the Apple ID when Apple lists the podcast (looked up once and saved), else the feed URL, and URL-safe base64
 * for the GUID (tested 23 Dec 2026: the MD5 form opened only the podcast page, not the episode).
 */
object Share {
    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    private fun norm(u: String) = FeedInfoActivity.norm(u)

    /**
     * The podcast's Apple Podcasts ID, or 0 if Apple doesn't list it. Blocking (network): call off the main thread.
     * Saved on the show, so it is looked up only once.
     */
    fun appleId(s: Show): Long {
        if (s.appleId > 0) return s.appleId
        val id = try {
            val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("media", "podcast").addQueryParameter("entity", "podcast")
                .addQueryParameter("limit", "50").addQueryParameter("country", Locale.getDefault().country.ifEmpty { "GB" })
                .addQueryParameter("term", s.title).build().toString()
            val a = JSONObject(Net.text(url).second).optJSONArray("results")
            val want = norm(s.feedUrl)
            (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }
                .firstOrNull { norm(it.optString("feedUrl")) == want }?.optLong("collectionId") ?: 0L
        } catch (_: Exception) { 0L }
        if (id > 0 && s.id.isNotEmpty() && Store.show(s.id) != null) synchronized(Store) { s.appleId = id; Store.saveShows() }
        return id
    }

    fun showLink(s: Show, appleId: Long) = "https://pod.link/" + if (appleId > 0) "$appleId" else b64(s.feedUrl)

    /** Null if the feed gives the episode no ID (then only the podcast can be linked). */
    fun episodeLink(s: Show, e: Episode, appleId: Long) =
        if (e.guid.isEmpty()) null else showLink(s, appleId) + "/episode/" + b64(e.guid)

    private fun date(e: Episode) = if (e.date > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.date)) else ""

    fun podcastText(s: Show, appleId: Long) = buildString {
        append(s.title); if (s.author.isNotEmpty() && s.author != s.title) append(" – ").append(s.author)
        append("\n\nListen in your podcast app: ").append(showLink(s, appleId))
        append("\n\nRSS feed: ").append(s.feedUrl)
        if (s.link.startsWith("http")) append("\nWebsite: ").append(s.link)
    }

    fun episodeText(s: Show, e: Episode, appleId: Long) = buildString {
        append(e.title)
        append("\n").append(listOf(s.title, date(e)).filter { it.isNotEmpty() }.joinToString(" · "))
        val link = episodeLink(s, e, appleId)
        if (link != null) append("\n\nListen in your podcast app: ").append(link)
        else append("\n\nPodcast (in your podcast app): ").append(showLink(s, appleId))
        append("\n\nRSS feed: ").append(s.feedUrl)
        if (e.link.startsWith("http")) append("\nEpisode page: ").append(e.link)
    }

    /** Everything needed to find the exact episode in the RSS feed. */
    fun episodeRssText(s: Show, e: Episode) = buildString {
        append(e.title).append("\nPodcast: ").append(s.title)
        if (e.date > 0) append("\nPublished: ").append(date(e))
        append("\nRSS feed: ").append(s.feedUrl)
        if (e.guid.isNotEmpty()) append("\nEpisode ID (guid): ").append(e.guid)
        append("\nAudio file: ").append(e.url)
    }

    fun text(context: Context, subject: String, text: String) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(i, "Share"))
    }

    fun file(context: Context, uri: Uri, type: String, subject: String) {
        val i = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, subject).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // With ClipData the share sheet shows the file's name (not the MediaStore number) and grants read access.
        i.clipData = android.content.ClipData.newUri(context.contentResolver, subject, uri)
        context.startActivity(Intent.createChooser(i, "Send the file"))
    }

    /** One podcast as an OPML file, which any podcast app can import. */
    fun opml(context: Context, s: Show) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, safeName(s.title).ifEmpty { "podcast" } + ".opml")
        f.writeText(Opml.export(listOf(s)))
        file(context, FileProvider.getUriForFile(context, context.packageName + ".files", f), "text/x-opml", s.title)
    }
}
