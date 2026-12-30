# rqbit attribution

Parts of HTorrent's Windows app follow code and algorithms from the rqbit source tree, originally written by Igor
Katson and rqbit contributors. Upstream: https://github.com/ikatson/rqbit

Copyright 2021 Igor Katson. Licensed under the Apache License, Version 2.0.
The upstream copyright notice is reproduced in `licenses/rqbit-LICENSE.txt`;
the complete license is in `licenses/Apache-2.0.txt`.

HTorrent's first Windows app, in Kotlin, had an engine adapted from rqbit. That app is no longer part of HTorrent, but
the current one, in Blood, was written after it, so these files carry the work on:

| HTorrent file | Upstream rqbit source |
| --- | --- |
| src/metainfo.blood | librqbit_core/magnet, torrent_metainfo, lengths |
| src/dht.blood | dht/dht, routing_table, peer_store, persistence |
| src/trackers.blood | tracker_comms/tracker_comms_http, tracker_comms_udp |
| src/engine.blood | librqbit/session, torrent_state, session_persistence (the session file, chosen files and limits) |
| src/storage.blood | session_persistence; persisted have bitmap (the resume file) |
| src/local.blood | librqbit_lsd; upnp |
| src/api.blood | http_api/handlers; torrent_state/streaming |

The rest of the engine is adapted from bloodtorrent and btorrent; see `BLOODTORRENT-NOTICE.md` and `BTORRENT-NOTICE.md`.
