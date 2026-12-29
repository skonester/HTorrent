# HTorrent: guide for Claude

HTorrent is a GPL-3.0 BitTorrent client by Skonester. It ships three things from one repo, all versioned together:

- a Windows desktop app,
- an Android app,
- a Chrome extension.

The user-facing description is in `README.md`, and Android specifics are in `android/README.md`.

## Layout

| Path | What it is |
| --- | --- |
| `VERSION` | The single version (major.minor.patch). The Android build and `scripts/build-extension.py` read it. Other places must be bumped by hand (see below). |
| `HTorrent/HTorrentCompose` | Desktop app: Kotlin 1.9.24, Compose Desktop 1.6.11 (Material, **not** Material3), JDK 21, Gradle wrapper 9.5.1 |
| `.../src/main/kotlin` | UI and app logic: `Main.kt`, `SearchWindow.kt`, `SettingsDialog.kt` (Swing tabs General/Torrents), `Indexers.kt` (Torznab list), `AppSettings.kt`, `TorrentEngine.kt` (bridge UI ↔ engine), `HttpApi`, `InstanceBridge.kt` |
| `.../com/htorrent/engine` | The desktop's **own pure-Kotlin torrent engine**, adapted from rqbit: `Session`, `ManagedTorrent`, `Trackers`, `Dht`, `PeerConnection`, `LocalDiscovery`/UPnP, `IpBlocklist` |
| `.../com/htorrent/search` | Search: `TorrentSearch.kt` (java.net.http), `Sources.kt` (Internet Archive and Torznab) |
| `HTorrent/HTorrentBlood` | Native replacement for the desktop app, in Blood 0.0.26 (no Java). CI releases it next to the Compose app, as `HTorrent-Blood-Setup-<version>.exe`. It uses the same `%APPDATA%\HTorrent` files. It reuses the Compose folder's player, NSIS script and notices. Its torrent engine (`src/engine.blood`, `peers.blood`, `dht.blood`) is adapted from bloodtorrent (MIT; see `BLOODTORRENT-NOTICE.md`), with IPv6, chosen files, limits and the blocklist added. |
| `HTorrent/HTorrentCompose/launcher` | .NET 10 `HTorrent.exe` stub that starts the jpackage runtime. It also acts as the Chrome native-messaging host (`NativeHost.cs`). The extension's "Connected to HTorrent x.y.z" comes from this assembly's version. |
| `HTorrent/HTorrentCompose/player` | HTorrentPlayer, an F# app (net10.0) built on InfiniFrame/WebView2 |
| `HTorrent/HTorrentCompose/installer` | NSIS script |
| `HTorrent/HTorrentCompose/bin` | Editor copies of the sources. Git tracks them, but no build uses them. Ignore it, and don't edit there. |
| `android` | Android app: Kotlin 2.0.21, AGP 8.7.3, Compose Material3, minSdk 29, targetSdk 35. It came from Nexonic Download Manager (MIT), with torrent features adapted from Dlora (GPL-3.0). |
| `android/.../com/htorrent/search` | Search code shared in spirit with desktop: `Json.kt`, `Providers.kt` and `Sources.kt` are copies, and `TorrentSearch.kt` differs (HttpURLConnection). When one side changes, keep the copies in step. |
| `native` | C++ libtorrent 2.0.11 wrapper with a JSON C ABI over JNI (`libnexonic_torrent.so`). **Only Android uses it**. Actions are documented in `native/README.md`. |
| `extension` | Chrome MV3 extension. It talks to the desktop app through native messaging. |
| `scripts` | `build-extension.py`, `android-torrent-libs.sh`, `build-torrent-native.py` |
| `.github/workflows/release.yml` | Builds and releases everything. See CI below. |

## Desktop engine and Android engine are different

- **Desktop:** has its own Kotlin engine (`com.htorrent.engine`).
- **Android:** uses the native libtorrent engine through `torrent/NativeTorrent.kt` with a single shared session (`torrent/TorrentEngine.kt`).

Porting a feature between them means re-implementing it, not sharing code. The Android-side files most features touch:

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
3. Desktop window title in `src/main/kotlin/Main.kt` ("HTorrent vX.Y.Z").
4. `launcher/HTorrent.Launcher.csproj` and `player/HTorrentPlayer.fsproj`: Version, FileVersion and AssemblyVersion. Also `player/app.manifest`.
5. The `/DVERSION=` comment in `installer/HTorrent.nsi`.
6. Desktop engine: the peer ID in `engine/Session.kt` (`-HTxyz0-`) and the User-Agent in `engine/Trackers.kt`.
7. Blood app: `package.blood`, `VERSION` in `src/util.blood` and `TITLE` in `src/main.blood`.

Then search for the old version string to catch leftovers. Exclude `build/`, `bin/`, `obj/` and `node_modules`.

## Building and testing

The local tools on this machine are installed with scoop. Typical locations:

- JDK 17 and JDK 21: `~/scoop/apps/openjdk17/current`, `~/scoop/apps/openjdk21/current`
- .NET 10 SDK: `~/.dotnet` (Program Files\dotnet has runtimes only, so set `DOTNET_ROOT` and `PATH`)
- `makensis`: the scoop shims
- Node 25
- Python: `py` only (no `python3`/`python`)

| Task | Command |
| --- | --- |
| Desktop tests | `cd HTorrent/HTorrentCompose && ./gradlew test` (JDK 21) |
| Desktop installer | `./gradlew packageInstaller` (needs JDK 21, .NET 10 SDK, makensis). Output: `build/installer/HTorrent-Setup-<version>.exe`. Takes about 2 minutes. |
| Blood desktop app and installer | `powershell -ExecutionPolicy Bypass -File HTorrent/HTorrentBlood/build.ps1` (Blood in `%LOCALAPPDATA%\Programs\Blood`, .NET 10 SDK, makensis). Output: `HTorrentBlood/build/installer/HTorrent-Blood-Setup-<version>.exe` |
| Blood desktop tests | `blood test` in `HTorrent/HTorrentBlood`. The `ht.engine` tests move small torrents between local engines. |
| Android tests and APK | `gradle -p android --no-daemon testDebugUnitTest assembleDebug` with JDK 17 and **Gradle 8.11.1** (the Android project has no wrapper) |
| Extension | `cd extension && node --test`, then `py scripts/build-extension.py` (output in `build/`) |
| Native C++ | CI builds it with vcpkg and the NDK; you can't build it locally. To syntax-check, run `g++ -std=c++17 -fsyntax-only` against libtorrent 2.0.11 and Boost headers. |

Gotchas:

- **The local APK has no torrent engine.** `libnexonic_torrent.so` exists only in CI builds, so on-device torrent testing needs the CI APK. Unit tests don't need it.
- **Debug APK signing changes every run.** CI signs debug APKs with a fresh key each time, so an update over an existing install fails until the user uninstalls first. A committed debug keystore would fix this, but it was deliberately not done, because anyone could then sign updates.
- **Don't launch the real desktop app for a smoke test.** `build/dist/HTorrent/HTorrent.exe` uses your real `%APPDATA%\HTorrent`, and the launcher registers the native host. Instead, run `build/dist/HTorrent/runtime/HTorrent.exe` with `HTORRENT_HOME=<scratch dir>` under `timeout`. The bundled runtime has no java.exe.
- **Smoke-testing the Blood app:** set `HTORRENT_HOME=<scratch dir>` and `HTORRENT_OFFLINE=1`, so it leaves the real `%APPDATA%\HTorrent` and the network alone.
- **`blood test <namespace>` also runs every test that depends on it.** `blood test ht.dht` runs the `ht.engine` transfer tests too. To run one test, use `blood test -k "<its name>"`, and add `--list` to see what would run.
- **The Blood app's graphics card.** `win/os_win.c` defines `CreateDXGIFactory2` so that Blood's `ui` library draws on a card that has a screen. Without it, a PC with two cards shows an empty window for about three seconds. The wrapper passes on only what Blood 0.0.26 uses, so check it when Blood is updated.
- **Translations fall back to English.** New Android UI strings can be English-only: `tr()` falls back to English, and `TranslationsTest` only checks keys that are in en.json.
- **Android 12+ background limit.** Background jobs cannot start the foreground service. `DownloadService.start` wraps this in runCatching, so auto-added items begin when the app is next opened.

## CI (`release.yml`)

There are six jobs: version, desktop (Kotlin), desktop-native (Blood), extension, android and release.

- **Trigger:** a push to `main` (on the listed paths) or a `v*` tag.
- **On `main`:** the release job force-moves the tag `v$VERSION` and publishes the GitHub release.
- **Asset names the release checks for:**
  - `HTorrent-Setup-$VERSION.exe`
  - `HTorrent-Blood-Setup-$VERSION.exe`
  - `HTorrent-Extension-Chrome-$VERSION.zip`
  - `HTorrent-Android-$VERSION-debug.apk`
- **The Android job checks:**
  - the JNI exports `Java_com_htorrent_mobile_torrent_NativeTorrent_{create,call,destroy}`,
  - the package `com.htorrent.mobile.debug`,
  - `versionName='$VERSION-debug'`,
  - the license assets `NOTICES.txt`, `MIT-Nexonic.txt` and `Torrent-engine-NOTICES.txt` (generated).
- **Native cache:** it is keyed on `native/src/**` and related files, so editing `engine.cpp` changes the key. The restore key usually brings back the libtorrent, Boost and OpenSSL builds. A full cold rebuild takes up to about 2 hours, within the 150-minute timeout.
- **Blood in CI:** the desktop-native job installs the release pinned by `BLOOD_VERSION`, `BLOOD_SHA256` and `BLOOD_COMMIT`, then runs `build.ps1`. Change all three together with `package.lock`. It only builds; it doesn't run `blood test`.
- **Desktop tests** must not need the internet. They use local sockets only.

## Data locations (desktop)

Everything is under `%APPDATA%\HTorrent`, or `<HTORRENT_HOME>\AppData\Roaming\HTorrent` when that variable is set. Versions up to 2.0.0 used `~/.htorrent`; both apps move that folder over on their first start (`DataFolder.kt`, `ht_adopt_folder`):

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
  - `RQBIT-NOTICE.md`
  - `TORRENTSEARCH-NOTICE.md`
  - `HALITE-NOTICE.md`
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
