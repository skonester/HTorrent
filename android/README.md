# HTorrent for Android

A rebranded copy of the Android app from [Nexonic Download Manager](https://github.com/Shahrukhalid/nexonic-download-manager) by Shahrukh Khalid, used under the MIT License ([MIT-Nexonic.txt](app/src/main/assets/licenses/MIT-Nexonic.txt)).

Native Android app (Kotlin, Jetpack Compose), Android 10 or later. Its download rules come from Nexonic.

## What it does

- **Torrents:** magnet links and .torrent files (from the browser, shared from other apps, or opened from Files). See a torrent's files before anything downloads, filter long file lists, and download in order to watch a video from the start. Every piece is checked before the files go to *Download/HTorrent*. All torrents run in one engine session, so magnet links find their files faster after the first one.
- **Torrent details:** progress, speeds, seeds and peers, a map of the pieces, and Info, Files, Peers and Trackers tabs. Skip a file or put it first while it downloads. Copy the magnet link or hash, save the .torrent file, set this torrent's speed limits, add trackers, check the files again, or ask for more peers now.
- **Opening finished downloads:** **Play** or **Open** on a finished download, on its notification and in a torrent's Files tab opens the file in the phone's default app for it, such as your video player. For a torrent with several files, the button opens the largest video, or else the largest song or the largest file.
- **Seeding (optional):** keep sharing finished torrents until an upload ratio or a time limit (Settings → Torrents), with an upload limit for all torrents.
- **Torrent search:** searches PirateBay, YTS, EZTV, Nyaa, 1337x (the same sources as the Windows app), the Internet Archive and your own Jackett or Prowlarr indexers (Torznab) at once. The same torrent from several sources shows once.
- **Torrent settings:** DHT, router port forwarding (UPnP, NAT-PMP), encryption, connections per torrent, extra public trackers for public torrents and an optional tracker list.
- **IP blocklist:** give the address of a blocklist (eMule, P2P, CIDR or plain addresses; plain text, gzip or zip) and peers in it are never connected. It is refreshed weekly.
- **RSS feeds:** follow RSS or Atom feeds (from the search screen or Settings → Torrents). Each feed can download new items automatically when they match its include words or a `/pattern/` and none of its exclude words. Checks every 15 minutes to 12 hours, optionally on Wi-Fi only. At most 10 items are added per feed check.
- **Watch folder:** pick a folder (Settings → Torrents), and new .torrent files saved in it are added.
- **Quick Settings tile:** pause everything, or start everything, from the notification shade.
- **Share a magnet link** from a torrent's menu.
- **Fast downloads:** up to 32 connections per file. A connection that finishes takes over half of the largest part still downloading.
- **Pause and resume**, also after the app or the phone restarts. A file that changed on the server is downloaded again instead of mixed up. Expired links can be refreshed.
- **Built-in browser** with an address bar, back/forward and search. Downloads started on a page open the download window (name, size, type, whether it can resume). Long-press a link or image to download it. **Found on this page** lists the videos, music and files on the page, with their quality labels when the page names them.
- **Share from any browser:** in Chrome or another app, *Share → Download with HTorrent*. Web links can also be opened with HTorrent.
- **Queues:** several downloads at a time (1–6), others wait their turn. *Later* keeps a download for the scheduler or *Start all*.
- **Scheduler:** start downloads kept for later at a set time every day.
- **Background downloads** with a progress notification and *Pause all*; a notification when each file is done.
- **Wi-Fi only**, speed limit, retries, logins (user name and password), batch patterns like `file[01-50].jpg`, several links pasted at once.
- **Files:** finished files go to *Download/HTorrent* (by type: Video, Music, Documents…), visible in the Files app. Open, share or delete them from the app.
- **List:** All / Unfinished / Finished, filter by type, search, and per-download details with each connection's progress.
- **Private:** no account, ads or tracking. Cookies and passwords are encrypted with a key held in the Android Keystore, and sent only to their own site (never after a redirect to another site or from https to http). Third-party cookies are blocked in the browser by default. The app is excluded from cloud backup.

## Limits on Android

- Chrome for Android does not run desktop extensions. Use the built-in browser, or *Share → Download with HTorrent* from Chrome.
- Video pages (YouTube, Facebook, Instagram, TikTok and 1,000+ sites) go through the video engine: yt-dlp with Python and ffmpeg, from [youtubedl-android](https://github.com/yausername/youtubedl-android). It updates yt-dlp once a day (Settings → Video engine). The engine is about 50 MB for each processor type. A release has one APK, `HTorrent-Android-<version>-debug.apk`, which carries the engine for 64-bit ARM, 32-bit ARM and x86_64 (emulators), so it is over 200 MB. The torrent engine is included for ARM only, so torrents don't work on x86_64.
- Copy-protected video is never supported.
- Seeding runs while HTorrent's download service runs. If Android stops the service, or the phone restarts, seeding continues the next time you open the app. While a torrent seeds, its files are kept twice (in *Download/HTorrent* and in the app's own storage) until seeding stops.
- Feed and watch-folder checks run as a background job. Android 12 and later do not let a background job start the download service, so items it adds may wait until you open the app; a notification lists what was added.
- Android limits background work. Downloads run as a data-sync foreground service. Android 15 may stop it after several hours; downloads then wait and continue when you open the app. Exact scheduled starts need *Alarms & reminders* permission; without it, Android may delay the start or show a notification to tap.

Parts of the torrent code are adapted from [Dlora](https://github.com/Amitk2108/dlora) (GPL-3.0); see [DLORA-NOTICE.md](DLORA-NOTICE.md).

The torrent engine is libtorrent. A move to btorrent, a library written in Blood, is planned; [BTORRENT-PLAN.md](BTORRENT-PLAN.md) says what it takes.

## License

The original Android code is by Shahrukh Khalid and is used here under the MIT License (upstream offers MIT OR
Apache-2.0). The APK also contains [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) with Python and
an FFmpeg built with GPL parts, and the rest of this repository is GPL-3.0, so the APK is distributed under **GPL-3.0**.
The app lists every component, its license and where to get the source under *Settings -> About -> Open-source licenses*
([app/src/main/assets/licenses](app/src/main/assets/licenses)).

Version-specific source links, dependency recipes, patches and build instructions are listed in the root
[README's third-party source section](../README.md#third-party-source-code).

## Build

The *Build and release* GitHub Actions workflow builds a debug APK you can install on a phone and publishes it as
`HTorrent-Android-<version>-debug.apk` alongside the Windows installer and Chrome extension in GitHub Releases.
It builds the torrent engine from source for 64-bit and 32-bit ARM first, so the first run takes much longer than later ones.
The release also includes checksums. Third-party source code is linked in the root README. These CI builds use the separate
`com.htorrent.mobile.debug` application ID; they are not production-signed release builds.

To build locally without the torrent engine (JDK 17, Android SDK, Gradle 8.11):

```bash
gradle -p android testDebugUnitTest assembleDebug
```

The version comes from `VERSION` at the repository root. Release builds (`assembleRelease`, run on its own) make one APK
per processor type instead, for 64-bit ARM and 32-bit ARM, to keep each one smaller. GitHub releases don't include
them. Release builds are signed only when the `HTORRENT_ANDROID_KEYSTORE`,
`HTORRENT_ANDROID_KEYSTORE_PASSWORD`, `HTORRENT_ANDROID_KEY_ALIAS` and `HTORRENT_ANDROID_KEY_PASSWORD` environment variables
are set. Keys are never stored in the repository.
