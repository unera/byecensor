package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turning a Hysteria2/TUIC server into the config the local sing-box client reads.
 *
 * Both protocols carry their traffic over QUIC with TLS, and the xray kernel cannot dial either
 * of them: like mieru and naive, they are a client process of their own, pointed at by xray's
 * uplink through the SOCKS door it opens on loopback. One binary (libsingbox.so) speaks both,
 * so the app builds one config per start: the protected door on loopback, the one outbound, and
 * the final rule that sends everything there — routing, domain lists and counters stay in xray.
 *
 * DNS is the one thing a standalone sing-box cannot get on Android: its `local` transport reads
 * /etc/resolv.conf, which does not exist there, and falls back to 127.0.0.1:53 (measured: every
 * connection ended in `lookup xt.uvw.ru: read udp [::1]:…: connection refused`). The app knows
 * the DNS servers of the current network, so it hands them over in the config.
 */
object SingBox {
    /**
     * The client config: a SOCKS door on loopback and the single outbound to [server].
     *
     * @param dnsServers the network's DNS servers (from ConnectivityManager) — sing-box cannot
     *   discover them on Android by itself. Empty keeps sing-box's own default.
     */
    fun clientConfig(
        server: Server,
        socksPort: Int,
        user: String,
        password: String,
        dnsServers: List<String> = emptyList(),
        serverAddress: String = server.host,
    ): JSONObject {
        val outbound = JSONObject()
            .put("type", server.protocol)
            .put("tag", "proxy")
            .put("server", serverAddress)
            .put("server_port", server.port)
            .put(
                "tls",
                JSONObject()
                    .put("enabled", true)
                    .put("server_name", server.sni.ifBlank { server.host }),
            )
        when (server.protocol) {
            Server.HYSTERIA2 -> outbound.put("password", server.secret)
            Server.TUIC -> outbound.put("uuid", server.user).put("password", server.secret)
            else -> throw IllegalArgumentException(tr("протокол не поддержан: {}", server.protocol))
        }
        val inbound = JSONObject()
            .put("type", "socks")
            .put("tag", "socks-in")
            .put("listen", Config.LISTEN)
            .put("listen_port", socksPort)
        if (user.isNotBlank() && password.isNotBlank()) {
            inbound.put(
                "users",
                JSONArray().put(JSONObject().put("username", user).put("password", password)),
            )
        }
        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(outbound))
            .put("route", JSONObject().put("final", "proxy"))
        // The server address was already resolved by the app through Android's own resolver.
        // sing-box's DNS would send queries straight at the Wi-Fi router, and routers commonly
        // refuse UDP/53 from the phone (the log said "192.168.1.1:53: connection refused") — so
        // when the server is an IP literal there is nothing left for sing-box to look up.
        if (dnsServers.isNotEmpty() && !Mieru.isIpLiteral(serverAddress)) {
            val servers = JSONArray()
            for ((index, address) in dnsServers.withIndex()) {
                servers.put(
                    JSONObject()
                        .put("type", "udp")
                        .put("tag", "dns-$index")
                        .put("server", address),
                )
            }
            root.put("dns", JSONObject().put("servers", servers))
            // the outbound's server is a hostname: resolve it through the phone's own DNS
            outbound.put("domain_resolver", "dns-0")
        }
        return root
    }
}
