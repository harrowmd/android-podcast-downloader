package com.manytwo.poddownloader

import android.util.Xml
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/** HTTP for feeds, the directory and downloads. A plain app name as User-Agent: some podcast hosts refuse none. */
object Net {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "PodDownloader/${BuildConfig.VERSION_NAME} (Android)").build())
        }
        .build()

    fun text(url: String): Pair<String, String> {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("the server replied ${r.code}")
            return r.request.url.toString() to r.body!!.string()
        }
    }
}

/** A podcast feed as read from the internet. */
class FeedResult(
    val url: String, val title: String, val author: String, val image: String, val description: String,
    val link: String, val episodes: List<Episode>,
    /** Posts with no audio or video file (e.g. a newsletter feed whose posts only have a picture). */
    val noMedia: Int = 0,
)

/** True if an enclosure is something to listen to or watch, not a picture or web page. */
fun isMedia(url: String, type: String): Boolean {
    val t = type.lowercase().substringBefore(';').trim()
    if (t.startsWith("image/") || t.startsWith("text/") || t == "application/pdf") return false
    val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return ext !in setOf("png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "html", "htm", "pdf", "txt")
}

object Feed {
    private const val ITUNES = "http://www.itunes.com/dtds/podcast-1.0.dtd"

    /**
     * Reads a podcast's RSS feed. If [url] is a web page instead (a podcast's home page, a Podbean page),
     * follows the page's RSS link. Blocking: call off the main thread.
     */
    fun fetch(url: String): FeedResult {
        var u = url.trim()
        if (!u.startsWith("http")) u = "https://$u"
        podbeanFeed(u)?.let { u = it }
        val (finalUrl, body) = Net.text(u)
        if (isFeed(body)) return parse(finalUrl, body)
        val abs = feedLinkIn(finalUrl, body) ?: throw IOException("that address is a web page without a podcast feed")
        val (u2, body2) = Net.text(abs)
        return parse(u2, body2)
    }

    /** True if [body] looks like a feed rather than a web page. */
    fun isFeed(body: String): Boolean {
        val head = body.take(2000).lowercase()
        return "<rss" in head || "<feed" in head || ("<?xml" in head && "<html" !in head)
    }

    /** A web page's RSS link: <link rel="alternate" type="application/rss+xml" href="…">, made absolute. */
    fun feedLinkIn(pageUrl: String, body: String): String? {
        val link = Regex("<link[^>]+>", RegexOption.IGNORE_CASE).findAll(body).map { it.value }
            .firstOrNull { "rss+xml" in it.lowercase() || "atom+xml" in it.lowercase() }
            ?.let { Regex("href=[\"']([^\"']+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            ?.replace("&amp;", "&") ?: return null
        return runCatching { pageUrl.toHttpUrl().resolve(link)?.toString() }.getOrNull() ?: link
    }

    /** Podbean show pages (https://name.podbean.com/…) have their feed at feed.podbean.com/name/feed.xml. */
    fun podbeanFeed(u: String): String? {
        val host = runCatching { u.toHttpUrl().host }.getOrNull() ?: return null
        if (!host.endsWith(".podbean.com")) return null
        val name = host.removeSuffix(".podbean.com")
        if (name in setOf("www", "feed", "mcdn", "m", "api")) return null
        return "https://feed.podbean.com/$name/feed.xml"
    }

    fun parse(url: String, xml: String): FeedResult {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(StringReader(xml))
        var title = ""; var author = ""; var image = ""; var desc = ""; var link = ""; var newUrl = ""
        val eps = mutableListOf<Episode>()
        var noMedia = 0
        var inItem = false
        var inImage = false
        // Item fields
        var iTitle = ""; var iGuid = ""; var iDate = 0L; var iUrl = ""; var iType = ""; var iLen = 0L
        var iDur = 0; var iDesc = ""; var iSummary = ""; var iLink = ""
        var text = StringBuilder()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    text = StringBuilder()
                    val itunes = p.namespace == ITUNES
                    when {
                        p.name == "item" || p.name == "entry" -> {
                            inItem = true
                            iTitle = ""; iGuid = ""; iDate = 0; iUrl = ""; iType = ""; iLen = 0; iDur = 0; iDesc = ""; iSummary = ""; iLink = ""
                        }
                        p.name == "image" && !itunes && !inItem -> inImage = true
                        p.name == "image" && itunes && !inItem && image.isEmpty() ->
                            image = p.getAttributeValue(null, "href").orEmpty()
                        // The first audio or video enclosure; pictures (a post's cover image) are not episodes.
                        p.name == "enclosure" && inItem && iUrl.isEmpty() -> {
                            val u = p.getAttributeValue(null, "url").orEmpty()
                            val t = p.getAttributeValue(null, "type").orEmpty()
                            if (u.isNotEmpty() && isMedia(u, t)) {
                                iUrl = u; iType = t
                                iLen = p.getAttributeValue(null, "length")?.trim()?.toLongOrNull() ?: 0
                            }
                        }
                        // Atom: <link rel="enclosure" href=… type=… length=…>
                        p.name == "link" && inItem && iUrl.isEmpty() && p.getAttributeValue(null, "rel") == "enclosure" -> {
                            val u = p.getAttributeValue(null, "href").orEmpty()
                            val t = p.getAttributeValue(null, "type").orEmpty()
                            if (u.isNotEmpty() && isMedia(u, t)) {
                                iUrl = u; iType = t
                                iLen = p.getAttributeValue(null, "length")?.toLongOrNull() ?: 0
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val t = text.toString().trim()
                    val itunes = p.namespace == ITUNES
                    if (inItem) when (p.name) {
                        "item", "entry" -> {
                            inItem = false
                            if (iUrl.isEmpty()) noMedia++
                            if (iUrl.isNotEmpty()) {
                                val key = iGuid.ifEmpty { iUrl }
                                eps += Episode(sha(key, 16), iTitle.ifEmpty { "Episode" }, iDate, iUrl, iType, iLen, iDur,
                                    (iDesc.ifEmpty { iSummary }).take(6000), iLink, guid = iGuid)
                            }
                        }
                        "title" -> if (!itunes) iTitle = t else if (iTitle.isEmpty()) iTitle = t
                        "guid", "id" -> iGuid = t
                        "pubDate", "published", "date" -> if (iDate == 0L) iDate = parseDate(t)
                        "duration" -> if (itunes) iDur = parseDuration(t)
                        "description" -> if (iDesc.isEmpty()) iDesc = t
                        "encoded" -> if (t.length > iDesc.length) iDesc = t
                        "summary" -> iSummary = t
                        "link" -> if (iLink.isEmpty() && t.isNotEmpty()) iLink = t
                    } else if (inImage) {
                        when (p.name) {
                            "url" -> if (image.isEmpty()) image = t
                            "image" -> inImage = false
                        }
                    } else when (p.name) {
                        "title" -> if (title.isEmpty()) title = t
                        "author" -> if (itunes || author.isEmpty()) author = t
                        "description" -> if (desc.isEmpty()) desc = t
                        "summary" -> if (desc.isEmpty()) desc = t
                        "link" -> if (link.isEmpty() && t.isNotEmpty()) link = t
                        "new-feed-url" -> if (itunes) newUrl = t
                    }
                }
            }
        }
        if (title.isEmpty() && eps.isEmpty()) throw IOException("that address is not a podcast feed")
        return FeedResult(newUrl.ifEmpty { url }, title.ifEmpty { "Podcast" }, author, image, desc.take(6000), link,
            eps.distinctBy { it.id }.sortedByDescending { it.date }, noMedia)
    }

    private val DATE_FORMATS = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, d MMM yyyy HH:mm:ss Z",
        "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z", "EEE, dd MMM yyyy HH:mm:ss", "EEE, dd MMM yyyy",
        "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd",
    )

    fun parseDate(s: String): Long {
        val t = s.trim().replace(Regex("\\s+"), " ")
        for (f in DATE_FORMATS) {
            val d = runCatching { SimpleDateFormat(f, Locale.US).apply { isLenient = true }.parse(t) }.getOrNull()
            if (d != null) return d.time
        }
        return 0
    }

    /** "1:02:03", "62:03" or "3723" → seconds. */
    fun parseDuration(s: String): Int {
        val parts = s.trim().split(':').map { it.trim().substringBefore('.').toIntOrNull() ?: return 0 }
        return parts.fold(0) { acc, n -> acc * 60 + n }
    }
}

/** Apple's podcast directory (free, no key): covers nearly every podcast, Podbean ones included. */
object Directory {
    class Result(val title: String, val author: String, val feedUrl: String, val image: String, val genre: String, val count: Int, val latest: String,
                 val appleId: Long = 0, val page: String = "", val country: String = "", val rating: String = "")

    /** The latest search's results, so Feed details can show every Apple listing of a feed. */
    @Volatile var last: List<Result> = emptyList()

    fun search(term: String): List<Result> {
        val country = Locale.getDefault().country.ifEmpty { "GB" }
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("media", "podcast").addQueryParameter("entity", "podcast")
            .addQueryParameter("limit", "50").addQueryParameter("country", country)
            .addQueryParameter("term", term).build().toString()
        val a = JSONObject(Net.text(url).second).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("feedUrl").isNotEmpty() }.map {
            Result(it.optString("collectionName"), it.optString("artistName"), it.optString("feedUrl"),
                it.optString("artworkUrl600").ifEmpty { it.optString("artworkUrl100") }, it.optString("primaryGenreName"),
                it.optInt("trackCount"), it.optString("releaseDate").take(10),
                it.optLong("collectionId"), it.optString("collectionViewUrl").substringBefore("?"),
                it.optString("country"), it.optString("contentAdvisoryRating"))
        }.also { last = it }
    }
}

/** OPML: the subscription list format every podcast app can export and import. */
object Opml {
    fun parse(xml: String): List<Pair<String, String>> {
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))
        val out = mutableListOf<Pair<String, String>>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name.equals("outline", true)) {
                val url = p.getAttributeValue(null, "xmlUrl") ?: p.getAttributeValue(null, "xmlurl") ?: continue
                val title = p.getAttributeValue(null, "title") ?: p.getAttributeValue(null, "text") ?: url
                out += title to url
            }
        }
        return out.distinctBy { it.second }
    }

    fun export(shows: List<Show>): String {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n<head><title>Pod Downloader subscriptions</title></head>\n<body>\n")
            for (s in shows) append("  <outline type=\"rss\" text=\"${esc(s.title)}\" title=\"${esc(s.title)}\" xmlUrl=\"${esc(s.feedUrl)}\" />\n")
            append("</body>\n</opml>\n")
        }
    }
}
