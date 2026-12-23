# Pod Downloader – user guide

Pod Downloader finds podcasts, downloads their episodes to the phone and keeps them tidy. It doesn't play
anything: play the episodes with **Nextcloud Player** (or any player). Audio and video podcasts both work.

## Adding a podcast

Tap **＋ Add**, then either:

- **search** by name, host or topic (Apple's podcast directory, which lists nearly every podcast,
  Podbean ones included), or
- **paste an address**: the podcast's feed (RSS), or its web page, e.g. `https://name.podbean.com` – the app
  finds the feed on the page, or
- **share** a podcast link to Pod Downloader from another app or the browser.

Under each result: its author, category and feed address (e.g. `anchor.fm/s/1044e334c/podcast/rss`). Apple sometimes lists
one podcast twice under different IDs; the second is marked **⚠ same feed as no. 1** – they are the same
podcast, so either one is fine. **Touch and hold** a result for its **Feed details**.

Tap a result to see its episodes, then **Subscribe**. The newest episode starts downloading straight away.

You can also download single episodes without subscribing first: tap **⬇** on an episode. The podcast is then
added with automatic downloads off.

**Moving from Podbean (or another app):** export your subscriptions there as an OPML file, then
**⋮ → Import subscriptions (OPML)…**. **⋮ → Export subscriptions (OPML)…** saves yours, as a backup or for
another app.

## Where episodes are saved

In a **Podcasts** folder, one sub-folder per podcast, e.g. `Podcasts/The Rest Is History/2026-12-16 Episode title.mp3`.
The date at the front keeps them in order by name.

- Choose the phone or an SD card in **⋮ → Settings and storage…** (affects new downloads only).
- Video episodes may go to `Movies/Podcasts/<podcast>` if Android doesn't allow videos in `Podcasts`.
- In **Nextcloud Player**: *⋮ → Go to recently added on phone* lists the newest downloads, and *Folders with
  media* shows the Podcasts folders. *⋮ → Open Nextcloud Player* here opens it.

## New episodes

Four times a day – at about 6:00, 10:00, 15:00 and 20:00 (Android may hold a check back a little to save
battery) – on Wi-Fi only unless you change it in Settings, the app checks every podcast and downloads new
episodes of podcasts set to download automatically. A notification says what arrived.
**⋮ → Check for new episodes now** checks straight away (and downloads on any network).

Downloads carry on in the background, show their progress in a notification, and continue where they stopped
if the connection drops.

## The main screen

One row per podcast: 🆕 new episodes, how many are on the phone and their size, and what is downloading.
The line at the top shows the current download (tap it for the **Downloads** list: cancel, or try failed ones
again) or, when nothing is running, when the last check was and the free space.

## A podcast's screen

- **Settings**: automatic downloads on/off, how many to keep, **Unsubscribe** (keeping or deleting the files).
- **All / On phone**: show every episode, or only the downloaded ones.
- **Refresh**: check this podcast now.
- Each episode: date, length, size and its state. The button on the right:
  **⬇** download · **✕** cancel · **🗑** delete · **↻** try again.
- Tap an episode for its description, **▶ Play** and **📌 Keep** (pin).
- **Touch and hold** an episode to play it: if it isn't on the phone yet it downloads first, then plays (keep
  the screen open until it's ready).

**Playing** opens the episode in your phone's default player for that type of file. The first time, Android asks
which app to use: pick your player (e.g. **Nextcloud Player**) and tap **Always**. To change it later: Android
Settings → Apps → (the current player) → Open by default → Clear defaults.
- **⋮ → Check for new episodes**: checks this podcast now (the same as ↻ Refresh).
- **⋮ → Share podcast…**: see Sharing, below.
- **⋮ → Feed details**: see below.

## Sharing

Send a podcast or one episode to someone, for example by WhatsApp: **⋮ → Share podcast…** on a podcast's screen,
or tap an episode and press **Share…**. Then pick what to send and the app to send it with.

- **Link that opens in their podcast app** (recommended). A **pod.link** link: when they tap it, a page lists
  podcast apps (Spotify, Apple Podcasts, Pocket Casts, Podbean, AntennaPod, Podcast Addict …); they pick theirs
  and it opens the podcast, or that exact episode. Podlink remembers their choice for next time. The message also
  has the RSS feed address and the website or episode page.
- **RSS feed address only** / **Episode RSS details**: the feed address (for "add by URL" in any podcast app);
  for an episode also its ID in the feed and the audio file's address.
- **Podcast website**, **Episode web page**, **Direct audio link**: just that address.
- **Subscription file (OPML)**: a small file that podcast apps can import.
- **Send the downloaded file**: the audio or video file itself (only for episodes on the phone).

**When someone sends you a link from Pod Downloader** (you have Pod Downloader too):

- Easiest: allow pod.link links to open here, once: **⋮ → Open shared pod.link links here…** → **Open
  settings** → **Add link** → tick **pod.link** and **www.pod.link**. Then tapping the link (e.g. in WhatsApp)
  opens Pod Downloader on that podcast, or on that exact episode, ready to subscribe, download or play.
- Or share the message to Pod Downloader (touch and hold the message → Share → Pod Downloader): it uses the
  pod.link or RSS address in it.
- Or copy the **RSS feed** address into **＋ Add**.

Notes: Spotify is in the list only if the podcast is on Spotify too. **Podbean** in that list currently opens a
"page not found" (Podlink's Podbean link is out of date, Dec 2026): Podbean users can add the podcast with the
**RSS feed** address that is in the same message. A podcast that Apple Podcasts doesn't list
gets a working link too (links are made from the feed address). A few feeds give their episodes no ID; then the
link opens the podcast, not the episode.

## Feed details

To tell two podcasts with the same name apart, or to find out why a feed misbehaves. Open it with
**⋮ → Feed details** on a podcast's screen, or by touching and holding a search result.

- **Apple Podcasts directory**: every Apple listing of this feed in your last search – Apple ID, its page,
  Apple's own episode count (often a little out of date), and the feed address Apple gives.
- **Reading the feed**: the address asked for, any web page or redirects on the way, the final feed address,
  the server's reply, time taken, size, and the server's headers (ETag, Last-Modified, cache…), the host and
  the hosting service (Spotify for Creators, Megaphone, Podbean, Libsyn…).
- **What the feed says**: title, author, owner and email, web site, language, the program that made it,
  categories, its Podcast GUID, the address it calls itself, and whether it says it has **moved**.
- **Episodes**: how many, audio/video, media types, oldest and newest, total and average length, average
  file size, and which servers the files come from.
- **Fingerprints**: short codes such as `9855-8BA5`. Two feeds with the same **Feed address** fingerprint are
  the same feed; the same **Episode list** fingerprint means the same episodes even at different addresses.
- **Your subscription** (if you have one), and the **top of the feed file** as the server sent it.

**Copy all** copies everything as text, to send or keep. Buttons at the end open the feed and the Apple pages
in the browser.

## Statistics

**⋮ → Statistics** shows:

- **Overview** – podcasts (automatic / by hand), episodes in their feeds, episodes on the phone (audio and video,
  size, total listening time), automatic vs hand downloads, pinned, new, waiting and failed.
- **Storage** – where episodes are saved, free space, space used by podcasts, and a bar per podcast.
- **Downloads** – today, last 7 and 30 days and all time (number and size), automatic vs by hand, audio vs
  video, average and fastest speed, largest and average size, failed attempts.
- **Clean-up and deleting** – what the clean-up and you deleted, and the space freed.
- **Checking for new episodes** – last and next automatic check, checks and new episodes in the last 30 days,
  podcasts with feed problems.
- **Podcasts** – for each: episodes, newest episode, how often new ones come out, average length, what is on
  the phone, downloads, settings and last check.
- **Latest downloads** – the last 15, with when, size and how long they took.

The download history is recorded from version 0.2 on.

## Clean-up

Each podcast keeps its latest **N** automatic downloads (10 unless you change it, per podcast in its Settings,
and the default for new ones in **⋮ → Settings and storage**). Older automatic downloads are deleted after new
ones arrive. Never deleted automatically:

- episodes you downloaded by hand (⬇),
- episodes you pinned (📌 Keep).

Delete those with 🗑 when you are done.

## Troubleshooting

| Problem | What to do |
|---|---|
| Nothing downloads automatically | Is the podcast set to download automatically (its Settings)? Automatic downloads wait for Wi-Fi unless you change that in ⋮ → Settings. |
| "⚠ feed: …" on a podcast | The feed couldn't be read (offline, or the podcast moved). Tap Refresh later. |
| A pasted address isn't found | Try the podcast's RSS feed address (most podcast web pages have an RSS link). |
| Deleting asks for permission | The file was made by an earlier install of the app; Android asks you to confirm. |
| "⚠ feed: its posts have no audio or video files" | The address is a newsletter or blog feed (e.g. a Substack `/feed`), whose posts only have a picture. Unsubscribe, and search for the podcast itself – it usually has its own feed (Spotify, Apple…). |
| Two podcasts with the same name | Touch and hold each for **Feed details** and compare the fingerprints. |
| No notifications | Allow notifications for Pod Downloader in Android settings. |
