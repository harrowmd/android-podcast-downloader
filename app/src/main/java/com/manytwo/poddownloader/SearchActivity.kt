package com.manytwo.poddownloader

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search Apple's podcast directory, or open a feed / web address (typed, pasted or shared to the app). */
class SearchActivity : AppCompatActivity() {
    private lateinit var input: EditText
    private lateinit var info: TextView
    private var results = listOf<Directory.Result>()
    private var job: Job? = null
    private val adapter = RowAdapter(onClick = { r ->
        val res = result(r.key) ?: return@RowAdapter
        Store.showByFeed(res.feedUrl)?.let { ShowActivity.open(this, it.id); return@RowAdapter }
        ShowActivity.preview(this, res.feedUrl, res.title, res.image)
    }, onLong = { r ->
        result(r.key)?.let { FeedInfoActivity.open(this, it.feedUrl, Store.showByFeed(it.feedUrl)?.id) }
    })

    /** Rows are keyed by Apple ID: Apple sometimes lists one feed more than once. */
    private fun key(i: Int, r: Directory.Result) = if (r.appleId > 0) "a${r.appleId}" else "i$i"
    private fun result(key: String) = results.withIndex().firstOrNull { key(it.index, it.value) == key }?.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val screen = Screen(this, "Add podcast", back = true)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), 0, dp(8), 0)
        }
        input = EditText(this).apply {
            hint = "Search, or paste a feed or web address"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, a, ev ->
                if (a == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { go(); true } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(MaterialButton(this).apply { text = "Search"; setOnClickListener { go() } })
        screen.root.addView(row)
        info = TextView(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8)); alpha = 0.8f
            text = "Search by podcast name, host or topic. Podbean podcasts are listed too.\n\n" +
                "You can also paste the podcast's feed address, or its web page (e.g. name.podbean.com), " +
                "or share a link to Pod Downloader from another app.\n\n" +
                "Touch and hold a result for its feed details."
        }
        screen.root.addView(info)
        screen.list.adapter = adapter
        screen.addList()
        input.requestFocus()
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /**
     * Shared text: a link opens that podcast (a pod.link link or the "RSS feed:" line of a message shared by
     * Pod Downloader is preferred); anything else is searched for. A tapped pod.link link (VIEW) opens directly.
     */
    private fun handleShare(i: Intent?) {
        if (i?.action == Intent.ACTION_VIEW) {
            val u = i.dataString ?: return
            input.setText(u); ShowActivity.preview(this, u, "", ""); finish(); return
        }
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = PodLink.pick(text)
        if (url != null) {
            input.setText(url)
            // The message's RSS line goes along: used if a pod.link link's Apple ID can't be looked up.
            startActivity(Intent(this, ShowActivity::class.java).putExtra("feed", url).putExtra("title", "")
                .putExtra("image", "").putExtra("rss", PodLink.rssLine(text)))
        } else {
            input.setText(text.trim()); go()
        }
    }

    private fun go() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        // A web or feed address: open it directly.
        if (q.startsWith("http://") || q.startsWith("https://") || (' ' !in q && Regex("^[\\w.-]+\\.[a-z]{2,}(/.*)?$").matches(q))) {
            ShowActivity.preview(this, q, "", "")
            return
        }
        info.isVisible = true
        info.text = "Searching…"
        job?.cancel()
        job = lifecycleScope.launch {
            results = try { withContext(Dispatchers.IO) { Directory.search(q) } } catch (e: Exception) {
                info.text = "Search failed: ${e.message}"
                return@launch
            }
            info.isVisible = results.isEmpty()
            info.text = "Nothing found for “$q”."
            render()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        adapter.submitList(results.mapIndexed { i, r ->
            val subscribed = Store.showByFeed(r.feedUrl) != null
            val first = results.indexOfFirst { FeedInfoActivity.norm(it.feedUrl) == FeedInfoActivity.norm(r.feedUrl) }
            Row(key(i, r), r.title, listOf(r.author, r.genre).filter { it.isNotEmpty() }.joinToString(" · ") +
                "\n" + r.feedUrl.substringAfter("://"),
                listOfNotNull(
                    if (first < i) "⚠ same feed as no. ${first + 1}" else null,
                    if (subscribed) "✓ added" else null,
                    if (!subscribed && r.count > 0) "${r.count} episodes" else null,
                    if (!subscribed && r.latest.isNotEmpty()) "latest ${r.latest}" else null).joinToString(" · "),
                image = r.image)
        })
    }
}
