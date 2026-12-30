# bloodtorrent attribution

HTorrent's Windows app includes code adapted from bloodtorrent by Ilias Ism.
Upstream: https://github.com/Illyism/bloodtorrent

Copyright (c) 2026 Ilias Ism. Licensed under the MIT License; the full text is in
`licenses/bloodtorrent-LICENSE.txt`.

Modified for HTorrent by Skonester; last changed on 2026-12-30. HTorrent as a whole is licensed under GPL-3.0.

| HTorrent file | bloodtorrent source | What was taken |
| --- | --- | --- |
| src/bencode.blood | bencode.blood | Adapted code |
| src/wire.blood | wire.blood | Adapted code |
| src/storage.blood | storage.blood | Adapted code |
| src/util.blood | sys.blood | Adapted helper functions |
| src/peers.blood | engine.blood | Adapted code: dialling, request windows, the piece scheduler, overdue blocks, seeking, broken pieces, metadata |
| src/engine.blood | engine.blood | Adapted code: the loop and its timers |
| src/dht.blood | engine.blood | Adapted code: how a DHT lookup walks the network |

The app is built with Blood (Copyright (c) 2026 Anomaly, MIT) and contains parts of its standard library
and `ui` and `zip` packages. See `licenses/Blood-LICENSE.txt`, `licenses/Blood-THIRD-PARTY-NOTICES.md` and
`licenses/Blood-UNICODE-LICENSE.txt`.
