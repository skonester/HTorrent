<p align="center">
  <img src="images/HTorrent.png" alt="HTorrent logo" width="200">
</p>

# HTorrent

HTorrent is a free, open-source BitTorrent client for Windows and Android, inspired by the discontinued Halite client. It comes in three parts:

- **The Windows app** downloads torrents and magnet links, and searches torrent sites. Its own player, **HTorrentPlayer**, plays video and audio while the torrent is still downloading.
- **The Android app** is a torrent client and download manager in one. It has torrent search, RSS feeds that download new items for you, and a built-in browser.
- **The browser extension** sends magnet links and `.torrent` files from Chrome, Edge, Brave or Vivaldi to the Windows app.

## Download

Every [release](https://github.com/skonester/HTorrent/releases/latest) has these files:

| File | What it is |
| --- | --- |
| `HTorrent-Setup-<version>.exe` | The Windows app's installer |
| `HTorrent-Android-<version>-debug.apk` | The Android app |
| `HTorrent-Extension-Chrome-<version>.zip` | The browser extension, for use with the Windows app |
| `SHA256SUMS.txt` | Checksums for the files above |

**Windows:** run the installer. The app is written in [Blood](https://blood-lang.org), so it needs no Java. It replaces the older Kotlin app if you have that one, and keeps your torrents and settings.

The installer:
- Adds Start menu and optional desktop shortcuts.
- Can register HTorrent as an available handler for `.torrent` files and magnet links. Windows keeps your current defaults; to open those links in HTorrent, choose it in **Default apps**.

Torrents opened from Explorer or the browser go to the running HTorrent window. To remove HTorrent, use **Settings → Apps**.

**Android:** open the APK on your phone, and allow installs from that app when Android asks.
- It is a debug build, and it includes the torrent engine.
- If Android says the app can't be installed over an older version, uninstall the old one first. Each release's debug build can be signed with a different key.

**Browser extension:**
1. Unzip the file.
2. Open your browser's extensions page (`chrome://extensions`, `edge://extensions` and so on) and turn on **Developer mode**.
3. Choose **Load unpacked** and pick the unzipped folder.
4. Start HTorrent once after installing it. The Windows app registers itself with your browsers each time it starts.

**Requirements:**
- **Windows:** 64-bit Windows 10 or 11, and a processor with AVX2, which most PCs made since about 2015 have. HTorrentPlayer uses the Microsoft Edge WebView2 Runtime, which comes with Windows 11 and most up-to-date Windows 10 PCs. If the player reports that it is missing, install it from [Microsoft](https://developer.microsoft.com/microsoft-edge/webview2/).
- **Android:** Android 10 or later. Torrents need an ARM processor (64- or 32-bit), which almost every phone has.
- **Extension:** Chrome 116 or later, or another Chromium browser (Edge, Brave, Vivaldi), and the Windows app.

## The Windows app

### Adding torrents

- **What you can add:** `.torrent` files, magnet links, and web links to `.torrent` files (**Add Magnet** takes both kinds of link). You can also send them from the browser extension, or open them from Explorer.
- **Duplicates:** adding a torrent you already have adds its trackers to the existing one.
- **Choosing files:** download only the files you want.

### Controls and details

- **Controls:** use the toolbar, or right-click a torrent for more:
  - Start, Pause and Stop
  - **Recheck Files**
  - **Open Download Folder**
  - **Copy Magnet Link**
  - **Add Trackers...**
  - **Ask Trackers for More Peers**
- **The All Torrents menu:** controls for every torrent at once.
- **Removing:** removing a torrent keeps its downloaded files.
- **The details pane** has four tabs:
  - **Overview:** progress, upload ratio and seeding time.
  - **Files:** choose files, start streams and play files on a TV.
  - **Trackers:** each tracker's status.
  - **Peers:** who you are connected to, and the web servers a torrent names.

### Peers and sharing

- **Finding peers:** trackers, DHT, peer exchange and local network discovery, over IPv4 and IPv6. UPnP forwards the incoming port on your router.
- **Web seeds:** some torrents, such as Linux systems and Internet Archive items, name web servers that have the same files. HTorrent downloads from those as well as from peers. You can turn this off.
- **One network adapter:** if you use a VPN, choose its adapter in **Settings... → Connection → Network adapter**. Torrents, searches and lists then go through it alone. If the VPN disconnects, they stop instead of using your normal connection, and continue when it is back. Windows still looks up site and tracker names its own way, so keep your VPN's DNS leak protection on.
- **Encryption:** connections to peers can be encrypted. Choose **Off**, **Allow**, **Prefer** or **Require**. Encryption hides the traffic from some providers' filters, but not your address from peers.
- **Queue:** limit how many torrents download or seed at once. The rest wait and start in the list's order.
- **Upload slots:** limit how many peers a torrent uploads to at once. The slots go to the peers that send you the most, and one goes around so new peers get a chance.
- **Extra trackers:** public torrents also ask a few well-known public trackers, plus an optional tracker list that is refreshed daily. Private torrents only use their own trackers.
- **Seeding limits:** stop sharing a finished torrent at an upload ratio or after a number of minutes. If you start it again yourself, it keeps seeding until you pause it.
- **IP blocklist:** give the address of a blocklist and peers in it are never connected. eMule, P2P, CIDR and plain-address lists work, as plain text, gzip or zip. The list is refreshed weekly.

### Search, automation and settings

- **Search:** searches PirateBay, YTS, EZTV, Nyaa, 1337x and the Internet Archive at once, plus your own Jackett or Prowlarr indexers (Torznab). A result downloads with one click, and the same torrent from several sites shows once.
- **Watch folder:** new `.torrent` files saved in a folder you choose are added automatically.
- **Resume:** your torrents come back when you reopen HTorrent, without re-checking files that haven't changed.
- **Settings** has four tabs:
  - **General:** the download folder, speed limits, the watch folder, the player for streams, and whether new or restored torrents start automatically.
  - **Connection:** the incoming port, UPnP, DHT, peer exchange, local network discovery, encryption, connection limits, web seeds and the network adapter.
  - **Torrents:** the queue, upload slots and seeding limits.
  - **Trackers and Blocklist:** public trackers, the tracker list and the IP blocklist.

### Streaming with HTorrentPlayer

1. Double-click a torrent in the list, or select it and click **Files**. Its Files tab opens.
2. Click **Stream** next to a video or audio file.
3. HTorrentPlayer opens and starts playing. HTorrent downloads the part you are watching first. The player shows **BUFFERING** while it waits for data and **PLAYING** once it has enough.

Seeking:
- You can seek anywhere in the video, and HTorrent fetches that part next. The seek bar shows how much has arrived.
- Pressing the arrow keys several times adds up to one jump (for example +15s), so HTorrent re-prioritizes pieces once instead of on every press.
- HTorrentPlayer remembers where you stopped each video and resumes from there.

Player controls:
- **Right-click the video** (or click **⋮** on the control bar) for:
  - playback speed and loop
  - aspect ratio, brightness and other video adjustments
  - fullscreen and picture-in-picture
  - playback stats and the ambilight glow
- **Volume and speed:** scroll over either control to change it.
- **The settings button** changes the accent color, the control bar's look and when it hides.
- **Shortcuts:** press `?` for the keyboard shortcuts.

HTorrentPlayer closes when HTorrent closes. If it can't start, the stream opens in your web browser instead.

To stream in another player, such as VLC, choose its `.exe` in **Settings... → General → Player for streams**. It must be able to open web addresses.

### Playing on a TV

HTorrent can play a file on a Chromecast, a TV with Google Cast built in, or a DLNA TV on your home network.

1. Open a torrent's **Files** tab and click **Cast** next to a video, song or picture. It doesn't have to be finished.
2. Choose your TV. If it isn't in the menu, check that it is on and on the same network, then choose **Look again**.
3. **Pause** and **Stop** are above the torrent list while it plays.

Good to know:
- The TV gets the file from your PC, so keep HTorrent open. Only the TV you chose can fetch it, and only that file.
- If Windows Firewall asks about HTorrent, allow it on private networks. Otherwise the TV can't reach your PC.
- HTorrent sends the file as it is. MP4, WebM and MP3 work best on a Chromecast; what a DLNA TV plays depends on the TV.
- HTorrent has no seek bar or subtitles for the TV yet.

### Supported formats in HTorrentPlayer

HTorrentPlayer plays what Microsoft Edge WebView2 can play. What's inside a file matters more than its extension, so one MKV can play while another doesn't.

| | Plays | Depends on the file or PC | Doesn't play |
| --- | --- | --- | --- |
| **Files** | MP4, M4V, WebM, MP3, M4A, AAC, FLAC, OGG, Opus, WAV | MKV, MOV | AVI, WMV, TS, MPG |
| **Video** | H.264, VP8, VP9, AV1 | H.265 (HEVC) | XviD, DivX, MPEG-2, VC-1 |
| **Audio** | AAC, MP3, Opus, Vorbis, FLAC | AC3, E-AC3 (Dolby Digital) | DTS, TrueHD |

- **H.265** needs a graphics card that can decode it, and may need Microsoft's **HEVC Video Extensions** from the Microsoft Store.
- **No sound?** The video can still play when only its audio isn't supported.
- **FORMAT NOT SUPPORTED** means WebView2 can't play the file. You can stream it in another player instead, or open the file there once it has finished.
- **MP4 with H.264 video and AAC audio** is the safest choice for streaming.

### Where things are stored

| What | Where |
| --- | --- |
| Downloads | `Downloads\HTorrent` in your user folder. Change it in **Settings... → General**. |
| Settings | `%APPDATA%\HTorrent\settings.properties` |
| Torrent list and resume data | `%APPDATA%\HTorrent\session` |
| Torznab indexers, with their API keys | `%APPDATA%\HTorrent\torznab.properties` |
| Downloaded tracker list and blocklist | `tracker-list.txt` and `ipfilter.txt` in `%APPDATA%\HTorrent` |
| Error log | `%APPDATA%\HTorrent\logs\htorrent-errors.log`, created if a startup or background error occurs |
| Player data | `%LOCALAPPDATA%\HTorrent\HTorrentPlayer` |

Uninstalling HTorrent leaves these alone. Up to version 2.0.0 the settings were in `.htorrent` in your user folder; HTorrent moves them the first time a newer version starts.

## The Android app

### Torrents

- **Adding:** magnet links and `.torrent` files, from the browser, from other apps or from Files.
- **Before downloading:** see a torrent's files, filter long lists, and choose to download in order so a video can be watched from the start.
- **Torrent details:**
  - Info, Files, Peers and Trackers tabs, and a map of the pieces.
  - Per-file priorities while downloading.
  - Speed limits, extra trackers, recheck, and copying or sharing the magnet link.
- **Playing and opening:** tap **Play** or **Open** on a finished download, or tap a file in a torrent's **Files** tab. It opens in your phone's default app for that kind of file, such as your video player.
- **Seeding (optional):** with ratio and time limits.
- **Search:** the same sites as the Windows app, including the Internet Archive and your Jackett or Prowlarr indexers.

### Automatic downloads

- **RSS and Atom feeds:** follow them and download new items automatically. Each feed can match include words or a `/pattern/`, and skip exclude words. Feeds are checked every 15 minutes to 12 hours, optionally only on Wi-Fi.
- **Watch folder:** new `.torrent` files saved in a folder you choose are added.
- **IP blocklist:** the same list formats as on Windows.
- **Quick Settings tile:** pause or start everything from the notification shade.

### Other downloads

- **Fast downloads:** up to 32 connections per file, with pause and resume that survive restarts.
- **Queues and scheduling:** downloads wait in a queue, can start at a set time every day, and can be limited to Wi-Fi.
- **Built-in browser:** lists the videos, music and files on a page.
- **Sharing:** in Chrome or another app, choose *Share → Download with HTorrent*.
- **Video and audio from web pages:** saved through yt-dlp and FFmpeg.
- **Where files go:** finished files are saved in *Download/HTorrent*, so the Files app can see them.
- **Privacy:** no account, ads or tracking.

Android limits what apps can do in the background. See [android/README.md](android/README.md) for how that affects downloads, seeding and feeds, and for the full feature list.

## The browser extension

- **Clicked magnet links:** clicking a magnet link on any page sends it to HTorrent. If the Windows app can't be reached, the link opens as it normally would.
- **Downloaded `.torrent` files** go to HTorrent when they finish.
- **Right-click menu:** right-click a magnet or `.torrent` link and choose **Add to HTorrent**.
- **The toolbar popup:**
  - shows whether HTorrent is connected and opens it;
  - adds a pasted link;
  - finds every torrent link on the current page, so you can add the ones you want.
- **Turning it off:** one switch in the popup stops the extension from sending clicked magnets and downloads.
- **Status:** if HTorrent isn't running, it starts. If it can't be reached, the toolbar button shows **!**.

## Building from source

### Windows app

This is in `HTorrent/HTorrentBlood`. You need [Blood 0.0.26](https://github.com/anomalyco/blood/releases/tag/v0.0.26), the [.NET 10 SDK](https://dotnet.microsoft.com/download) for HTorrentPlayer, and [NSIS 3](https://nsis.sourceforge.io/) with `makensis` on your `PATH`. The script looks for Blood in `%LOCALAPPDATA%\Programs\Blood`; if yours is elsewhere, set the `BLOOD` environment variable to the path of `blood.exe`. From the repository root:

```powershell
powershell -ExecutionPolicy Bypass -File HTorrent/HTorrentBlood/build.ps1
```

This makes the app in `HTorrent/HTorrentBlood/build/dist/HTorrent` and the installer `HTorrent/HTorrentBlood/build/installer/HTorrent-Setup-<version>.exe`.

To run the tests, run `blood test` in `HTorrent/HTorrentBlood`.

### Android app

You need JDK 17, the Android SDK (API 35) and Gradle 8.11.1. From the repository root:

```sh
gradle -p android testDebugUnitTest assembleDebug   # APK: android/app/build/outputs/apk/debug/app-debug.apk
```

The torrent engine is a separate native library. Without it, the app builds and runs, but torrents are unavailable. To build it, you need Linux with the Android NDK, Python 3, ninja, pkg-config, autoconf, automake and libtool. Run this before the Gradle build:

```sh
bash scripts/android-torrent-libs.sh arm64 arm
```

The first run compiles libtorrent, Boost and OpenSSL through vcpkg, which can take a couple of hours. Later runs reuse the build. See [native/README.md](native/README.md).

### Browser extension

You need Node.js for the tests and Python 3 for the build:

```sh
cd extension && node --test
python3 scripts/build-extension.py   # build/extension-chrome and build/HTorrent-Extension-Chrome-<version>.zip
```

### Project layout

| Path | Contents |
| --- | --- |
| `HTorrent/HTorrentBlood/src` | The Windows app: windows (`gui.blood`), torrent engine (`engine.blood`, `peers.blood`, `dht.blood`, `web.blood`), encryption (`mse*.blood`), playing on a TV (`cast.blood`), search, and the browser extension's native messaging host |
| `HTorrent/HTorrentBlood/win` | The small part of the Windows app written in C, for Windows features that Blood doesn't cover |
| `HTorrent/HTorrentBlood/player` | HTorrentPlayer, an F# app using [InfiniFrame](https://github.com/InfiniLore/InfiniFrame) (WebView2) |
| `HTorrent/HTorrentBlood/installer` | The NSIS installer script |
| `android` | The Android app (see [android/README.md](android/README.md)) |
| `native` | The libtorrent wrapper the Android app uses |
| `extension` | The browser extension |
| `scripts` | Builds for the extension and the Android torrent engine |

### Releases

The *Build and release* workflow (`.github/workflows/release.yml`) builds all the parts on GitHub Actions, and runs the tests for the Android app and the extension. For the Windows app, it installs the Blood version pinned in the workflow.

- **Pushes to `main`:** a build starts when a push changes `VERSION`, app sources, build scripts or workflows. Once every build succeeds, the workflow publishes the Windows installer, the APK, the extension ZIP and `SHA256SUMS.txt` to the `v<version>` release. If that release already exists, its files are replaced, files that are no longer built are removed, and its tag moves to the new commit.
- **Version tags:** pushing a `v<version>` tag does the same. A tag that doesn't match `VERSION` fails before anything is built.
- **Manual runs:** runs on `main` or a version tag publish a release. Runs on other branches only upload the build artifacts.

To release a new version, change `VERSION`. The Android build and the extension build read it directly. Update these to match:

- `extension/manifest.json`
- in `HTorrent/HTorrentBlood`: `package.blood`, `VERSION` in `src/util.blood`, `TITLE` in `src/main.blood`, the peer ID in `src/engine.blood`, and, for a new major or minor version, the client names in `src/dht.blood` and `src/wire.blood`
- the version fields in `player/HTorrentPlayer.fsproj` and `player/app.manifest`, also in `HTorrent/HTorrentBlood`

## License

HTorrent, including HTorrentPlayer, is free software released under the [GNU General Public License v3.0](LICENSE). You can use, study, share and change it. If you distribute a modified version, it must also be under GPL-3.0, with its source code available.

Copyright © 2026 the HTorrent contributors.

## Third-party source code

HTorrent's own source is available from the matching `v<version>` tag and the **Source code** downloads on the [Releases page](https://github.com/skonester/HTorrent/releases). Source and build information for the Android video and torrent engines is available directly from these upstream projects:

| Component | Source code | Build instructions and patches |
| --- | --- | --- |
| youtubedl-android 0.18.1 (`library` and `ffmpeg`) | [Version 0.18.1](https://github.com/yausername/youtubedl-android/tree/0.18.1) | [FFmpeg instructions](https://github.com/yausername/youtubedl-android/blob/0.18.1/BUILD_FFMPEG.md), [Python instructions](https://github.com/yausername/youtubedl-android/blob/0.18.1/BUILD_PYTHON.md) |
| FFmpeg 7.1.1 | [Source archive](https://www.ffmpeg.org/releases/ffmpeg-7.1.1.tar.xz) | [Termux recipe and patches](https://github.com/termux/termux-packages/tree/8ddd9a7fc8e06330545487d81bb7591cb40f1aa6/packages/ffmpeg) |
| CPython 3.12.11 | [Source archive](https://www.python.org/ftp/python/3.12.11/Python-3.12.11.tar.xz) | [Termux recipe and patches](https://github.com/termux/termux-packages/tree/8ddd9a7fc8e06330545487d81bb7591cb40f1aa6/packages/python) |
| Libraries bundled with FFmpeg and Python | [Termux package recipes at the pinned commit](https://github.com/termux/termux-packages/tree/8ddd9a7fc8e06330545487d81bb7591cb40f1aa6/packages) | Each `build.sh` lists the dependency versions, source URLs, checksums and dependencies; package folders include platform patches. [Build scripts](https://github.com/termux/termux-packages/tree/8ddd9a7fc8e06330545487d81bb7591cb40f1aa6/scripts) |
| libtorrent-rasterbar 2.0.11 | [Version 2.0.11](https://github.com/arvidn/libtorrent/tree/v2.0.11) | [HTorrent native build instructions](native/README.md), [Android build script](scripts/android-torrent-libs.sh) |
| Native engine dependencies, including Boost and OpenSSL | [vcpkg ports at the pinned commit](https://github.com/microsoft/vcpkg/tree/ef7dbf94b9198bc58f45951adcf1f041fcbc5ea0/ports) | Port folders contain source URLs, versions, checksums and patches. [HTorrent native build script](scripts/build-torrent-native.py) |
| yt-dlp (updated by the app) | [Upstream releases and source](https://github.com/yt-dlp/yt-dlp/releases) | Use the release matching the version shown under **Settings → Video engine**. |

The Android app also lists component licenses and source locations under **Settings → About → Open-source licenses**.

## Credits

HTorrent includes code and artwork adapted from these projects, used under their own licenses, all compatible with GPL-3.0:

| Project | Authors | License | Used for | Notice |
| --- | --- | --- | --- | --- |
| [rqbit](https://github.com/ikatson/rqbit) | Igor Katson | Apache-2.0 | Parts of the Windows app's torrent engine: DHT, trackers, local discovery, resume data and streaming | `HTorrent/HTorrentBlood/RQBIT-NOTICE.md` |
| [bloodtorrent](https://github.com/Illyism/bloodtorrent) | Ilias Ism | MIT | The Windows app's torrent engine | `HTorrent/HTorrentBlood/BLOODTORRENT-NOTICE.md` |
| [btorrent](https://github.com/nexxeln/btorrent) | nexxel | MIT, with parts from libtorrent under BSD-3-Clause | The Windows app's encrypted connections, and rules for web seeds | `HTorrent/HTorrentBlood/BTORRENT-NOTICE.md` |
| [Blood](https://github.com/anomalyco/blood) | Anomaly | MIT | The Windows app's language, standard library and window toolkit | `HTorrent/HTorrentBlood/licenses/Blood-LICENSE.txt` |
| [TorrentSearch-Kotlin](https://github.com/DrewCarlson/TorrentSearch-Kotlin) | Andrew Carlson | MIT | Torrent site search | `HTorrent/HTorrentBlood/TORRENTSEARCH-NOTICE.md` |
| [Nexonic Download Manager](https://github.com/Shahrukhalid/nexonic-download-manager) | Shahrukh Khalid | MIT | The Android app and the browser extension, rebranded | `extension/LICENSE-Nexonic.txt`, and `MIT-Nexonic.txt` in the Android app |
| [Dlora](https://github.com/Amitk2108/dlora) | Amit Kumar and the Dlora contributors | GPL-3.0 | Android torrent features (feeds, watch folder, IP blocklist, Internet Archive and Torznab search, torrent details) and their Windows counterparts | `android/DLORA-NOTICE.md` |
| [Halite](https://github.com/Eoinocal/Halite) | Eóin O'Callaghan and contributors | BSL-1.0 | The toolbar icons | `HTorrent/HTorrentBlood/HALITE-NOTICE.md` |
| [InfiniFrame](https://github.com/InfiniLore/InfiniFrame) | InfiniLore | Apache-2.0 | HTorrentPlayer's window | `HTorrent/HTorrentBlood/licenses/InfiniFrame-LICENSE.txt` |
| [Perdanga VSP](https://gitlab.com/perdanga/perdanga-vsp) | PerdangaSoftware | MIT | HTorrentPlayer's interface | `HTorrent/HTorrentBlood/licenses/Perdanga-VSP-LICENSE.txt` |
| [jsoup](https://jsoup.org/) | Jonathan Hedley | MIT | Reading web pages and feeds in the Android app's search and RSS | `jsoup-LICENSE.txt` in the Android app |
| [libtorrent](https://github.com/arvidn/libtorrent) | Arvid Norberg and contributors | BSD-3-Clause | The Android app's torrent engine | `Torrent-engine-NOTICES.txt` in the Android app |
| youtubedl-android, yt-dlp, FFmpeg, CPython | Their authors | GPL-3.0 and others | The Android app's video engine | [Third-party source code](#third-party-source-code) |

The Windows app's license texts are in `HTorrent/HTorrentBlood/licenses`, and are installed with the app.
