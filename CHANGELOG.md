# Changelog

Releases are tagged `vX.Y.Z`. Entries here are the source of the GitHub release notes.

## 0.36.21

- ConfigActivity and ExportJournalActivity no longer call `Activity.getLaunchedFromPackage()`,
  which exists only on API 34+ (NoSuchMethodError on Android 13). Both now accept only a named
  dshnc or own package through `CallerCheck` (tested); an unnamed caller is refused.
- New exported ContentProvider `ru.uvw.byecensor.config` (method `configure`) identifies the
  caller by Binder uid and lets dshnc configure MCP/subscription from a background service;
  ConfigActivity and the provider share `ConfigApi` so the validation stays in one place.

## 0.36.20

- Security review fixes: exported ConfigActivity/ExportJournalActivity now accept calls only
  from the dshnc package, BROWSABLE deep-link filters removed, unknown routing/journal hosts
  rejected.
- AppSettings validates the whole update before writing anything and reports only real changes;
  MCP config_set rejects unknown parameters and wrong argument types.
- JournalExport sanitizes paths, returns the real MediaStore path and cleans up on failure.
- McpServer: constant-time token check, Host check, Content-Length required, client/header
  limits, closing sockets on stop, JSON-RPC batch/parse/argument errors and tool errors as
  isError; pure protocol extracted to McpProtocol with unit tests.

## 0.36.19

- MCP tool `journal_read`: returns journal lines directly (no file), optional `pattern` regex
  and `limit` (last N lines, 1..1000), `only=app` to skip per-connection traffic; contract
  bumped to `2026-12-25.2`.

## 0.36.18

- MCP contract version in `initialize` is now `2026-12-25.1` (date of the contract).

## 0.36.17

- MCP `initialize` now reports the tool contract version in `serverInfo.contract`
  (`2024-11-05.1`); the suffix is bumped when the contract changes more than once a day.

## 0.36.16

- Added the local MCP server for byecensor (127.0.0.1, Bearer token): `POST /mcp`
  (`initialize`, `tools/list`, `tools/call`) and `GET /mcp/events` (SSE
  `notifications/tools/list_changed`).
- Tools: `journal_export`, `config_get`, `config_set`, `status`; `status`/`journal_export`
  work even when the proxy is stopped as long as the app process is alive.
- ConfigActivity accepts `mcpPort`, `mcpToken`, `callbackPackage`; when the server starts it
  sends an explicit broadcast `ru.uvw.byecensor.MCP_READY` to `callbackPackage`.

## 0.36.15

- Journal export and config activities no longer require the journal token (it was only in the
  way for callers like a car head unit that cannot easily deliver it). The token setting was
  removed from the app as well.

## 0.36.14

- Removed the local journal HTTP port (JournalServer, "Порт журнала" setting and the loopback
  door). The journal is obtained only through the exported `ExportJournalActivity`: the caller
  passes `token` and `path` (under Download, e.g. `/storage/emulated/0/Download/DSH/journal.txt`)
  and the app writes the file.
- Added exported `ConfigActivity` (`ru.uvw.byecensor.CONFIGURE`, link `byecensor://config?...`):
  with the same token it can set `subscription`, `speedUrl`, `byedpiArgs`, `byedpiEnabled`,
  `muxEnabled`, `viaServer`, `port`, `httpPort`.

## 0.36.13

- Removed the periodic 30-second health ping through the tunnel: it was a constant, recognisable
  pattern on the wire (and left a `socks: 1.1.1.1:443 done in=0 out=0` line in the amneziawg
  journal every half minute). The tunnel is now probed only when the connection parameters change
  (network transport, addresses or DNS), as before.

## 0.36.12

- Journal: the sing-box startup note about reading `/data/system/packages.xml` stays in the
  log but is shown as ordinary info (grey), not an error, since it is a harmless Android
  sandbox limitation in sing-box's package manager.

## 0.36.11

- Journal: test-all report lines (per-connection details, summary "тест [name] — ..." and
  "тест всех: ..." headers) are painted yellow (warning level), even when they mention an error.

## 0.36.10

- Journal "тестировать всё": while tests run the button is replaced by a spinner and a
  "прервать тесты" button; a summary block at the end lists every profile with
  `ping ok, proxy ok, quic ok` (or the first failed step). Each profile test has a 10-second
  deadline including connect, ping, proxy and QUIC; proxy probe honours the remaining time too.

## 0.36.9

- The journal's test button is now "тестировать всё": it disconnects the current profile, then
  takes every profile in turn — connects it, runs `ping` (SOCKS CONNECT through the tunnel),
  `прокси` and `QUIC`, and disconnects; one short line per profile goes to the journal. If `ping`
  fails, proxy and QUIC are not run; if proxy fails, QUIC is not run. At the end the previously
  selected profile is restored and, if the proxy was running before, connected again.

## 0.36.8

- A double service start (fast toggle / restart after upgrade) no longer launches the local client
  twice with two different random SOCKS-door passwords: the second `startEverything` is a no-op
  while the kernel is already up. Before this, xray spoke to the newly started sing-box with the
  old password and every HTTPS attempt ended in `socks5: authentication failed` / `connection
  closed` while a direct HTTP probe could still slip through.

## 0.36.7

- Hysteria2 and TUIC could fail on Wi-Fi with `lookup xt.uvw.ru: 192.168.1.1:53 connection refused`:
  sing-box resolves its server address itself, and the router's DNS refused the app's UDP (the
  same lookup through Android's resolver worked). The app now resolves the server host with the
  system resolver, prefers IPv4 and hands sing-box an IP literal (TLS `server_name` stays the
  original host/SNI), so sing-box needs no DNS for the server at all.

## 0.36.6

- Latency is now shown for every profile: the config list was rebuilt only when the key changed,
  and latency was not part of that key, so a fresh measurement often stayed invisible until the
  selection changed. The key now includes latency.
- UDP-only protocols (Hysteria2, TUIC, AmneziaWG) now report a measured latency too: the tunnel
  uplink probe carries its time in `Probe.Result.ms` instead of being scraped out of the message
  text (which never had milliseconds for the tunnel probe). "Проверить сервер" in the details
  dialog uses the tunnel probe for the active UDP profile.
- Subscription links with the `amnezia+data://` scheme (Base64URL of the `.conf`) are accepted.

## 0.36.5

- The GitHub update check moved off the main screen and onto a timer: the last check date is
  persisted, the timer starts with the app/service/boot and waits until last check + interval
  (zero or negative delay means check right away), then reschedules itself. Rescheduled when the
  interval is changed or "Проверить обновления" is pressed. Opening the main screen now only looks
  for an already downloaded update and offers it — no network check there.
- While a downloaded update is waiting and its install dialog is on the main screen, the autostart
  of apps is held back (the arm stays on); it resumes as soon as the dialog is dismissed.

## 0.36.4

- README intro and the in-app help now name every supported protocol (VLESS, VMess, Trojan,
  Shadowsocks including 2022, mieru, NaiveProxy, Hysteria2, TUIC, AmneziaWG) and mention ByeDPI as
  the local DPI bypass with no server and no IP change.

## 0.36.3

- The WhatsApp check moved out of "проверить прокси" into its own menu item "проверить
  whatsapp-прокси" (shown only while a WhatsApp port is configured): the proxy and the WhatsApp
  doors are independent answers and no longer overwrite each other. Both doors report their own
  line with the measured time or the error.

## 0.36.2

- With ByeDPI selected the main "test" menu no longer offers "проверить сервер": there is no
  server to check there.

## 0.36.1

- The Servers screen re-renders when you come back from the ByeDPI parameter search: the applied
  strategy is shown in "Параметры ByeDPI" right away (it was saved all along, the screen underneath
  still showed the old value, and the edit dialog opened with the stale text — empty if the field
  had been cleared earlier).

## 0.36.0

- "Подобрать параметры ByeDPI" in the Servers screen: a new screen runs the ByeDPI strategy list
  against the test sites through a fresh local byedpi each (SOCKS5 + HTTPS answer, 400 counts as a
  miss), shows passed/total per strategy and applies the one you tap into "Параметры ByeDPI".
  Sites and the strategy list (10 built-in sets, editable) are stored in settings; the run can be
  stopped. Idea from ByeByeDPI's proxy test; strategy list is our own, not copied.

## 0.35.9

- ByeDPI default arguments switched from OOB to split (`-s 1`): the OOB set copied from
  ByeByeDPI made the provider's path mangle the request (HTTP 400 from the server, TLS handshake
  broken) — reproduced on the phone with the same byedpi binary. Split and disorder both work there;
  the servers screen now hints at the key sets to try.

## 0.35.8

- ByeDPI as an uplink, like mieru/naive/sing-box/AmneziaWG: "Серверы" has a toggle "ByeDPI в списке
  подключений" and an editable argument line. When on, ByeDPI appears first in the connection list;
  choosing it runs the local byedpi client (libbyedpi.so, built from the pinned upstream source)
  behind xray: xray keeps the ingress, domain routing and counters, byedpi desyncs packets on the
  way out. No server and no tunnel — the exit address is still the phone's own.

## 0.35.7

- Per-app routing in the routing screen: "App routing" lists every installed app with a
  selected/unselected mark, plus a switch "Selected apps go direct" (checked by default). Checked —
  chosen apps go around the VPN (addDisallowedApplication, so the system does not consider them
  tunneled: Госуслуги and banks no longer see a VPN); unchecked — only chosen apps go through the
  VPN, the rest direct (addAllowedApplication). Works in tun (vpn) mode; the interface is rebuilt
  when you return to the main screen. Same mechanism as ByeByeDPI's per-app split tunneling.

## 0.35.6

- The routing screen no longer repeats the geodata rules: the "Russian template" chips (geoip:ru,
  geosite:category-ru, geoip:private, geosite:private) are gone. They duplicated entries already
  in the "Direct" list, and the geodata file carries hundreds of categories, so a four-item
  template next to them only confused. The category counts stay.

## 0.35.5

- «Проверить сервер» is honest for UDP protocols (AmneziaWG, Hysteria2, TUIC): instead of a TCP
  connect to a port that does not speak TCP (or is another service's listener), it checks the
  server through the local tunnel (a SOCKS CONNECT to 1.1.1.1:443 via the client). When the
  profile is not the active one, the check says it can only be done through the tunnel.

## 0.35.4

- Review fixes for AmneziaWG: a profile without `Address` is rejected instead of crashing the
  client; a missing `DNS =` falls back to 1.1.1.1/8.8.8.8; keys are validated (32 bytes, URL-safe
  accepted); percent-decoding keeps `+` (a `publickey=a+b=` from a panel no longer breaks);
  IPv4 addresses are tried before IPv6; DNS lookup and dials have deadlines; UDP ASSOCIATE flows
  are closed with the control connection; the reverse half-close now passes the client's EOF on.
- Editing a .conf keeps the profile name; the journal no longer sticks `State.error` on ordinary
  failed dials; awgsocks writes two lines per connection instead of four.

## 0.35.3

- The proxy probe retries HTTPS once before falling back to HTTP: the first attempt pays for DNS,
  TCP and TLS on a cold tunnel, and a target that hangs up ~3 s after the connect (ifconfig.me)
  could beat the handshake. The journal now records the probe verdicts (`проба прокси: …`,
  `проба WA: …`).

## 0.35.2

- awgsocks: after the far side closes, the SOCKS connection now sends its own FIN to the client.
  Without it a probe that reads to end of stream (HTTPS response without Content-Length) waited
  for a close that never came and reported "нет ответа от прокси", while the tunnel itself was fine.
- The uplink probe no longer TCP-connects to UDP-only protocols (AmneziaWG, Hysteria2, TUIC):
  on a direct port that produced a misleading ECONNREFUSED.

## 0.35.1

- awgsocks: per-connection logs in the journal — DNS lookup result, dial ok/fail with timing,
  and bytes moved each way. A silent SOCKS dial failure looked exactly like "the proxy does not
  answer"; now the journal says where it stopped.

## 0.35.0

- AmneziaWG servers: the app now imports `.conf` profiles (pasted text), native AmneziaVPN `vpn://`
  links (qCompressed JSON container) and `amneziawg://`/`awg://`/`wireguard://`/`wg://` links (Base64
  `.conf` or the URI-shaped form). The tunnel is carried by `libawgsocks.so`: amneziawg-go over a
  userspace TCP/IP stack (gVisor netstack) with a loopback SOCKS5 door — the same local-client
  arrangement as sing-box/mieru/naive, so xray stays the router.

## 0.34.9

- Hysteria2 and TUIC could not resolve their server name on Android: sing-box read /etc/resolv.conf,
  which is absent there, and fell back to 127.0.0.1:53. The app now passes the DNS servers of the
  current network (from ConnectivityManager) in the sing-box config and sets `domain_resolver`.

## 0.34.8

- Hysteria2 and TUIC servers: `hysteria2://` (also `hy2://`) and `tuic://` links are imported and
  carried by a local sing-box client (`libsingbox.so`, built from source with only the QUIC
  outbounds), started the same way as mieru and naive: xray dials its loopback SOCKS door, so
  routing, domain lists and counters stay where they were.

## 0.34.7

- mieru servers are no longer resolved by the app: the client gets the profile with the hostname and
  resolves it itself (it is built with cgo since 0.34.2). The app used to resolve the name and pin
  the client to an IPv4 address, so on a network where IPv4 is unreachable and IPv6 works mieru
  could not connect.

## 0.34.6

- QUIC check: a new item in the main test menu (and a line in the journal's per-connection test)
  opens SOCKS5 UDP ASSOCIATE through the local proxy, sends a QUIC Version Negotiation probe to
  1.1.1.1:443 / 8.8.8.8:443 and reports whether UDP/443 really passes.

## 0.34.5

- Mux on plain VLESS/VMess is actually enabled now (`concurrency: 8` instead of the negative value
  xray treats as "disabled") and QUIC to UDP/443 is no longer dropped by xray 26's default
  `xudpProxyUDP443: reject` — set to `skip`.

## 0.34.4

- Local SOCKS doors of the mieru and naive clients are password-protected: a fresh random
  password per start is written into the client config and into xray's uplink, so another app
  on the phone can no longer use those loopback ports directly.

## 0.34.3

- Journal screen: a "test" button runs server / proxy (with exit IP) / speed checks for every
  connection, each in its own thread with its own prefix in the journal, and prints a highlighted
  warning summary; the journal now updates live and follows new lines only when scrolled to the
  bottom.

## 0.34.2

- Fixed VLESS not connecting when the server is given by hostname: the kernel and the mieru
  client are now built with cgo against the NDK clang (as upstream android builds do), so DNS
  resolution works on Android instead of the pure-Go resolver reading /etc/resolv.conf.

## 0.34.1

- Update offer stays on screen after a failed install: the waiting update is cleared only when
  the installed version actually changes, and the update screen now shows the install button
  right after a manual check.

## 0.34.0

- Interface in three languages: Russian, English and Chinese, with a language selector in
  Settings (System / Русский / English / 中文) that applies at once.
- Every interface string goes through the translation layer with the Russian text as fallback;
  English fixed where it was mixed with Russian: update interval labels, Cancel buttons,
  "0 disables it", totals, VPN hint.
- Geo routing fixes from the review: case-insensitive `geoip:`/`geosite:` prefixes and canonical
  form sent to the kernel, `geosite:category@attrs`, `!geoip:ru`, atomic install of the geo pair
  with one writer and a size limit, cached categories, off-thread parsing, cancelable download.
- F-Droid preparation: fastlane metadata (en/ru/zh), icon 512, screenshots, fdroiddata draft,
  release workflow that builds all native libraries from sources and signs tagged releases.

## 0.32.10

Review fixes for geo files and routing:

- `geoip:` / `geosite:` prefixes in any case are normalised to what xray accepts; `geosite:category@attrs`
  and `!geoip:ru` work; `ext:` is no longer treated as a domain prefix.
- Geo categories are cached and parsed off the UI thread; geo pair is written atomically, one writer at
  a time, with a size limit and streaming checksum; a failed download leaves the old pair intact.
- The daily geo check keeps running across kernel rebuilds and never starts a stopped kernel; the
  routing screen highlights entries that will not work and has a cancel button for a slow download.
- Auto-update check is off by default (`never`); added tests for the update default, prefix
  normalisation, attrs, negation and the geo pair install.

## 0.32.9

`.foo` entries are sent to xray as `domain:foo`; hint mentions `keyword:` and `regexp:`.

## 0.32.8

`domain:`, `full:`, `keyword:`, `regexp:`, `dotless:` are domain rules, not broken addresses.

## 0.32.7

Turning geo files off keeps them on disk; turning the same source back on reuses the saved pair.

## 0.32.6

Routing hint explains substring matching: `ru` catches `rutracker.org`, `.ru` catches `www.rutracker.org`,
the `.ru` zone is `domain:ru`.

## 0.32.5

`.ru` is a valid entry again (plain entries are substring matches in xray's router).

## 0.32.4

`.ru` was marked red; withdrawn in 0.32.5.

## 0.32.3

Geo counts under the source selector; a Russian-template chip set (geoip:ru, geosite:category-ru,
geoip:private, geosite:private) adds entries to Direct with one tap; hint fixed to `geosite:category-ru`.

## 0.32.2

Routing entries that will not work are highlighted red with a summary line; geo download progress is
updated once per second.

## 0.32.1

Streaming geo download with a progress bar and journal lines; download can be cancelled.

## 0.32.0

- Auto-update check is off by default (`never`).
- Geo files: an optional selector on the routing screen with three sources (Loyalsoldier,
  runetfreedom, Iran-v2ray-rules); `geoip:` and `geosite:` entries work once the files are downloaded;
  the pair is refreshed daily, a changed checksum restarts the kernel, a missing category is logged
  and skipped instead of stopping the kernel.
- Bundled geo files removed from the APK.

## 0.31.1

Quieter journal: xray access log off (`"access": "none"`), mieru at `WARN`, naive without INFO lines.

## 0.31.0

NaiveProxy engine: `naive+https://user:pass@host:port#name` links (also `naive+quic://` and bare
`naive://`), `libnaive.so` running as a local process next to the kernel like mieru, copy-link action,
editor hints and a Help section.

## 0.30.2

- App autostart: pick apps, a pause after the proxy is up, a pause between apps; fires on a cold
  service start only. Needs the "display over other apps" permission (grant restricted settings first).
- "Stop and exit" item in Settings: tears the tunnel down, stops the service, closes the app.
