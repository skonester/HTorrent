# TorrentSearch attribution

HTorrent's torrent site search is adapted from TorrentSearch-Kotlin, originally written by Andrew Carlson.
Upstream: https://github.com/DrewCarlson/TorrentSearch-Kotlin

Copyright (c) 2020 Andrew Carlson. Licensed under the MIT License; the license is
reproduced in `licenses/TorrentSearch-Kotlin-LICENSE.txt`.

There are two adaptations: `src/search.blood` in the Windows app, and
`android/app/src/main/java/com/htorrent/search` in the Android app.

| Upstream TorrentSearch source | Android file | Windows file |
| --- | --- | --- |
| TorrentSearch.kt, TorrentProvider.kt, models/*, providers/BaseTorrentProvider.kt | TorrentSearch.kt | src/search.blood |
| providers/PirateBayProvider, YtsProvider, EztvProvider, NyaaProvider, X1337Provider | Providers.kt | src/search.blood |

Upstream is a Kotlin Multiplatform library built on Ktor, kotlinx.serialization and ktsoup. The Android version uses
`HttpURLConnection`, a small JSON reader of its own (`Json.kt`) and jsoup (MIT). The Windows version is written in Blood
and uses Windows' own HTTP client. In both, providers run in parallel and report results one at a time.

Changes from upstream:
- YTS uses `movies-api.accel.li`, because `yts.mx` no longer resolves. It falls back to `yts.lt`.
- PirateBay queries keep digits (upstream removed them, so a search for "ubuntu 24.04" lost the version).
- Nyaa's Books category maps to Literature (`3_0`).
- Generated magnets use a current list of public trackers.
- Nyaa and 1337x are off by default. 1337x usually answers with a Cloudflare challenge (HTTP 403).

Not ported: the NZBGeek (NZB, API key) and Libre (fixed test data) providers, the
provider result cache, and multi-page `nextResult` loading.
