# Bye, Censor!

A local SOCKS5 proxy for Android that runs an Xray kernel as a plain process — with **no**
`VpnService`, unless you turn the tun mode on yourself. It speaks **VLESS, VMess, Trojan,
Shadowsocks (including 2022), mieru, NaiveProxy, Hysteria2, TUIC and AmneziaWG** — every one of
them through a server or a VPN tunnel — plus **ByeDPI**, a local DPI bypass that needs no server
and keeps the phone's own IP address.

## Why

Many apps now refuse to work while a VPN is on — banks, government services, some messengers.
They check whether the active network is a VPN transport, and a VPN is exactly what every usual
client creates. In its normal mode this app creates none: it starts the Xray kernel as a plain
process, which listens on loopback as a SOCKS5 proxy with a username and a password, and the apps
that want it are pointed at it. Nothing on the system sees a VPN, so nothing complains.

The trade is explicit: in that mode only apps that can be configured to use a proxy will use it.
That is why the help screen says which apps can and which cannot — Chrome and YouTube have no proxy
setting of their own at all, and saying otherwise would waste an hour of somebody's evening.

The VPN mode — the tun switch on the main screen — is the other half of the bargain, and it is off by default: turn it on and the app asks
Android for a VPN interface, so every app on the phone is carried — and the system then shows the
VPN icon those apps check for. Banks and government services will refuse to work in that mode. See
[VPN mode](#vpn-mode-tun) for what it costs and why it needs a `VpnService`.

## What it does

- runs the Xray kernel (`v26.x`, arm64) — VLESS, VMess, Trojan, Shadowsocks, TCP/WS/gRPC, TLS;
- serves a **SOCKS5 proxy on `127.0.0.1:1099`** with a generated username and password;
- optionally serves an **HTTP proxy** on a second port, for browsers that cannot speak SOCKS with
  a password;
- imports servers from `vless://`, `vmess://`, `trojan://` and `ss://` links, or from a subscription
  URL (plain list or base64); transports TCP, WebSocket, gRPC and HTTP/2, with TLS or REALITY;
- imports a **mieru** profile as JSON — the form `mieru export config` writes — and runs the mieru
  client as a second process, with xray pointed at its local SOCKS door: the routing, the domain
  lists and the counters stay exactly where they were;
- imports a **naive** link — `naive+https://user:pass@host:port#name`, as the clients that embed
  NaiveProxy write it — and runs the naive client the same way mieru runs: beside the kernel, on a
  loopback SOCKS door, with the routing untouched;
- imports **Hysteria2** (`hysteria2://password@host:port?sni=…#name`, also `hy2://`) and **TUIC**
  (`tuic://uuid:password@host:port?sni=…#name`) links and runs them the same way: a local sing-box
  client (`libsingbox.so`) opens a loopback SOCKS door and xray carries traffic into it;
- imports **AmneziaWG** profiles — the `.conf` text, the native AmneziaVPN `vpn://` link, or
  `amneziawg://`/`awg://`/`wireguard://`/`wg://` — and carries them through a local awgsocks client
  (`libawgsocks.so`: amneziawg-go over a userspace netstack, loopback SOCKS door), same as the rest;
- runs **ByeDPI** (`libbyedpi.so`, built from the pinned upstream source) as another uplink, like
  mieru/naive/sing-box/AmneziaWG: xray keeps the ingress, routing and counters, byedpi desyncs
  packets on the way out — no server and no tunnel, the exit address is still the phone's own.
  Toggle "ByeDPI в списке подключений" on the Servers screen, edit its arguments, and use
  "Подобрать параметры ByeDPI" to test a list of strategies against your sites;
- two domain lists decide the route: "direct" (always bypass the server) and "always through the
  server" (wins over the first one, so `ru` direct plus `2ip.ru` proxied works as written);
- optionally downloads geoip.dat/geosite.dat from one of three sources (Loyalsoldier, runetfreedom,
  Iran-v2ray-rules) chosen on the routing screen — then `geoip:ru` and `geosite:ru` work in the
  lists. The files are refreshed daily, a changed checksum restarts the kernel, and a category the
  files do not carry is dropped with a line in the journal instead of stopping the start;
- a quick settings tile switches between "through the server" and "direct";
- the three checks — server, proxy, speed — live in one button's menu, next to a "vpn mode" switch
  that turns the app into a real VPN when the whole phone is to be carried, not just the apps that
  can be pointed at a proxy (see Tun mode below for what that costs);
- counts the traffic it carries: this session on the left of the button, everything since the last
  reset on the right (long tap on the right number resets it);
- starts a list of chosen apps once the proxy is up — after a pause of your own and with a pause
  between them, both set on the "autostart of apps" screen. A cold start only: a rebuild after a
  settings change never pulls you out of what you are doing;
- the proxy is up whenever the app is; the button chooses where traffic goes, not whether the
  proxy exists.

## How it works

The kernel binary is packaged as `lib/arm64-v8a/libxray.so`. That is not a trick for its own sake:
since Android 10 an app may not execute a file from its own data directory, and the native library
directory is the only place it may run from.

All four native pieces are built from source by `make`: the kernel and the mieru and naive clients
are git submodules under `third_party/` pinned to the versions the app ships, and `libfdpass.so`
is our own C in `app/src/main/cpp`. `make` puts the libraries into
`app/src/main/jniLibs/arm64-v8a/`; they are not committed.

    git submodule update --init --depth 1
    make

The build is keyed by the source revision (the commit plus the dirty state of the tree): a library
already built from the current sources is not rebuilt, and a submodule update or an edited source
file rebuilds only that library. `make clean` drops the built libraries and the state. It needs Go
(the toolchain the module asks for is downloaded automatically), the Android NDK for fdpass, and
ninja, pkg-config and ccache for naive. `scripts/fetch-core.sh`, `fetch-mieru.sh` and
`fetch-naive.sh` still exist for taking the upstream releases quickly, but the build proper is
`make`.

The mieru client is packaged the same way, as `lib/arm64-v8a/libmieru.so`. It is not a library
either: the service starts it as a process with `MIERU_CONFIG_JSON_FILE` and `HOME` pointing into
the app's files, and the profile that came from the paste is handed over whole — multiplexing
level, handshake mode and traffic pattern included, none of which this app models as fields. The
naive client is the same shape: `libnaive.so`, a `config.json` with a loopback SOCKS door and the
HTTPS (or QUIC) URL of the server.

The kernel is started by a foreground service and reads a config generated on the fly. Readiness is
"the port answers", not "a line appeared in the log" — with `loglevel: warning` the kernel never
announces itself.

## Autostart of apps

The phone has no autostart of its own worth the name, so this app carries one: a list of packages,
a pause after the proxy is ready, and a pause between two launches. It fires on a **cold start of
the service** — the phone booted, the tile was tapped, the app was opened — and never on a rebuild,
because a settings change must not throw the screen you are looking at into the background.

Android since 10 refuses to bring another app's activity up from the background, and a proxy that
starts by itself is exactly that. The one permission that makes it legal is "display over other
apps": the screen asks for it, and a launch the system still dropped ends in one notification
rather than in silence. Package names are stored, not labels — a label is translated and renamed by
its author.

## VPN mode (tun)

Off by default, and deliberately so. In VPN mode the app makes a `VpnService` interface and the
kernel takes its traffic from it, which means two things at once: every app on the phone is carried
without any proxy settings, and the system reports a VPN — so the apps that refuse to work "with a
VPN on" refuse again. That is the trade, and it is the person's to make with a switch.

The interface belongs to the app, not to the kernel: `VpnService.Builder` makes it, and the kernel
reads packets from the descriptor handed to it in `XRAY_TUN_FD`. Xray has a `tun` inbound for
exactly this, so no tun2socks library is involved. Two details are what make it work rather than
loop:

- the app excludes itself (`addDisallowedApplication`), because the kernel's own uplink is a socket
  of this same app and has to leave through the physical network, not back into the tunnel;
- the tun inbound sniffs HTTP/TLS/QUIC, because at layer 3 there are no names — without sniffing the
  domain lists would never match, and "ru direct" would stop meaning anything.

DNS from the tunnel goes through the server as well: a resolver answered directly would name every
site the phone visits, and that is the leak this whole app exists to close.

## Traffic counter

The numbers are the kernel's own, not a guess made from socket reads. The config carries
`"stats": {}`, the API door on `127.0.0.1:12099` and a routing rule that sends that door to the
kernel's own `api` handler; the flags that actually switch counting on live in `policy.system`
(`statsInboundUplink`, `statsInboundDownlink`) — the per-level ones in `policy.levels` cover users
and leave the door counters silent, which answers every query with `{}` and looks like a broken
feature.

Reading is the kernel's own command line, `libxray.so api statsquery -pattern "inbound>>>" -reset`,
rather than a gRPC client: the alternative is a protobuf schema and a library in the APK for two
integers. `-reset` is the point — the kernel hands out what it counted and starts again from zero,
so the counters move into the app's own sums in one step.

The sums then live in two places on purpose: the session counter is this connection (it starts
where the clock does), and the lifetime counter is in `SharedPreferences`. Restarting the kernel
on a network change, installing an update or rebooting the phone therefore does not lose the count;
the last reading is taken before the kernel is stopped, and the API adds nothing to the total
between readings. Everything is summed across all doors (SOCKS, HTTP, both WhatsApp ports) except
the API door itself, which counts questions rather than traffic.

## Requirements

Android 13 (API 33) or newer. The app ships only `arm64-v8a`: the kernel is built for that
architecture, and carrying the others would double the download for nobody.

## Build

```sh
./scripts/fetch-core.sh          # Xray kernel + geoip/geosite, checksum verified
./scripts/fetch-mieru.sh         # mieru client for android-arm64, checksum verified
./gradlew assembleDebug          # needs an Android SDK
```

A signed release takes three environment variables and a keystore of your own:

```sh
export BYECENSOR_KEYSTORE=/path/to/your.jks
export BYECENSOR_KEYSTORE_PASS=…
export BYECENSOR_KEY_ALIAS=byecensor      # optional, defaults to byecensor
./gradlew assembleRelease
```

Before anything is published, the built file is checked:

```sh
./scripts/check-apk.sh app/build/outputs/apk/release/app-release.apk
```

It fails when the APK has no `lib/arm64-v8a/libxray.so`, no `lib/arm64-v8a/libmieru.so`, no
`geoip.dat`/`geosite.dat`, is suspiciously small or is unsigned. This exists because 0.8.4 was released built without `fetch-core.sh`: the APK was
6.3 MB instead of 22, and the app answered "no kernel" on the phone.

CI builds a debug APK, runs the unit tests and runs the same check on every push to `main` or `master`
and on every pull request.

## Tests

```sh
./gradlew testDebugUnitTest
```

The tests cover what a phone cannot check for us: share-link parsing for all four protocols, the
generated kernel config (including that a proxy without a password is refused), and the priority of
the two domain lists.

## What cannot use it

Without tun mode, the proxy is reachable only by apps that have their own proxy settings. Telegram
does. Firefox does with an extension (Proxy Toggle works with SOCKS5 and a password). Chrome has no
proxy settings at all on Android, and neither does YouTube; WhatsApp's proxy feature speaks its own
protocol, not SOCKS5. With tun mode on, this paragraph stops applying — everything is carried — and
the price is the VPN badge described above.

## Android pitfalls worth remembering

Each of these cost an evening, and each looks like something else from the outside.

- **A child process inherits nothing.** Java's launcher gives a child stdio only, and clearing
  `FD_CLOEXEC` is not enough — the descriptor is gone anyway. The kernel is started by our own
  `fork` + `dup2` + `execve` (`app/src/main/cpp/fdpass.c`) precisely so the tun descriptor can be
  handed over as `XRAY_TUN_FD=3`.
- **An app excluded from a VPN stays bound to a network that no longer exists.** After tun mode is
  switched off, the process can be left with a network that has no DNS: `x.uvw.ru` resolves from
  every other app and not from this one, and any child started from here inherits the hole.
  `bindProcessToNetwork(null)` when the interface goes down and before each start repairs it.
- **Never do kernel work on the main thread.** Starting the mieru client waits for its port and
  stopping the kernel waits for its process; both on the main thread is an ANR the first time
  somebody taps a profile. All of it runs on one worker (`kernel-rebuild`).
- **A list rebuilt on a timer swallows taps.** Rebuilding the configuration list every second meant
  a tap could land on a view that was already being discarded, and "switch profile" needed twenty
  taps. Rebuild only when the content actually changed.
- **The mieru client cannot resolve a server name on Android** (a Go child looks in
  `/etc/resolv.conf`; names live in netd). A profile with `domainName` connects to nothing while
  the same profile with `ipAddress` works. The app resolves the name itself and hands the client
  an address, keeping the name in the stored profile.

## Licence

The app code is MIT. The Xray kernel is downloaded at build time and carries its own licence
(MPL-2.0); see the Xray-core repository.
