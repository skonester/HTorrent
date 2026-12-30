# Moving the Android app from libtorrent to btorrent

**Status on 2026-12-30: not started.** The Android app still uses libtorrent 2.0.11. This page says why the move was put
off, what it involves and in which order to do it.

[btorrent](https://github.com/nexxeln/btorrent) is a BitTorrent library written in Blood (MIT). The Windows app already
uses its encryption code; see `HTorrent/HTorrentBlood/BTORRENT-NOTICE.md`.

## Why not yet

Checked with btorrent 0.1.3 and Blood 0.0.26, the version the Windows app is built with:

1. **btorrent doesn't build with our Blood.** It needs exactly Blood 0.0.19, and its README says newer versions don't
   work yet. On 0.0.26, `blood check` stops at six errors in the library: three `cannot_mutate_immutable_borrow`, two
   uses of `std.sync.Mutex.with_try`, which is gone, and one `match` that lacks `NotPermitted`. More may show up behind
   them. Its tests also use `std.bytes.Writer`, which is gone.
2. **32-bit phones would lose torrents.** Blood builds for `aarch64-linux-android` only, not 32-bit ARM. Our APK has the
   torrent engine for both.
3. **btorrent hasn't been tried on Android.** Its own list of platforms is Linux, macOS and Windows.
4. **It is young.** It says that uploading to strangers and incoming connections from the internet aren't proven yet.

## What it does for the licenses

Less than it may seem, so it shouldn't be the only reason to do this:

- libtorrent is under BSD-3-Clause, which is as easy to live with as MIT. It only asks for its notice.
- btorrent ports parts of libtorrent, so libtorrent's notice has to stay in the app.
- The Android app is under GPL-3.0 because of the code adapted from Dlora and the FFmpeg build in youtubedl-android.
  Changing the torrent engine doesn't change that.

What the move would bring is one language for both torrent engines and no C++ build: no vcpkg, Boost or OpenSSL, and no
two-hour first build in GitHub Actions.

## What has to be done

### 1. Build btorrent with a current Blood

- See whether a newer btorrent supports the Blood version in `release.yml` (`BLOOD_VERSION`). If it does, use that one.
- Otherwise fix the errors above in a fork, and offer the fixes to btorrent.
- Run btorrent's own tests on Linux (`CI=1 ./check.sh`) before changing anything else.

### 2. Get it running on Android

- Build with `blood build --emit cdylib --target aarch64-linux-android`. A static library isn't possible for Android.
  It needs the Android NDK, with API level 28 or later; the app's minimum is 29, so that fits.
- Find the network interfaces another way. btorrent asks the system over netlink (`device/live.blood`,
  `device/netlink.blood`), which Android 11 and later restrict. The app already works around this for libtorrent:
  `TorrentEngine.kt` passes the phone's own addresses in `listen`, and again when the network changes. btorrent needs
  the same way in.
- Check that it finds DNS servers and certificates on Android, which keeps them in other places than desktop Linux.

### 3. Keep the interface the app uses

The app talks to the engine through `NativeTorrent.kt`: `create`, `call` and `destroy`, with JSON in and out. If the new
library answers the same JSON, almost nothing in the Kotlin code changes.

- `native/include/nexonic_torrent.h` has the five C functions to export, and `native/src/android_jni.cpp` connects them
  to Java. That file can stay as it is.
- `native/src/engine.cpp` (about 590 lines) has the behaviour to write again in Blood, on top of
  btorrent. `docs/from-libtorrent.md` in btorrent says what each libtorrent call is there, and `bindings/c` shows how it
  exports C functions itself.
- The app needs these actions: `add`, `list`, `status`, `configure`, `resume`, `pause`, `recheck`, `remove`,
  `peers`, `reannounce`, `settings`, `ip_filter` and `flush`. The app doesn't use `restore`, `connect_peer` or
  `create_torrent`.
- Keep these rules from `engine.cpp`: unsafe file names are refused, private and local addresses stay blocked, a torrent
  counts as finished only after its pieces are checked again, and a preview never downloads files.

### 4. Don't lose people's torrents

The saved state is libtorrent's resume data. Either btorrent reads it (it follows libtorrent's formats, but this wasn't
tried), or the app adds each torrent again from its saved `.torrent` data or magnet link and checks the files already
there. Test an update from the last libtorrent version with half-finished, paused and seeding torrents.

### 5. Decide about 32-bit phones

Either wait until Blood supports 32-bit ARM, keep libtorrent for `armeabi-v7a` only, or drop torrents on those phones.
Keeping both engines means keeping the C++ build, which gives up most of the gain.

### 6. Build, notices and docs

- `release.yml`: replace the vcpkg build and its cache in the `android` job with a Blood build, and change the checks
  that look for `armeabi-v7a`. The checks for the JNI functions can stay.
- `scripts/android-torrent-libs.sh` also writes `Torrent-engine-NOTICES.txt`. It must then have btorrent's `LICENSE` and
  `THIRD-PARTY-NOTICES`, and the notices of Blood's standard library.
- Update `README.md` (credits and third-party sources), `native/README.md` and `CLAUDE.md`.
- Delete `native/src/engine.cpp`, `native/vcpkg.json`, `native/triplets` and `scripts/build-torrent-native.py` last.

### 7. Try it on real phones

None of this can be tested on the development PC. On at least one phone with Android 10 and one with Android 14 or
later, check: a magnet link, a `.torrent` file, choosing files, downloading in order, pause and resume, closing and
reopening the app, changing between Wi-Fi and mobile data, the IP blocklist, encryption set to *Require*, seeding, and
battery use over an hour.

## A good first step

btorrent's example `examples/local.blood` moves a file between two sessions on one machine. Turn it into a function of a
library, because Blood makes only `cdylib` files for Android, build it for `aarch64-linux-android`, and call it from a
small test app on a phone. That settles points 1 and 2, the two that could stop the whole plan.
