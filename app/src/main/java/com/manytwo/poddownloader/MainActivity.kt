package com.manytwo.poddownloader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.MenuCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The list of subscribed shows, with what is new, what is on the phone and what is downloading. */
class MainActivity : AppCompatActivity() {
    private lateinit var screen: Screen
    private lateinit var status: TextView
    private lateinit var prefs: Prefs
    private val adapter = RowAdapter(onClick = { r -> ShowActivity.open(this, r.key) })
    private var checking = false

    private val importOpml = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::importFrom) }
    private val exportOpml = registerForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri -> uri?.let(::exportTo) }
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        prefs = Prefs(this)
        Podcasts.channels(this)
        Thread { Podcasts.schedule(applicationContext) }.start()

        screen = Screen(this, "Pod Downloader", back = false)
        screen.addButton("＋ Add") { startActivity(Intent(this, SearchActivity::class.java)) }
        screen.more.isVisible = true
        screen.more.setOnClickListener { v ->
            PopupMenu(this, v).apply {
                menuInflater.inflate(R.menu.main, menu)
                MenuCompat.setGroupDividerEnabled(menu, true)
                setOnMenuItemClickListener { onMenu(it.itemId); true }
                show()
            }
        }
        status = TextView(this).apply {
            textSize = 14f
            setPadding(dp(16), dp(4), dp(16), dp(8))
            setOnClickListener { showDownloads() }
        }
        screen.root.addView(status)
        screen.list.adapter = adapter
        screen.addList()

        if (Build.VERSION.SDK_INT >= 33 && !prefs.askedNotify &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.askedNotify = true
            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycleScope.launch { Store.changes.collect { render() } }
        Podcasts.kick(this)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val shows = Store.shows()
        adapter.submitList(shows.map { s ->
            val eps = synchronized(Store) { Store.episodes(s.id).toList() }
            val on = eps.filter { it.onPhone }
            val fresh = eps.count { it.isNew }
            val running = eps.firstOrNull { it.state == Episode.DOWNLOADING }
            val queued = eps.count { it.state == Episode.QUEUED }
            val failed = eps.count { it.state == Episode.FAILED }
            val parts = mutableListOf<String>()
            if (fresh > 0) parts += "🆕 $fresh new"
            parts += if (on.isEmpty()) "none on phone" else "${on.size} on phone · ${formatSize(on.sumOf { it.size })}"
            if (running != null) parts += "⬇ " + pct(running)
            if (queued > 0) parts += "$queued waiting"
            if (failed > 0) parts += "⚠ $failed failed"
            if (s.lastError != null) parts += "⚠ feed: ${s.lastError}"
            Row(s.id, s.title, listOf(s.author, if (s.autoDownload) "auto" else "manual").filter { it.isNotEmpty() }.joinToString(" · "),
                parts.joinToString(" · "), image = s.image)
        })
        status.text = statusText(shows)
    }

    private fun pct(e: Episode): String {
        val (done, total) = Podcasts.progress[e.id] ?: return "starting"
        return if (total > 0) "${done * 100 / total}%" else formatSize(done)
    }

    private fun statusText(shows: List<Show>): String {
        if (shows.isEmpty()) return "No podcasts yet. Tap ＋ Add to search for one, or ⋮ → Import subscriptions."
        if (checking) return "Checking ${shows.size} podcasts for new episodes…"
        val running = Store.all(Episode.DOWNLOADING).firstOrNull()
        val queued = Store.all(Episode.QUEUED).size
        if (running != null) return "⬇ ${running.second.title} · ${pct(running.second)}" +
            (if (queued > 0) " · $queued more waiting" else "") + "  (tap for downloads)"
        if (queued > 0) return "$queued waiting to download" +
            (if (prefs.wifiOnly) " (automatic ones wait for Wi-Fi)" else "") + "  (tap for downloads)"
        val failed = Store.all(Episode.FAILED).size
        val used = shows.sumOf { Podcasts.used(it) }
        val vol = Storage.current(this)
        return (if (failed > 0) "⚠ $failed downloads failed (tap to see) · " else "") +
            "Checked ${ago(prefs.lastCheck)} · ${formatSize(used).ifEmpty { "nothing" }} saved · ${formatSize(vol.free)} free on ${vol.label.lowercase()}"
    }

    private fun onMenu(id: Int) {
        when (id) {
            R.id.m_check -> checkNow()
            R.id.m_downloads -> showDownloads()
            R.id.m_stats -> startActivity(Intent(this, StatsActivity::class.java))
            R.id.m_player -> openPlayer()
            R.id.m_settings -> showSettings()
            R.id.m_import -> importOpml.launch(arrayOf("*/*"))
            R.id.m_export -> exportOpml.launch("podcasts.opml")
            R.id.m_links -> podLinks()
            R.id.m_help -> startActivity(Intent(this, HelpActivity::class.java))
            R.id.m_about -> showAbout()
        }
    }

    /** Whether tapped pod.link links already open in this app (Android 12+: the user allows it once in Settings). */
    private fun podLinksOn(): Boolean? {
        if (Build.VERSION.SDK_INT < 31) return null
        val st = getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
            ?.getDomainVerificationUserState(packageName) ?: return null
        return st.hostToStateMap["pod.link"] == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_SELECTED
    }

    private fun podLinks() {
        val on = podLinksOn()
        val msg = when (on) {
            true -> "Done: pod.link links that people send you (e.g. by WhatsApp) open in Pod Downloader, " +
                "on the podcast or the exact episode.\n\nTo stop it: Open settings → turn the pod.link links off."
            null -> "When you tap a pod.link link, Android asks which app to open it with: pick Pod Downloader."
            false -> "Links people send you (e.g. by WhatsApp) from Pod Downloader's Share are pod.link links. " +
                "To have them open here, on the podcast or the exact episode:\n\n" +
                "1. Tap Open settings\n2. Tap “Add link” (or “Supported web addresses”)\n" +
                "3. Tick pod.link and www.pod.link\n\nOther links are not affected."
        }
        val b = AlertDialog.Builder(this).setTitle("pod.link links").setMessage(msg).setNegativeButton("Close", null)
        if (on != null) b.setPositiveButton("Open settings") { _, _ ->
            runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }.onFailure { toast("Open Android Settings → Apps → Pod Downloader → Open by default") }
        }
        b.show()
    }

    private fun checkNow() {
        if (checking) return
        checking = true
        render()
        lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { Podcasts.refreshAll(this@MainActivity) }
            checking = false
            render()
            toast(if (n == 0) "No new episodes" else if (n == 1) "1 new episode" else "$n new episodes")
        }
    }

    private fun openPlayer() {
        val i = packageManager.getLaunchIntentForPackage("com.manytwo.ncplayer")
        if (i == null) toast("Nextcloud Player isn't installed") else startActivity(i)
    }

    // --- downloads ---

    private fun showDownloads() {
        val running = Store.all(Episode.DOWNLOADING)
        val queued = Store.all(Episode.QUEUED).sortedBy { it.second.queuedAt }
        val failed = Store.all(Episode.FAILED)
        val text = buildString {
            if (running.isEmpty() && queued.isEmpty() && failed.isEmpty()) append("Nothing is downloading or waiting.")
            for ((s, e) in running) append("⬇ ${pct(e)}  ${e.title}\n    ${s.title}\n\n")
            for ((s, e) in queued) append("• ${e.title}\n    ${s.title}${if (e.auto) " · automatic" else ""}\n\n")
            for ((s, e) in failed) append("⚠ ${e.title}\n    ${s.title}: ${e.error}\n\n")
        }.trim()
        val b = AlertDialog.Builder(this).setTitle("Downloads").setMessage(text).setNegativeButton("Close", null)
        if (failed.isNotEmpty()) b.setPositiveButton("Try failed again") { _, _ ->
            for ((s, e) in failed) { synchronized(Store) { e.state = Episode.NONE }; Podcasts.download(this, s, e) }
        }
        if (running.isNotEmpty() || queued.isNotEmpty()) b.setNeutralButton("Cancel all") { _, _ ->
            for ((s, e) in running + queued) Podcasts.cancel(this, s, e)
        }
        b.show()
    }

    // --- settings ---

    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, dp(12), 0, dp(2)) }.also { box.addView(it) }
        label("Save episodes to (in a Podcasts folder, one sub-folder per show):")
        val vols = Storage.volumes(this)
        val group = RadioGroup(this)
        val current = Storage.current(this).name
        vols.forEachIndexed { i, v ->
            group.addView(RadioButton(this).apply {
                id = 1000 + i
                text = "${v.label} · ${formatSize(v.free)} free of ${formatSize(v.total)}"
                isChecked = v.name == current
            })
        }
        box.addView(group)
        val daily = CheckBox(this).apply { text = "Check for new episodes at 6:00, 10:00, 15:00 and 20:00"; isChecked = prefs.dailyCheck }
        val wifi = CheckBox(this).apply { text = "Automatic checks and downloads on Wi-Fi only"; isChecked = prefs.wifiOnly }
        box.addView(daily); box.addView(wifi)
        label("Episodes to keep for newly added shows (older automatic downloads are deleted):")
        val keep = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.keepDefault.toString()) }
        box.addView(keep)
        val used = Store.shows().sumOf { Podcasts.used(it) }
        box.addView(TextView(this).apply {
            alpha = 0.7f; setPadding(0, dp(12), 0, 0)
            text = "Podcasts use ${formatSize(used).ifEmpty { "nothing" }}. Changing where they are saved affects new downloads only."
        })
        AlertDialog.Builder(this)
            .setTitle("Settings and storage")
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                vols.getOrNull(group.checkedRadioButtonId - 1000)?.let { prefs.volume = it.name }
                prefs.dailyCheck = daily.isChecked
                prefs.wifiOnly = wifi.isChecked
                keep.text.toString().toIntOrNull()?.takeIf { it > 0 }?.let { prefs.keepDefault = it }
                Thread { Podcasts.schedule(applicationContext, force = true) }.start()
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- OPML ---

    private fun importFrom(uri: Uri) {
        val list = try {
            Opml.parse(contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
        } catch (e: Exception) { toast("That isn't an OPML file: ${e.message}"); return }
        val new = list.filter { (_, url) -> Store.showByFeed(url) == null }
        if (new.isEmpty()) { toast(if (list.isEmpty()) "No podcasts in that file" else "You have all of them already"); return }
        AlertDialog.Builder(this)
            .setTitle("Import ${new.size} podcasts")
            .setMessage(new.joinToString("\n") { "• " + it.first } +
                "\n\nNew episodes will download automatically. Also download the newest episode of each now?")
            .setPositiveButton("Yes") { _, _ -> import(new, true) }
            .setNeutralButton("No") { _, _ -> import(new, false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun import(list: List<Pair<String, String>>, newest: Boolean) {
        lifecycleScope.launch {
            var ok = 0; val bad = mutableListOf<String>()
            for ((i, p) in list.withIndex()) {
                status.text = "Adding ${i + 1} of ${list.size}: ${p.first}…"
                try {
                    val f = withContext(Dispatchers.IO) { Feed.fetch(p.second) }
                    Podcasts.subscribe(this@MainActivity, f, autoDownload = true, queueNewest = newest)
                    ok++
                } catch (e: Exception) { bad += p.first }
            }
            render()
            AlertDialog.Builder(this@MainActivity).setTitle("Import")
                .setMessage("Added $ok podcasts." + if (bad.isEmpty()) "" else "\n\nCouldn't read:\n" + bad.joinToString("\n"))
                .setPositiveButton("OK", null).show()
        }
    }

    private fun exportTo(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)!!.use { it.write(Opml.export(Store.shows()).toByteArray()) }
            toast("Saved ${Store.shows().size} podcasts")
        } catch (e: Exception) { toast("Couldn't save: ${e.message}") }
    }

    // --- about / update ---

    private fun showAbout() {
        val tv = TextView(this).apply {
            text = "Pod Downloader\n\nVersion ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})\n" +
                "Built ${BuildConfig.BUILD_TIME}\n\n" +
                "Downloads podcasts to Podcasts/<show> on the phone, for Nextcloud Player (or any player).\n" +
                "Search by Apple's podcast directory.\n\nSource code, downloads and help:\n${Updater.REPO_URL}"
            textSize = 15f
            setPadding(dp(20), dp(10), dp(20), 0)
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)
        }
        AlertDialog.Builder(this).setTitle("About").setView(tv)
            .setPositiveButton("Check for new version") { _, _ -> checkForUpdate() }
            .setNegativeButton("Close", null).show()
    }

    private fun checkForUpdate() {
        toast("Checking GitHub…")
        lifecycleScope.launch {
            val r = try { withContext(Dispatchers.IO) { Updater.latest() } } catch (e: Exception) {
                AlertDialog.Builder(this@MainActivity).setTitle("Check for new version")
                    .setMessage("Couldn't reach GitHub.\n${e.message}").setPositiveButton("OK", null).show()
                return@launch
            }
            val current = BuildConfig.VERSION_NAME
            if (!Updater.newer(r.version, current)) {
                AlertDialog.Builder(this@MainActivity).setTitle("Up to date")
                    .setMessage("You have the latest version ($current).").setPositiveButton("OK", null).show()
                return@launch
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Version ${r.version} is available")
                .setMessage("You have $current. Published ${r.published}.\n\n${r.notes}".trim())
                .setPositiveButton("Install update") { _, _ ->
                    if (r.apkUrl == null) openUrl("${Updater.REPO_URL}/releases/latest") else installUpdate(r.apkUrl)
                }
                .setNeutralButton("Open download page") { _, _ -> openUrl("${Updater.REPO_URL}/releases/latest") }
                .setNegativeButton("Later", null)
                .show()
        }
    }

    private fun installUpdate(url: String) {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setMessage("Android needs your permission for Pod Downloader to install updates.\n\n" +
                    "Turn on “Allow from this source” on the next screen, come back, and tap Install update again.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Cancel", null).show()
            return
        }
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    Updater.download(this@MainActivity, url) { pct -> runOnUiThread { status.text = "Downloading update… $pct%" } }
                }
                Updater.install(this@MainActivity, apk)
            } catch (e: Exception) {
                status.text = "Update download failed: ${e.message}"
            }
        }
    }

    private fun openUrl(u: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
