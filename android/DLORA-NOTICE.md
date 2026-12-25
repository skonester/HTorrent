# Dlora attribution

Parts of HTorrent for Android's torrent code are adapted from [Dlora](https://github.com/Amitk2108/dlora), an
open-source Android download manager. Copyright (C) 2026 Amit Kumar and the Dlora contributors. Licensed under the
GNU General Public License, version 3, the same license as HTorrent.

Dlora uses libtorrent through libtorrent4j. HTorrent keeps its own native engine (`native/`, libtorrent through a JSON
interface), so the ideas and code below were rewritten on top of that interface rather than copied as-is.

## Modification notice (GPL-3.0 section 5(a))

The Dlora code used in HTorrent was modified by Skonester for HTorrent. The modifications were made in December 2026
and were last changed on 2026-12-24. Every adapted source file has a header comment that names Dlora, its copyright
holders and the date of modification. The table below lists those files and what each one took from Dlora.

The changes, in summary:

- The code was rewritten for HTorrent's own engine interface instead of libtorrent4j.
- Packages and names were changed to HTorrent's.
- The code was merged into HTorrent's existing download list, settings and UI.
- HTorrent-only behavior was added, such as feed checks on Wi-Fi only and a cap on automatic downloads per check.
- The desktop app (Kotlin, outside Android) received its own versions of the blocklist reader, the tracker list and
  the search sources.

| HTorrent file | Adapted from Dlora |
| --- | --- |
| `app/src/main/java/com/htorrent/mobile/torrent/TorrentEngine.kt` | `torrent/TorrentEngine.kt`: one session for the whole app, listening on the phone's own addresses (Android 11+ hides network interfaces from libtorrent), re-listening when the network changes, extra public trackers for public torrents, a daily tracker list; `TorrentSearch.infoHash` (base32 magnets) |
| `app/src/main/java/com/htorrent/mobile/ui/TorrentSheet.kt` | `torrent/TorrentOptions.kt`: file filter, "select all" for the files shown, sequential download |
| `app/src/main/java/com/htorrent/mobile/ui/TorrentDetails.kt` | `torrent/TorrentDetailsScreen.kt`: progress ring header, Info / Files / Peers / Trackers tabs, the menu (copy magnet and hash, save .torrent, speed limits, add trackers, recheck, reannounce) |
| `app/src/main/java/com/htorrent/search/Sources.kt` | `torrent/TorrentSearch.kt`: Internet Archive and Torznab (Jackett, Prowlarr) sources |
| `app/src/main/java/com/htorrent/search/TorrentSearch.kt` (`merge`) | `TorrentSearch.merge`: the same torrent from several sources shows once |
| `app/src/main/java/com/htorrent/mobile/feeds/Rss.kt`, `ui/FeedsScreen.kt` | `rss/Rss.kt`, `rss/RssScreen.kt`: RSS and Atom feeds with torrent fields, include and exclude filters (words or a /pattern/), automatic downloads of new matching items |
| `app/src/main/java/com/htorrent/mobile/torrent/IpFilter.kt` | `torrent/TorrentExtras.kt` (IP filter): reading eMule, P2P, CIDR and plain address blocklists, gzip and zip downloads, a weekly refresh |
| `app/src/main/java/com/htorrent/mobile/service/Automation.kt` (`WatchFolder`, `HTorrentTile`) | `torrent/TorrentExtras.kt` and `download/DownloadManager.kt` (watch folder), `download/DloraTile.kt`: a folder whose new .torrent files are added, and a Quick Settings tile that pauses or starts everything |
| `app/src/test/java/com/htorrent/mobile/core/FeedsTest.kt` | `RssTest.kt`, `IpFilterTest.kt` |

Added in HTorrent and not in Dlora: seeding limits enforced by the shared engine with verified completion, a piece map,
per-file priorities (high, normal, skip) while downloading, changing file choices after adding, the desktop app's
search providers alongside Dlora's, feed checks on Wi-Fi only, and a cap of 10 automatic downloads per feed check.

Not brought over: Dlora's browser (Lightning), ad blocking, app lock, FTP, user scripts and the Room database.
HTorrent already has its own browser and list storage.

The desktop app (`HTorrent/HTorrentCompose`) uses the same ideas in its own engine: the IP blocklist reader
(`engine/IpBlocklist.kt`), extra public trackers and a tracker list (`engine/Trackers.kt`), the watch folder (`TorrentEngine.kt`), result merging (`search/TorrentSearch.kt`) and the
Internet Archive and Torznab sources (`search/Sources.kt`, a copy of the Android file).
