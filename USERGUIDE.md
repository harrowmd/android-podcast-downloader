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

Once a day (on Wi-Fi only, unless you change it in Settings) the app checks every podcast and downloads new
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
- Tap an episode for its description and **📌 Keep** (pin).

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
| No notifications | Allow notifications for Pod Downloader in Android settings. |
