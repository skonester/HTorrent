# btorrent attribution

HTorrent's Windows app includes code adapted from [btorrent](https://github.com/nexxeln/btorrent) by nexxel, a BitTorrent library written in Blood.

Copyright (c) 2026 nexxel. Licensed under the MIT License; the full text is in `licenses/btorrent-LICENSE.txt`.

btorrent follows the design of [libtorrent](https://libtorrent.org) and ports parts of it, so libtorrent's
BSD-3-Clause license is included as well: `licenses/libtorrent-LICENSE.txt`.

Modified for HTorrent by Skonester on 2026-12-30. HTorrent as a whole is licensed under GPL-3.0.

| HTorrent file | btorrent source | What was taken |
| --- | --- | --- |
| src/mse.blood | carrier/mse.blood, carrier/progress.blood | The encrypted handshake, with HTorrent's own error and option types |
| src/mse_dh.blood | carrier/dh.blood | The key exchange, unchanged but for its namespace |
| src/mse_limbs.blood | carrier/limbs.blood | The multiplication under it, unchanged but for its namespace |
| src/mse_rc4.blood | carrier/rc4.blood | RC4, unchanged but for its namespace |
| src/mse_tests.blood | carrier/mse_tests.blood, carrier/crypto_tests.blood | Their tests |
| src/web.blood | http/webseed.blood, http/webseeds.blood | How a web seed's addresses are formed, and what a server loses when a file is missing or its data is wrong |

When connections are encrypted, and what happens when a peer refuses, is HTorrent's own code in `src/peers.blood`.
Web seeds download through Windows' own HTTPS (WinHTTP), not btorrent's.
