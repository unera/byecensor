package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject

/**
 * The xray config, built from one server and the local settings.
 *
 * Two decisions live here and nowhere else:
 *
 * 1. the inbound is a SOCKS proxy with a username and a password. That is the normal mode of this
 *    app: a local proxy an app can be pointed at, with no VPN and no "turn off your VPN" screens.
 *    The tun interface is an option on top of it (@param tun) — off by default, and its presence in
 *    the config is the only thing that changes;
 * 2. routing is a mode, not a script: "everything through the proxy", "Russian addresses
 *    direct" and "direct by default" cover what people actually do. Anything more is a
 *    config editor, and this app is not one.
 *
 * A mieru profile and a naive server are the exception that proves the rule above: xray still
 * owns the routing, but its uplink is a SOCKS door on loopback that the local client (mieru or
 * naive) serves. The rules, the domain lists and the counters therefore work unchanged, and the
 * two engines are one more way out of the phone.
 */
object Config {
    /** Where the app listens: loopback only, because nobody else should reach it. */
    const val LISTEN = "127.0.0.1"

    /**
     * The kernel's config.
     *
     * The local SOCKS is always there: that is what makes this app usable — an app is pointed at
     * `127.0.0.1` once and never touched again. The switch only decides whether that traffic goes
     * to a server or straight out, and the domain list decides what goes straight out either way.
     *
     * @param server - the chosen upstream; null with [viaServer] true is a mistake, not a state.
     * @param port - the local SOCKS port.
     * @param user - the SOCKS username; required, because an open local proxy is a gift to
     *   anything else on the phone.
     * @param password - the SOCKS password, same reason.
     * @param directDomains - domains that must not go through the server (`ru` covers a country).
     * @param viaServer - false means everything goes direct, which is a proxy that is up and unused.
     * @param apiPort - where the stats API listens on loopback; 0 turns the counters off.
     * @param uplinkPort - the loopback SOCKS door of the local client (mieru, naive, hysteria2 or
     *   tuic); required with such a server, ignored otherwise.
     * @param directDomains2 - names of the servers this app talks to itself (the mieru client's
     *   server). They are routed direct and before every other rule: sending them through the
     *   proxy would send the connection to the uplink back into the uplink.
     * @param directIps - the same for literal addresses.
     * @param tun - true when the app's own VpnService has a tun interface up and the kernel should
     *   take its traffic from it. The descriptor itself is not a config value: the kernel reads the
     *   number from `XRAY_TUN_FD`, which only the process that started it can set.
     * @returns the JSON the kernel reads.
     */
    fun build(
        server: Server?,
        port: Int,
        user: String,
        password: String,
        directDomains: List<String> = emptyList(),
        proxyDomains: List<String> = emptyList(),
        viaServer: Boolean = true,
        httpPort: Int = 0,
        waChatPort: Int = 0,
        waMediaPort: Int = 0,
        waCertFile: String? = null,
        waKeyFile: String? = null,
        mux: Boolean = true,
        apiPort: Int = 0,
        uplinkPort: Int = 0,
        tun: Boolean = false,
        directDomains2: List<String> = emptyList(),
        directIps: List<String> = emptyList(),
        uplinkUser: String = "",
        uplinkPass: String = "",
    ): JSONObject {
        require(port in 1024..65535) { tr("порт должен быть от 1024 до 65535") }
        require(user.isNotBlank()) { tr("нужен логин SOCKS: без него к прокси подключится кто угодно") }
        require(password.isNotBlank()) { tr("нужен пароль SOCKS: без него к прокси подключится кто угодно") }
        if (viaServer && server == null) {
            throw IllegalArgumentException(tr("нужен сервер: без него прокси некуда идти"))
        }

        val inbound = JSONObject()
            .put("tag", "socks-in")
            .put("listen", LISTEN)
            .put("port", port)
            .put("protocol", "socks")
            .put("settings", JSONObject()
                .put("auth", "password")
                .put("udp", true)
                .put("accounts", JSONArray().put(JSONObject().put("user", user).put("pass", password))))

        // a second door, for apps that speak HTTP proxy and not SOCKS — a browser, mostly.
        // Same credentials, because a proxy without them is open to every app on the phone.
        val inbounds = JSONArray().put(inbound)
        if (httpPort > 0) {
            inbounds.put(JSONObject()
                .put("tag", "http-in")
                .put("listen", LISTEN)
                .put("port", httpPort)
                .put("protocol", "http")
                .put("settings", JSONObject()
                    .put("auth", "password")
                    .put("accounts", JSONArray().put(JSONObject().put("user", user).put("pass", password)))))
        }

        // the stats API: a door the app itself talks to, on loopback and nothing else. It is the
        // only way to ask the kernel how much it carried, and the counters live in its memory.
        if (apiPort > 0) {
            inbounds.put(JSONObject()
                .put("tag", "api")
                .put("listen", LISTEN)
                .put("port", apiPort)
                .put("protocol", "dokodemo-door")
                .put("settings", JSONObject().put("address", LISTEN)))
        }

        // WhatsApp's own proxy ports. The client expects the same thing Meta's proxy does:
        // TLS on the chat port (self-signed, which the client accepts) and raw TCP on the media
        // port. Both are plain forwarders — the end-to-end encryption stays inside the client,
        // and we only hand the bytes to the tunnel.
        if (waChatPort > 0 && waCertFile != null && waKeyFile != null) {
            inbounds.put(JSONObject()
                .put("tag", "wa-chat")
                .put("listen", LISTEN)
                .put("port", waChatPort)
                .put("protocol", "dokodemo-door")
                .put("settings", JSONObject()
                    .put("address", "g.whatsapp.net")
                    .put("port", 5222)
                    .put("network", "tcp")
                    .put("followRedirect", false))
                .put("streamSettings", JSONObject()
                    .put("network", "tcp")
                    .put("security", "tls")
                    .put("tlsSettings", JSONObject().put("certificates", JSONArray().put(
                        JSONObject().put("certificateFile", waCertFile).put("keyFile", waKeyFile),
                    )))))
        }
        if (waMediaPort > 0) {
            inbounds.put(JSONObject()
                .put("tag", "wa-media")
                .put("listen", LISTEN)
                .put("port", waMediaPort)
                .put("protocol", "dokodemo-door")
                .put("settings", JSONObject()
                    .put("address", "whatsapp.net")
                    .put("port", 443)
                    // TCP only, on purpose: with "tcp,udp" the door stopped answering altogether
                    // on the kernel we ship (24.0.0), and a media port that is dead is worse than
                    // one without UDP. Calls still work over TCP, they just report a worse line.
                    .put("network", "tcp")
                    .put("followRedirect", false)))
        }

        // The tun interface, when the app's VpnService made one. Appended last on purpose: the
        // SOCKS door stays the first inbound, because it is the one app settings point at.
        if (tun) {
            inbounds.put(JSONObject()
                .put("tag", "tun")
                .put("port", 0)
                .put("protocol", "tun")
                .put("settings", JSONObject().put("name", "byecensor0").put("mtu", 1500))
                // at layer 3 there are no names: without sniffing the domain rules would never
                // match, and "ru direct" would stop meaning anything in tun mode
                .put("sniffing", JSONObject()
                    .put("enabled", true)
                    .put("destOverride", JSONArray().put("http").put("tls").put("quic"))))
        }

        val outbounds = JSONArray()
        if (server != null && viaServer) {
            outbounds.put(uplink(server, mux, uplinkPort, uplinkUser, uplinkPass))
        }
        outbounds.put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
        outbounds.put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        // the resolver the tunnel's own DNS questions are handed to: a TCP one, because UDP
        // through a proxy is the first thing to break and a broken resolver looks like "no internet"
        if (tun && viaServer) {
            outbounds.put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
        }

        val rules = JSONArray()
        // The servers this app talks to itself go direct, and go first: in tun mode a rule that
        // sends the mieru server through the proxy is a loop, and a loop looks like "no internet".
        val ownDomains = directDomains2.map { it.trim() }.filter { it.isNotBlank() }
        if (ownDomains.isNotEmpty()) {
            rules.put(JSONObject().put("type", "field")
                .put("domain", JSONArray(ownDomains))
                .put("outboundTag", "direct"))
        }
        val ownIps = directIps.map { it.trim() }.filter { it.isNotBlank() }
        if (ownIps.isNotEmpty()) {
            rules.put(JSONObject().put("type", "field")
                .put("ip", JSONArray(ownIps))
                .put("outboundTag", "direct"))
        }
        // the API door answers from the kernel itself; without this rule the kernel has nowhere
        // to send it and the query dies on "failed to dial"
        if (apiPort > 0) {
            rules.put(JSONObject().put("type", "field")
                .put("inboundTag", JSONArray().put("api"))
                .put("outboundTag", "api"))
        }
        if (!viaServer) {
            // the proxy is up but carries nothing: every request leaves the phone as itself
            rules.put(JSONObject().put("type", "field")
                .put("network", "tcp,udp")
                .put("outboundTag", "direct"))
        } else {
            // DNS from the tunnel goes through the server as well: a resolver reached directly
            // would name every site the phone visits, which is the leak this app exists to close
            if (tun) {
                rules.put(JSONObject().put("type", "field")
                    .put("inboundTag", JSONArray().put("tun"))
                    .put("port", "53")
                    .put("outboundTag", "dns-out"))
            }
            // "always through the server" comes first: rules are read top to bottom, and a name on
            // both lists means the person wanted it proxied, not spared. Names and addresses are
            // separate fields in the kernel — a list may hold both, so it becomes two rules.
            val (throughNames, throughIps) = Routing.split(proxyDomains)
            if (throughNames.isNotEmpty()) {
                rules.put(JSONObject().put("type", "field")
                    .put("domain", JSONArray(throughNames))
                    .put("outboundTag", "proxy"))
            }
            if (throughIps.isNotEmpty()) {
                rules.put(JSONObject().put("type", "field")
                    .put("ip", JSONArray(throughIps))
                    .put("outboundTag", "proxy"))
            }
            // the WhatsApp doors carry their own destination, so they need a rule of their own:
            // otherwise the domain rules would send g.whatsapp.net straight out
            val waTags = JSONArray()
            if (waChatPort > 0) waTags.put("wa-chat")
            if (waMediaPort > 0) waTags.put("wa-media")
            if (waTags.length() > 0) {
                rules.put(JSONObject().put("type", "field")
                    .put("inboundTag", waTags)
                    .put("outboundTag", "proxy"))
            }
            val (directNames, directIps) = Routing.split(directDomains)
            if (directNames.isNotEmpty()) {
                rules.put(JSONObject().put("type", "field")
                    .put("domain", JSONArray(directNames))
                    .put("outboundTag", "direct"))
            }
            if (directIps.isNotEmpty()) {
                rules.put(JSONObject().put("type", "field")
                    .put("ip", JSONArray(directIps))
                    .put("outboundTag", "direct"))
            }
        }

        val root = JSONObject()
            .put("log", JSONObject().put("access", "none").put("loglevel", "warning"))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("routing", JSONObject().put("domainStrategy", "IPIfNonMatch").put("rules", rules))

        // DNS over HTTPS, and through the proxy like everything else: plain UDP:53 to a foreign
        // resolver fails on a lot of servers, and a resolver that answers directly tells the
        // provider every name the phone asked for. `local` means "resolve the resolver's own name
        // with the address, not through this DNS".
        if (tun && viaServer) {
            root.put("dns", JSONObject().put("servers", JSONArray()
                .put("https+local://1.1.1.1/dns-query")
                .put("https+local://8.8.8.8/dns-query")
                // plain DNS over TCP as the last resort: a DoH endpoint can itself be blocked on
                // the far side, and TCP goes through a proxy that drops UDP without complaint
                .put("tcp://1.1.1.1")
                .put("tcp://8.8.8.8")))
        }

        if (apiPort > 0) {
            // the counters are off until they are asked for, and they are asked for in "system":
            // the per-level flags cover users, not doors, and with them alone the numbers never
            // appear (checked against the kernel: statsquery answered an empty object)
            root.put("stats", JSONObject())
                .put("api", JSONObject().put("tag", "api").put("services", JSONArray().put("StatsService")))
                .put("policy", JSONObject()
                    .put("system", JSONObject()
                        .put("statsInboundUplink", true)
                        .put("statsInboundDownlink", true))
                    .put("levels", JSONObject()
                        .put("0", JSONObject().put("handshake", 4).put("connIdle", 300))))
            return root
        }

        return root.put("policy", JSONObject().put("levels", JSONObject()
            .put("0", JSONObject().put("handshake", 4).put("connIdle", 300))))
    }

    /**
     * The outbound the rules call "proxy": the server itself, or the door the local client
     * (mieru or naive) opens on loopback.
     *
     * Same tag either way, because for everything above it — the routing rules, the domain lists,
     * the WhatsApp doors — it is the same thing: where traffic goes when it is not direct.
     */
    private fun uplink(
        server: Server,
        mux: Boolean,
        uplinkPort: Int,
        uplinkUser: String = "",
        uplinkPass: String = "",
    ): JSONObject {
        if (!Server.isLocalClient(server.protocol)) {
            return server.outbound(mux)
        }
        require(uplinkPort in 1024..65535) {
            tr("нужен локальный порт клиента (mieru/naive): без него трафику некуда идти")
        }
        val door = JSONObject().put("address", LISTEN).put("port", uplinkPort)
        if (uplinkUser.isNotBlank() && uplinkPass.isNotBlank() && server.protocol != Server.BYEDPI) {
            // the local client's SOCKS door is password-protected: any app on the phone could
            // otherwise use it directly, past our auth, routing and counters. ByeDPI has no
            // authentication at all — a users block there would only make xray offer a method
            // the client never advertised
            door.put("users", JSONArray().put(
                JSONObject().put("user", uplinkUser).put("pass", uplinkPass),
            ))
        }
        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "socks")
            .put("settings", JSONObject().put("servers", JSONArray().put(door)))
            // the client is a process on this phone: nothing to negotiate, no TLS to hide behind
            .put("streamSettings", JSONObject().put("network", "tcp").put("security", "none"))
    }
}
