# HTorrent: guide for Claude

HTorrent is a GPL-3.0 BitTorrent client by Skonester. It ships three things from one repo, all versioned together:

- a Windows desktop app,
- an Android app,
- a Chrome extension.

The user-facing description is in `README.md`, and Android specifics are in `android/README.md`.

The Windows app is the Blood one. The older Kotlin/Compose desktop app was deleted on 2026-12-30, and the owner doesn't want
it or any JVM desktop code back. The last commit that has it is `867849d`.

## Layout

| Path | What it is |
| --- | --- |
| `VERSION` | The single version (major.minor.patch). The Android build and `scripts/build-extension.py` read it. Other places must be bumped by hand (see below). |
| `HTorrent/HTorrentBlood` | Windows app, in Blood 0.0.26 (no Java) |
| `.../src` | `main.blood`, `gui.blood` (all windows, and the Settings tabs General, Connection, Torrents, Trackers and Blocklist), `app.blood` (what sits between the windows and the engine), `settings.blood`, `search.blood`, `api.blood` (local HTTP API that serves streams), `bridge.blood` and `native.blood` (single instance, Chrome native messaging) |
| `.../src/engine.blood`, `peers.blood`, `dht.blood`, `wire.blood` | The torrent engine, adapted from bloodtorrent (MIT; see `BLOODTORRENT-NOTICE.md`). IPv6, chosen files, limits, the queue, upload slots and the blocklist are HTorrent's own. |
| `.../src/web.blood` | Web seeds. Fetches whole pieces through WinHTTP; address and bad-data rules adapted from btorrent (MIT). |
| `.../src/cast.blood` | Casting to a TV: finds Chromecasts (mDNS) and DLNA TVs (SSDP) and controls them. `api.blood` serves the file to that TV's address only. |
| `.../src/mse*.blood` | Encrypted connections, adapted from btorrent (MIT; see `BTORRENT-NOTICE.md`) |
| `.../win` | C glue for what Blood doesn't cover: `os_win.c` (WinHTTP, the network adapter, the TLS client for Chromecasts), the toolbar bitmap |
| `.../player` | HTorrentPlayer, an F# app (net10.0) built on InfiniFrame/WebView2 |
| `.../installer` | NSIS script |
| `android` | Android app: Kotlin 2.0.21, AGP 8.7.3, Compose Material3, minSdk 29, targetSdk 35. It came from Nexonic Download Manager (MIT), with torrent features adapted from Dlora (GPL-3.0). |
| `android/.../com/htorrent/search` | Torrent search. The Windows app has its own version in `search.blood`. When a site changes, change both. |
| `native` | C++ libtorrent 2.0.11 wrapper with a JSON C ABI over JNI (`libnexonic_torrent.so`). **Only Android uses it**. Actions are documented in `native/README.md`. |
| `extension` | Chrome MV3 extension. It talks to the desktop app through native messaging. |
| `scripts` | `build-extension.py`, `android-torrent-libs.sh`, `build-torrent-native.py` |
| `.github/workflows/release.yml` | Builds and releases everything. See CI below. |

## Desktop engine and Android engine are different

- **Desktop:** has its own Blood engine (`src/engine.blood`).
- **Android:** uses the native libtorrent engine through `torrent/NativeTorrent.kt` with a single shared session (`torrent/TorrentEngine.kt`).

Porting a feature between them means re-implementing it, not sharing code. Moving Android to btorrent (Blood, MIT) is planned but
not started: read `android/BTORRENT-PLAN.md` first.
 The Android-side files most features touch:

- `data/Downloads.kt` (list, queue, seeding)
- `data/Storage.kt` (Settings prefs)
- `service/DownloadService.kt` (foreground dataSync service)
- `service/Automation.kt` (JobScheduler feed and watch-folder checks, auto-add, the Quick Settings tile)
- `feeds/Rss.kt`
- `torrent/IpFilter.kt`
- in `ui/`: `TorrentSettings.kt`, `TorrentDetails.kt`, `FeedsScreen.kt`, `SearchScreen.kt`

## Version bump checklist

1. `VERSION`. Android versionName and versionCode come from it (code = major*10000 + minor*100 + patch), and so does the extension ZIP.
2. `extension/manifest.json` `"version"`.
3. Blood app: `package.blood`, `VERSION` in `src/util.blood`, `TITLE` in `src/main.blood`, the peer ID in `src/engine.blood`
   (`-HTxyz0-`), and the client names in `src/dht.blood` and `src/wire.blood`.
   Those two hold only major.minor (`HT20`, `HTorrent 2.0`), so a patch release leaves them alone.
4. `player/HTorrentPlayer.fsproj`: Version, FileVersion and AssemblyVersion. Also `player/app.manifest`.
5. The `/DVERSION=` comment in `installer/HTorrent.nsi`.

Then search for the old version string to catch leftovers. Exclude `build/`, `bin/`, `obj/` and `node_modules`.

## Building and testing

The local tools on this machine are installed with scoop. Typical locations:

- JDK 17 (Android only): `~/scoop/apps/openjdk17/current`
- .NET 10 SDK: `~/.dotnet` (Program Files\dotnet has runtimes only, so set `DOTNET_ROOT` and `PATH`)
- `makensis`: the scoop shims
- Node 25
- Python: `py` only (no `python3`/`python`)

| Task | Command |
| --- | --- |
| Desktop app and installer | `powershell -ExecutionPolicy Bypass -File HTorrent/HTorrentBlood/build.ps1` (Blood in `%LOCALAPPDATA%\Programs\Blood`, .NET 10 SDK, makensis). Output: `HTorrentBlood/build/installer/HTorrent-Setup-<version>.exe`. Takes about a minute. |
| Desktop tests | `blood test` in `HTorrent/HTorrentBlood`. The `ht.engine` tests move small torrents between local engines. |
| Android tests and APK | `gradle -p android --no-daemon testDebugUnitTest assembleDebug` with JDK 17 and **Gradle 8.11.1** (the Android project has no wrapper) |
| Extension | `cd extension && node --test`, then `py scripts/build-extension.py` (output in `build/`) |
| Native C++ | CI builds it with vcpkg and the NDK; you can't build it locally. To syntax-check, run `g++ -std=c++17 -fsyntax-only` against libtorrent 2.0.11 and Boost headers. |

Gotchas:

- **The local APK has no torrent engine.** `libnexonic_torrent.so` exists only in CI builds, so on-device torrent testing needs the CI APK. Unit tests don't need it.
- **Debug APK signing changes every run.** CI signs debug APKs with a fresh key each time, so an update over an existing install fails until the user uninstalls first. A committed debug keystore would fix this, but it was deliberately not done, because anyone could then sign updates.
- **Smoke-testing the desktop app:** set `HTORRENT_HOME=<scratch dir>` and `HTORRENT_OFFLINE=1`. Without them it uses the real `%APPDATA%\HTorrent`, registers the native host and goes online.
- **`blood test <namespace>` also runs every test that depends on it.** `blood test ht.dht` runs the `ht.engine` transfer tests too. To run one test, use `blood test -k "<its name>"`, and add `--list` to see what would run.
- **The desktop app's graphics card.** `win/os_win.c` defines `CreateDXGIFactory2` so that Blood's `ui` library draws on a card that has a screen. Without it, a PC with two cards shows an empty window for about three seconds. The wrapper passes on only what Blood 0.0.26 uses, so check it when Blood is updated.
- **The network adapter setting must cover everything.** A new socket or HTTP request in the desktop app has to go through `src/net.blood` (`Way`) or `ht.os`'s HTTP functions, or it leaks past the user's VPN. Only casting is exempt, and it reaches the local network only (`Reach.Lan`).
- **Not in the desktop engine on purpose:** proxies (the adapter setting covers VPN users). uTP is wanted later; it needs real transfer tests.
- **Translations fall back to English.** New Android UI strings can be English-only: `tr()` falls back to English, and `TranslationsTest` only checks keys that are in en.json.
- **Android 12+ background limit.** Background jobs cannot start the foreground service. `DownloadService.start` wraps this in runCatching, so auto-added items begin when the app is next opened.

## CI (`release.yml`)

There are five jobs: version, desktop (Blood), extension, android and release.

- **Trigger:** a push to `main` (on the listed paths) or a `v*` tag.
- **On `main`:** the release job force-moves the tag `v$VERSION` and publishes the GitHub release.
- **Asset names the release checks for:**
  - `HTorrent-Setup-$VERSION.exe`
  - `HTorrent-Extension-Chrome-$VERSION.zip`
  - `HTorrent-Android-$VERSION-debug.apk`
- **Leftover assets:** after publishing, the release job deletes any file on that version's release that this run didn't build.
- **The Android job checks:**
  - the JNI exports `Java_com_htorrent_mobile_torrent_NativeTorrent_{create,call,destroy}`,
  - the package `com.htorrent.mobile.debug`,
  - `versionName='$VERSION-debug'`,
  - the license assets `NOTICES.txt`, `MIT-Nexonic.txt` and `Torrent-engine-NOTICES.txt` (generated).
- **Native cache:** it is keyed on `native/src/**` and related files, so editing `engine.cpp` changes the key. The restore key usually brings back the libtorrent, Boost and OpenSSL builds. A full cold rebuild takes up to about 2 hours, within the 150-minute timeout.
- **Blood in CI:** the desktop job installs the release pinned by `BLOOD_VERSION`, `BLOOD_SHA256` and `BLOOD_COMMIT`, then runs `build.ps1`. Change all three together with `package.lock`. It only builds; it doesn't run `blood test`.
- **Desktop tests** must not need the internet. They use local sockets only. CI doesn't run them, so run them before a release.

## Data locations (desktop)

Everything is under `%APPDATA%\HTorrent`, or `<HTORRENT_HOME>\AppData\Roaming\HTorrent` when that variable is set. Versions up to 2.0.0 used `~/.htorrent`; the app moves that folder over on its first start (`ht_adopt_folder`):

- `settings.properties`
- `session/` (torrent list and resume data)
- `torznab.properties` (indexer API keys, in plain text)
- `tracker-list.txt` (refreshed daily)
- `ipfilter.txt` (refreshed weekly)
- `watch-seen.txt`
- `logs/htorrent-errors.log`
- `instance.lock` (the single-instance bridge)

## Licensing and attribution

Keep these up to date whenever code is adapted from another project:

- Everything is GPL-3.0.
- **Dlora** (`c:\Users\admin\Documents\GitHub\dlora`, GPL-3.0) is the source of the Android torrent features. Record what was adapted in `android/DLORA-NOTICE.md` and in the README's Credits.
- Other notices:
  - Nexonic (the Android app and extension, MIT): `extension/LICENSE-Nexonic.txt` and the Android app's `MIT-Nexonic.txt`. There is no `NEXONIC-NOTICE.md`; link to those files instead.
  - in `HTorrent/HTorrentBlood`: `BLOODTORRENT-NOTICE.md`, `BTORRENT-NOTICE.md`, `RQBIT-NOTICE.md`, `TORRENTSEARCH-NOTICE.md`, `HALITE-NOTICE.md`, with the license texts in `licenses/`
  - `android/app/src/main/assets/licenses/NOTICES.txt` and the license files next to it
- Known gap: the Android NOTICES list doesn't name libtorrent, Boost or OpenSSL. Those notices ship in `Torrent-engine-NOTICES.txt`.
- Not ported from Dlora on purpose: its Lightning browser, ad blocking, app lock, FTP, user scripts and the Room database.
- Dlora header rule (GPL-3.0 §5(a)): every file adapted from Dlora carries a two-line header naming Dlora, its
  copyright ("Copyright (C) 2026 Amit Kumar and the Dlora contributors") and "Modified for HTorrent by Skonester on
  <date>". When you adapt more Dlora code, add that header, update the date, and add the file to the table in
  `android/DLORA-NOTICE.md`.

## Working style for this repo

- The owner prefers that you keep going without stopping for questions, and choose sensible defaults.
- Don't commit unless asked.
- Before handing work over, run the relevant tests and builds listed above, and say plainly what couldn't be verified locally (the native C++ build, on-device behaviour).
