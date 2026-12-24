package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * One upstream server, parsed from a share link.
 *
 * The links people paste come from subscription panels: `vless://`, `vmess://` (base64 JSON),
 * `trojan://`, `ss://`, and mieru's own two — `mierus://` (a plain URL) and `mieru://` (a base64
 * protobuf client config), and NaiveProxy's `naive+https://` (there is no official scheme: the
 * issue is still open, and `naive+https://user:pass@host:port#name` is what the clients that do
 * understand naive agree on — a bare `naive://` means the same and is taken too). A mieru profile
 * also still arrives as the JSON the mieru client reads, so the same parser takes that too;
 * `hysteria2://` (or `hy2://`) and `tuic://` carry the two QUIC protocols with the same shape the
 * other clients write. [MIERU], [NAIVE], [HYSTERIA2] and [TUIC] mark the protocols whose kernel is
 * a local process this app starts itself, not a server xray dials.
 *
 * Parsing lives here, pure, so the rules are testable without a phone: what counts as a valid
 * link, what the remark is, which fields each protocol needs.
 */
data class Server(
    val id: String,
    val name: String,
    val protocol: String,
    val host: String,
    val port: Int,
    /** vless/vmess user id, trojan password, ss password. */
    val secret: String,
    val transport: String = "tcp",
    val security: String = "none",
    val sni: String = "",
    val path: String = "",
    val hostHeader: String = "",
    val flow: String = "",
    /** ss cipher and vmess encryption. */
    val method: String = "",
    /**
     * The TLS fingerprint the client presents, as xray names it: firefox, chrome, safari…
     *
     * Kept as a field rather than a constant because it is the one thing a link may need to change
     * after it was pasted: DPI learned to recognise the chrome hello next to vless, while the
     * firefox one still slips through, and a saved server must be editable to say so.
     */
    val fingerprint: String = "",
    /**
     * The first half of a credential pair where the protocol has one: mieru user name, TUIC uuid.
     * The password of the same pair is [secret], as for every other protocol.
     */
    val user: String = "",
    /**
     * The mieru profile exactly as it was pasted, JSON and all.
     *
     * mieru carries settings this app has no fields for — multiplexing level, handshake mode, the
     * traffic pattern that shapes the packets, several ports per server. Rewriting those into a
     * lossy model would quietly drop what makes mieru mieru, so the profile is kept whole and the
     * local client config is built from it.
     */
    val raw: String = "",
) {
    /** The xray outbound for this server, exactly as the kernel wants it. */
    fun outbound(mux: Boolean = true): JSONObject {
        require(protocol != MIERU) {
            tr("у mieru нет аутбаунда xray: трафик в него несёт локальный клиент")
        }
        require(protocol != NAIVE) {
            tr("у naive нет аутбаунда xray: трафик в него несёт локальный клиент")
        }
        require(protocol != HYSTERIA2 && protocol != TUIC && protocol != AMNEZIAWG &&
            protocol != BYEDPI) {
            tr("у этого протокола нет аутбаунда xray: трафик в него несёт локальный клиент")
        }
        val outbound = JSONObject().put("tag", "proxy").put("protocol", protocol)
        // Mux keeps one connection for every stream instead of opening a new one per request:
        // less churn means less to notice for the middlebox that resets connections on volume.
        // It cannot be combined with xtls-rprx-vision — the server then speaks another framing and
        // the kernel reports "unexpected response version" — so mux is only for plain vless/vmess.
        if (mux && flow.isBlank() && (protocol == "vless" || protocol == "vmess")) {
            // xray treats any negative concurrency as "mux disabled" (that is not new: v1.8.24 did
            // the same) — so the value has to be positive for mux to actually be on. And since
            // xray 26.x an empty xudpProxyUDP443 defaults to "reject": with the mux block present
            // every QUIC packet to UDP/443 was dropped before mux even looked at it, so "skip".
            outbound.put("mux", JSONObject()
                .put("enabled", true)
                .put("concurrency", 8)
                .put("xudpConcurrency", -1)
                .put("xudpProxyUDP443", "skip"))
        }
        when (protocol) {
            "vless" -> {
                val user = JSONObject().put("id", secret).put("encryption", "none")
                if (flow.isNotBlank()) user.put("flow", flow)
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(
                    JSONObject().put("address", host).put("port", port)
                        .put("users", JSONArray().put(user)),
                )))
            }
            "vmess" -> {
                val user = JSONObject().put("id", secret).put("security", method.ifBlank { "auto" })
                outbound.put("settings", JSONObject().put("vnext", JSONArray().put(
                    JSONObject().put("address", host).put("port", port)
                        .put("users", JSONArray().put(user)),
                )))
            }
            "trojan" -> outbound.put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", host).put("port", port).put("password", secret),
            )))
            "shadowsocks" -> outbound.put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", host).put("port", port)
                    .put("method", method).put("password", secret),
            )))
            else -> throw IllegalArgumentException(tr("протокол не поддержан: {}", protocol))
        }
        val stream = JSONObject()
        if (security == "tls" || security == "reality") {
            stream.put("security", security)
            val tls = JSONObject()
            if (sni.isNotBlank()) tls.put("serverName", sni)
            // firefox unless the link says otherwise: see the note on [fingerprint]
            tls.put("fingerprint", fingerprint.ifBlank { "firefox" })
            stream.put("tlsSettings", tls)
        }
        when (transport) {
            "ws" -> stream.put("network", "ws").put("wsSettings", JSONObject()
                .put("path", path.ifBlank { "/" })
                .put("headers", JSONObject().put("Host", hostHeader.ifBlank { host })))
            "grpc" -> stream.put("network", "grpc").put("grpcSettings", JSONObject()
                .put("serviceName", path))
            "http" -> stream.put("network", "http").put("httpSettings", JSONObject()
                .put("path", path.ifBlank { "/" })
                .put("host", JSONArray().put(hostHeader.ifBlank { host })))
            else -> stream.put("network", "tcp")
        }
        // Keep the tunnel connection alive and let the kernel notice a dead peer on its own,
        // instead of waiting for an application to time out.
        stream.put("sockopt", JSONObject()
            .put("tcpKeepAliveIdle", 45)
            .put("tcpKeepAliveInterval", 30))
        outbound.put("streamSettings", stream)
        return outbound
    }

    /** How the server is called on screen: the remark, or the address when there is none. */
    fun title(): String = name.ifBlank { "$host:$port" }

    /**
     * The server back as a share link, for the editor.
     *
     * Only the fields the app dials: what it cannot use it does not pretend to keep, so the link
     * it writes is the link it would accept back. The tests check that round trip.
     */
    fun link(): String {
        val remark = if (name.isBlank()) "" else "#" + URLEncoder.encode(name, "UTF-8")
        return when (protocol) {
            "vless" -> buildString {
                append("vless://").append(secret).append('@').append(address()).append('?')
                append("type=").append(transport)
                append("&security=").append(security)
                if (sni.isNotBlank()) append("&sni=").append(URLEncoder.encode(sni, "UTF-8"))
                if (path.isNotBlank()) append("&path=").append(URLEncoder.encode(path, "UTF-8"))
                if (hostHeader.isNotBlank()) {
                    append("&host=").append(URLEncoder.encode(hostHeader, "UTF-8"))
                }
                if (flow.isNotBlank()) append("&flow=").append(flow)
                if (fingerprint.isNotBlank()) append("&fp=").append(fingerprint)
                append(remark)
            }
            "trojan" -> buildString {
                append("trojan://").append(secret).append('@').append(address()).append('?')
                append("security=").append(security)
                if (sni.isNotBlank()) append("&sni=").append(URLEncoder.encode(sni, "UTF-8"))
                if (path.isNotBlank()) append("&path=").append(URLEncoder.encode(path, "UTF-8"))
                if (hostHeader.isNotBlank()) {
                    append("&host=").append(URLEncoder.encode(hostHeader, "UTF-8"))
                }
                if (fingerprint.isNotBlank()) append("&fp=").append(fingerprint)
                append(remark)
            }
            "vmess" -> {
                val json = JSONObject()
                    .put("v", "2").put("ps", name)
                    .put("add", host).put("port", port)
                    .put("id", secret).put("scy", method.ifBlank { "auto" })
                    .put("net", transport)
                    .put("tls", if (security == "tls") "tls" else "")
                    .put("sni", sni).put("host", hostHeader).put("path", path)
                if (fingerprint.isNotBlank()) json.put("fp", fingerprint)
                "vmess://" + Base64.getEncoder().encodeToString(json.toString().toByteArray())
            }
            "shadowsocks" -> {
                val credentials = Base64.getEncoder()
                    .encodeToString("$method:$secret".toByteArray())
                "ss://$credentials@${address()}$remark"
            }
            // the editor still shows the profile JSON: it is the one form every mieru field is
            // visible in, while [mierusLink] is the short share link for handing to another client
            MIERU -> mieruProfile()
            NAIVE -> naiveLink()
            HYSTERIA2 -> hysteria2Link()
            TUIC -> tuicLink()
            AMNEZIAWG -> raw.trim() + "\n"
            BYEDPI -> ""
            else -> ""
        }
    }

    /** host:port, with brackets when the host is an IPv6 literal. */
    private fun address(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    /**
     * The mieru profile, pretty-printed when it parses.
     *
     * A pasted profile is kept as given and only reformatted for reading; one built from the fields
     * of this object (a profile this app assembled itself) is written out in full.
     */
    fun mieruProfile(): String {
        if (raw.isNotBlank()) {
            return runCatching { JSONObject(raw).toString(2) }.getOrDefault(raw)
        }
        return JSONObject()
            .put("profileName", title())
            .put("user", JSONObject().put("name", user).put("password", secret))
            .put("servers", JSONArray().put(JSONObject()
                .put("ipAddress", host)
                .put("portBindings", JSONArray().put(JSONObject()
                    .put("port", port)
                    .put("protocol", transport.uppercase())))))
            .toString(2)
    }

    /**
     * Every address this profile may dial: the servers of a mieru profile, split into names and
     * literals.
     *
     * The cascade xray → mieru must never send the connection to the mieru server back into the
     * tunnel: in tun mode that is a loop, and a loop looks like "the internet is gone". The app
     * keeps these addresses out of the proxy rules by routing them direct, and it takes them from
     * the profile itself, because a profile can list several servers and both kinds of address.
     */
    fun mieruServerAddresses(): Pair<List<String>, List<String>> {
        val profile = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList<String>() to emptyList()
        val servers = profile.optJSONArray("servers") ?: return emptyList<String>() to emptyList()
        val domains = LinkedHashSet<String>()
        val addresses = LinkedHashSet<String>()
        for (index in 0 until servers.length()) {
            val server = servers.optJSONObject(index) ?: continue
            val ip = server.optString("ipAddress").trim()
            val domain = server.optString("domainName").trim()
            if (ip.isNotBlank()) {
                if (IP_LITERAL.matches(ip)) addresses.add(ip) else domains.add(ip)
            }
            if (domain.isNotBlank()) domains.add(domain)
        }
        return domains.toList() to addresses.toList()
    }

    /**
     * The same server under another name.
     *
     * A name is not part of what makes a server ([ServerList.signature] does not look at it), so
     * this changes only what people read — but for mieru it has to rename the profile itself too,
     * because the profile is what the local client is handed, and its `profileName` is the name
     * that profile carries.
     */
    fun renamed(name: String): Server {
        val trimmed = name.trim()
        if (trimmed.isBlank() || trimmed == this.name) return this
        if (protocol != MIERU) return copy(name = trimmed)
        val profile = runCatching { JSONObject(raw) }.getOrNull() ?: return copy(name = trimmed)
        profile.put("profileName", trimmed)
        return copy(name = trimmed, raw = profile.toString())
    }

    /**
     * The profile back as a `mierus://` share link, for handing to another client.
     *
     * The profile carries more than this object models — several ports, mtu, the multiplexing
     * level — so the link is assembled from the raw profile when there is one. A [Server] put
     * together from fields alone (not from a pasted profile) still yields a link, with the one
     * port it knows.
     */
    fun mierusLink(): String {
        val profile = runCatching { JSONObject(raw) }.getOrNull()
        val user = profile?.optJSONObject("user")
        val name = user?.optString("name")?.ifBlank { this.user } ?: this.user
        val password = user?.optString("password")?.ifBlank { secret } ?: secret
        val profileName = profile?.optString("profileName")?.ifBlank { name } ?: name
        val host = profile?.optJSONArray("servers")?.optJSONObject(0)?.let {
            it.optString("ipAddress").ifBlank { it.optString("domainName") }
        }?.ifBlank { this.host } ?: this.host
        val bindings = profile?.optJSONArray("servers")?.optJSONObject(0)
            ?.optJSONArray("portBindings")
        val pairs = mutableListOf<Pair<String, String>>()
        if (bindings != null && bindings.length() > 0) {
            for (i in 0 until bindings.length()) {
                val binding = bindings.optJSONObject(i) ?: continue
                val protocol = binding.optString("protocol", "TCP").ifBlank { "TCP" }
                val port = binding.optInt("port", 0)
                val range = binding.optString("portRange")
                if (port > 0) pairs += port.toString() to protocol
                else if (range.isNotBlank()) pairs += range to protocol
            }
        } else {
            pairs += port.toString() to transport.uppercase()
        }
        val query = buildString {
            for ((index, pair) in pairs.withIndex()) {
                if (index > 0) append('&')
                append("port=").append(pair.first)
                append("&protocol=").append(pair.second)
            }
            append("&profile=").append(URLEncoder.encode(profileName, "UTF-8"))
            val mtu = profile?.optInt("mtu", 0) ?: 0
            if (mtu > 0) append("&mtu=").append(mtu)
            val level = profile?.optJSONObject("multiplexing")?.optString("level")
            if (!level.isNullOrBlank()) append("&multiplexing=").append(level)
        }
        return "mierus://$name:$password@$host?$query"
    }

    /**
     * The server as a NaiveProxy share link: `naive+https://user:pass@host:port#name`.
     *
     * NaiveProxy has no share-link format of its own — the issue asking for one has been open for
     * years — and this is the shape the clients that do understand naive (NekoBox and the forks
     * of it) write and read back. `https` and `quic` are the two transports the client speaks.
     */
    fun naiveLink(): String {
        val scheme = if (transport == "quic") "naive+quic" else "naive+https"
        val auth = "${encodedUser(user)}:${encodedUser(secret)}"
        val remark = if (name.isBlank()) "" else "#" + encodedUser(name)
        return "$scheme://$auth@${address()}$remark"
    }

    /**
     * The server as a Hysteria2 share link: `hysteria2://password@host:port?sni=…#name`, the shape
     * v2rayN and friends write.
     */
    fun hysteria2Link(): String {
        val remark = if (name.isBlank()) "" else "#" + encodedUser(name)
        val query = if (sni.isNotBlank()) "?sni=" + encodedUser(sni) else ""
        return "hysteria2://${encodedUser(secret)}@${address()}$query$remark"
    }

    /**
     * The server as a TUIC share link: `tuic://uuid:password@host:port?sni=…#name`.
     */
    fun tuicLink(): String {
        val auth = "${encodedUser(user)}:${encodedUser(secret)}"
        val remark = if (name.isBlank()) "" else "#" + encodedUser(name)
        val query = if (sni.isNotBlank()) "?sni=" + encodedUser(sni) else ""
        return "tuic://$auth@${address()}$query$remark"
    }

    /** Percent-encode a user, password or remark for the userinfo part of a URL. */
    private fun encodedUser(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        /** The protocol name of a mieru profile: a local client process, not a wire protocol. */
        const val MIERU = "mieru"

        /** The protocol name of a naive server: also a local client process, like mieru. */
        const val NAIVE = "naive"

        /** Hysteria 2 over QUIC: a local sing-box client, started the same way as mieru and naive. */
        const val HYSTERIA2 = "hysteria2"

        /** TUIC over QUIC: the same local sing-box client, its own outbound type. */
        const val TUIC = "tuic"

        /** AmneziaWG: a WireGuard-profile with obfuscation, carried by the awgsocks client. */
        const val AMNEZIAWG = "amneziawg"

        /** ByeDPI: not a wire protocol at all, a local DPI-bypass proxy xray dials on loopback. */
        const val BYEDPI = "byedpi"

        /** Whether the protocol's kernel is a process this app starts itself, not xray's own dial. */
        fun isLocalClient(protocol: String): Boolean =
            protocol == MIERU || protocol == NAIVE || protocol == HYSTERIA2 || protocol == TUIC ||
                protocol == AMNEZIAWG || protocol == BYEDPI

        /** A dotted quad. Anything else in `ipAddress` is treated as a name — see [mieruServerAddresses]. */
        private val IP_LITERAL = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /**
         * The servers out of one pasted entry: one for a share link, several for a mieru client
         * config that carries more than one profile.
         *
         * This is the list-returning sibling of [parse]; the single [parse] is its first result.
         */
        fun parseMany(text: String): List<Server> {
            val link = text.trim()
            return when {
                link.startsWith("mierus://", true) -> listOfNotNull(parseMierus(link))
                link.startsWith("mieru://", true) -> parseMieru(link)
                link.startsWith("naive+", true) || link.startsWith("naive://", true) ->
                    listOfNotNull(parseNaive(link))
                link.startsWith("hysteria2://", true) || link.startsWith("hy2://", true) ->
                    listOfNotNull(parseHysteria2(link))
                link.startsWith("tuic://", true) -> listOfNotNull(parseTuic(link))
                AmneziaWg.looksLikeConfig(link) -> listOfNotNull(AmneziaWg.server(link))
                link.startsWith("vpn://", true) ->
                    listOfNotNull(AmneziaWg.decodeVpnLink(link)?.let { AmneziaWg.server(it.conf, it.name) })
                link.startsWith("amnezia+data://", true) ->
                    listOfNotNull(AmneziaWg.decodeSchemeLink(link)?.let { AmneziaWg.server(it.conf, it.name) })
                link.startsWith("amneziawg://", true) || link.startsWith("awg://", true) ||
                    link.startsWith("wireguard://", true) || link.startsWith("wg://", true) ->
                    listOfNotNull(AmneziaWg.decodeSchemeLink(link)?.let { AmneziaWg.server(it.conf, it.name) })
                link.startsWith("vless://", true) -> listOfNotNull(parseVless(link))
                link.startsWith("vmess://", true) -> listOfNotNull(parseVmess(link))
                link.startsWith("trojan://", true) -> listOfNotNull(parseTrojan(link))
                link.startsWith("ss://", true) -> listOfNotNull(parseShadowsocks(link))
                link.startsWith("{") -> parseJson(link)
                else -> emptyList()
            }
        }

        /** @returns the first server, or null when the text is not a link we understand. */
        fun parse(text: String): Server? = parseMany(text).firstOrNull()

        /** Every server found in a pasted text: subscription bodies are one link per line. */
        fun parseAll(text: String): List<Server> {
            // a .conf is a multi-line document, not a list of links
            if (AmneziaWg.looksLikeConfig(text)) return listOfNotNull(AmneziaWg.server(text))
            return text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .flatMap { parseMany(it) }
                .toList()
        }

        /**
         * mieru profiles out of pasted JSON.
         *
         * Two shapes are accepted because both are what people actually have at hand: a whole
         * client config (`profiles` with `activeProfile`) as `mieru export config` produces it, and
         * a single profile object — the piece a subscription hands out. Anything that is not a
         * profile with a user and at least one server port is not guessed at: it returns empty.
         */
        fun parseJson(text: String): List<Server> {
            val root = runCatching { JSONObject(text.trim()) }.getOrNull() ?: return emptyList()
            val profiles = root.optJSONArray("profiles")
            if (profiles != null) {
                return (0 until profiles.length())
                    .mapNotNull { profiles.optJSONObject(it)?.let { profile -> mieruOf(profile) } }
            }
            return listOfNotNull(mieruOf(root))
        }

        /** One mieru profile object as a [Server], or null when it is not one. */
        private fun mieruOf(profile: JSONObject): Server? {
            val user = profile.optJSONObject("user") ?: return null
            val name = user.optString("name")
            val password = user.optString("password")
            if (name.isBlank() || password.isBlank()) return null
            val servers = profile.optJSONArray("servers") ?: return null
            val first = servers.optJSONObject(0) ?: return null
            val host = first.optString("ipAddress").ifBlank { first.optString("domainName") }
            if (host.isBlank()) return null
            // the first binding with a single port: a range is a thing mieru handles better than
            // this screen does, and it stays in the profile that is handed to the client anyway
            val bindings = first.optJSONArray("portBindings") ?: return null
            val binding = (0 until bindings.length())
                .mapNotNull { bindings.optJSONObject(it) }
                .firstOrNull { it.optInt("port") > 0 } ?: return null
            val port = binding.optInt("port")
            val transport = binding.optString("protocol", "TCP").ifBlank { "TCP" }.lowercase()
            val title = profile.optString("profileName").ifBlank { "$host:$port" }
            return Server(
                id = "$MIERU:$title:${(name + password).hashCode()}:$host:$port",
                name = title,
                protocol = MIERU,
                host = host,
                port = port,
                secret = password,
                user = name,
                transport = transport,
                raw = profile.toString(),
            )
        }

        private fun parseVless(link: String): Server? {
            val body = link.removePrefix("vless://")
            val (auth, rest) = splitOnce(body, '@') ?: return null
            val (hostPort, query) = splitOnce(rest, '?') ?: (rest to "")
            val (host, port) = hostPortOf(hostPort) ?: return null
            val params = queryOf(query)
            val name = fragmentOf(rest).ifBlank { "$host:$port" }
            return Server(
                id = name + auth.hashCode(), name = name, protocol = "vless",
                host = host, port = port, secret = auth,
                transport = params["type"] ?: "tcp",
                security = params["security"] ?: "none",
                sni = params["sni"] ?: params["host"] ?: "",
                path = params["path"] ?: "",
                hostHeader = params["host"] ?: "",
                flow = params["flow"] ?: "",
                fingerprint = params["fp"] ?: "",
            )
        }

        private fun parseVmess(link: String): Server? {
            val raw = link.removePrefix("vmess://")
            val json = runCatching {
                JSONObject(String(Base64.getMimeDecoder().decode(raw), Charsets.UTF_8))
            }.getOrNull() ?: return null
            val host = json.optString("add")
            val port = json.optInt("port", 0)
            if (host.isBlank() || port <= 0) return null
            val name = json.optString("ps").ifBlank { "$host:$port" }
            return Server(
                id = name + json.optString("id").hashCode(), name = name, protocol = "vmess",
                host = host, port = port, secret = json.optString("id"),
                transport = json.optString("net", "tcp").ifBlank { "tcp" },
                security = if (json.optString("tls") == "tls") "tls" else "none",
                sni = json.optString("sni").ifBlank { json.optString("host") },
                path = json.optString("path"),
                hostHeader = json.optString("host"),
                method = json.optString("scy", "auto"),
                fingerprint = json.optString("fp"),
            )
        }

        private fun parseTrojan(link: String): Server? {
            val body = link.removePrefix("trojan://")
            val (secret, rest) = splitOnce(body, '@') ?: return null
            val (hostPort, query) = splitOnce(rest, '?') ?: (rest to "")
            val (host, port) = hostPortOf(hostPort) ?: return null
            val params = queryOf(query)
            val name = fragmentOf(rest).ifBlank { "$host:$port" }
            return Server(
                id = name + secret.hashCode(), name = name, protocol = "trojan",
                host = host, port = port, secret = secret,
                transport = params["type"] ?: "tcp",
                security = params["security"] ?: "tls",
                sni = params["sni"] ?: params["peer"] ?: "",
                path = params["path"] ?: "",
                hostHeader = params["host"] ?: "",
                fingerprint = params["fp"] ?: "",
            )
        }

        private fun parseShadowsocks(link: String): Server? {
            val body = link.removePrefix("ss://")
            val name = fragmentOf(body).ifBlank { body.take(24) }
            val withoutName = body.substringBefore('#')
            // two shapes exist: base64(method:pass)@host:port and base64(method:pass@host:port)
            val decodedWhole = runCatching {
                String(Base64.getMimeDecoder().decode(withoutName), Charsets.UTF_8)
            }.getOrNull()
            val part = if (withoutName.contains('@')) withoutName else decodedWhole ?: return null
            val (userinfo, hostPort) = splitOnce(part, '@') ?: return null
            val credentials = if (userinfo.contains(':')) userinfo else runCatching {
                String(Base64.getMimeDecoder().decode(userinfo), Charsets.UTF_8)
            }.getOrNull() ?: return null
            val (method, password) = splitOnce(credentials, ':') ?: return null
            val (host, port) = hostPortOf(hostPort) ?: return null
            return Server(
                id = name + password.hashCode(), name = name, protocol = "shadowsocks",
                host = host, port = port, secret = password, method = method,
            )
        }

        /**
         * One profile out of a `mierus://` link, or null when it is not one.
         *
         * The shape is `mierus://user:password@host?port=…&protocol=…&…`. `port` and `protocol`
         * repeat as pairs — a server may bind several ports, each with its own protocol — and a
         * `port` value of `start-end` means a whole range. `profile`, `mtu` and `multiplexing` are
         * read back; `handshake-mode` and `traffic-pattern` have no place on this screen, and
         * `traffic-pattern` is a base64 protobuf this app cannot re-serialize, so both are left
         * out rather than stored half-true.
         */
        private fun parseMierus(link: String): Server? {
            val body = link.removePrefix("mierus://")
            val (auth, rest) = splitOnce(body, '@') ?: return null
            val (address, query) = splitOnce(rest, '?') ?: (rest to "")
            val (name, password) = splitOnce(auth, ':') ?: return null
            val host = address.trim().removeSurrounding("[", "]")
            if (name.isBlank() || password.isBlank() || host.isBlank()) return null
            val params = queryPairs(query)
            val ports = params.filter { it.first == "port" }.map { it.second }
            val protocols = params.filter { it.first == "protocol" }.map { it.second }
            val profileName = params.firstOrNull { it.first == "profile" }?.second ?: name
            val mtu = params.firstOrNull { it.first == "mtu" }?.second?.toIntOrNull()
            val multiplexing = params.firstOrNull { it.first == "multiplexing" }?.second
            val bindings = JSONArray()
            for (i in 0 until maxOf(ports.size, protocols.size)) {
                val port = ports.getOrNull(i) ?: continue
                val protocol = protocols.getOrNull(i)?.uppercase()?.ifBlank { "TCP" } ?: "TCP"
                val binding = JSONObject()
                if (port.contains('-')) {
                    binding.put("portRange", port)
                } else {
                    binding.put("port", port.toIntOrNull() ?: continue)
                }
                binding.put("protocol", protocol)
                bindings.put(binding)
            }
            if (bindings.length() == 0) return null
            val profile = JSONObject()
                .put("profileName", profileName)
                .put("user", JSONObject().put("name", name).put("password", password))
                .put(
                    "servers",
                    JSONArray().put(
                        JSONObject().put("ipAddress", host).put("portBindings", bindings),
                    ),
                )
            if (mtu != null && mtu > 0) profile.put("mtu", mtu)
            if (!multiplexing.isNullOrBlank()) {
                profile.put("multiplexing", JSONObject().put("level", multiplexing))
            }
            return mieruOf(profile)
        }

        /**
         * A NaiveProxy link: `naive+https://user:pass@host:port#name` (also `naive+quic://`, and
         * a bare `naive://`, which means https).
         *
         * The query NekoBox allows (`sni`, `cert`, `extra-headers`) has no screen here and is left
         * out: the name in the address is the SNI the client presents, and with the domain in the
         * address that is what the server certificate is issued for.
         */
        private fun parseNaive(link: String): Server? {
            val scheme = link.substringBefore("://").lowercase()
            val proto = if (scheme == "naive") "https" else scheme.substringAfter("+", "")
            if (proto != "https" && proto != "quic") return null
            val body = link.substringAfter("://")
            val fragment = body.substringAfter('#', "")
            val rest = body.substringBefore('?').substringBefore('#')
            val (auth, hostPort) = splitOnce(rest, '@') ?: return null
            val (rawUser, rawPass) = splitOnce(auth, ':') ?: return null
            val user = runCatching { URLDecoder.decode(rawUser, "UTF-8") }.getOrDefault(rawUser)
            val password = runCatching { URLDecoder.decode(rawPass, "UTF-8") }.getOrDefault(rawPass)
            if (user.isBlank() || password.isBlank()) return null
            val uri = runCatching { java.net.URI("https://$hostPort") }.getOrNull() ?: return null
            val host = uri.host?.trim()?.removeSurrounding("[", "]") ?: return null
            if (host.isBlank()) return null
            val port = if (uri.port > 0) uri.port else 443
            val decoded = runCatching { URLDecoder.decode(fragment, "UTF-8") }.getOrDefault(fragment)
            val title = decoded.ifBlank { "$host:$port" }
            return Server(
                id = "$NAIVE:$title:${(user + password).hashCode()}:$host:$port",
                name = title,
                protocol = NAIVE,
                host = host,
                port = port,
                secret = password,
                user = user,
                transport = proto,
            )
        }

        /**
         * A Hysteria2 link: `hysteria2://password@host:port/?sni=…#name` (`hy2://` is the same).
         *
         * The userinfo is the server's password: Hysteria2 has no user name of its own, the
         * app's own server keeps the name in the config only for the journal. The query is read
         * for `sni` alone — obfs and bandwidth hints are not settings this screen has, and the
         * server is expected to work without them.
         */
        private fun parseHysteria2(link: String): Server? {
            val body = link.substringAfter("://")
            val fragment = body.substringAfter('#', "")
            val rest = body.substringBefore('?').substringBefore('#')
            val (auth, hostPort) = splitOnce(rest, '@') ?: return null
            val password = runCatching { URLDecoder.decode(auth, "UTF-8") }.getOrDefault(auth)
            if (password.isBlank()) return null
            val (host, port) = hostPortOf(hostPort) ?: return null
            val params = queryOf(body.substringAfter('?', "").substringBefore('#'))
            val decoded = runCatching { URLDecoder.decode(fragment, "UTF-8") }.getOrDefault(fragment)
            val title = decoded.ifBlank { "$host:$port" }
            return Server(
                id = "$HYSTERIA2:$title:${password.hashCode()}:$host:$port",
                name = title,
                protocol = HYSTERIA2,
                host = host,
                port = port,
                secret = password,
                transport = "quic",
                security = "tls",
                sni = params["sni"] ?: "",
            )
        }

        /**
         * A TUIC link: `tuic://uuid:password@host:port/?sni=…#name`.
         *
         * The uuid is kept in [user] and the password in [secret], the same pair shape as mieru.
         */
        private fun parseTuic(link: String): Server? {
            val body = link.substringAfter("://")
            val fragment = body.substringAfter('#', "")
            val rest = body.substringBefore('?').substringBefore('#')
            val (auth, hostPort) = splitOnce(rest, '@') ?: return null
            val (rawUuid, rawPass) = splitOnce(auth, ':') ?: return null
            val uuid = runCatching { URLDecoder.decode(rawUuid, "UTF-8") }.getOrDefault(rawUuid)
            val password = runCatching { URLDecoder.decode(rawPass, "UTF-8") }.getOrDefault(rawPass)
            if (uuid.isBlank() || password.isBlank()) return null
            val (host, port) = hostPortOf(hostPort) ?: return null
            val params = queryOf(body.substringAfter('?', "").substringBefore('#'))
            val decoded = runCatching { URLDecoder.decode(fragment, "UTF-8") }.getOrDefault(fragment)
            val title = decoded.ifBlank { "$host:$port" }
            return Server(
                id = "$TUIC:$title:${(uuid + password).hashCode()}:$host:$port",
                name = title,
                protocol = TUIC,
                host = host,
                port = port,
                secret = password,
                user = uuid,
                transport = "quic",
                security = "tls",
                sni = params["sni"] ?: "",
            )
        }

        /**
         * Profiles out of a `mieru://` link: the payload is the base64 of a serialized client
         * config, and that config may list several profiles.
         *
         * A payload that is not base64 or not a protobuf this app understands yields an empty list,
         * never an exception.
         */
        private fun parseMieru(link: String): List<Server> {
            val payload = link.removePrefix("mieru://")
            val bytes = runCatching { Base64.getMimeDecoder().decode(payload) }
                .getOrNull() ?: return emptyList()
            return runCatching { profilesOf(bytes) }.getOrDefault(emptyList())
        }

        /** Every profile in a serialized ClientConfig, decoded field by field. */
        private fun profilesOf(bytes: ByteArray): List<Server> {
            val profiles = mutableListOf<Server>()
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                if (field == 1 && wire == 2) {
                    profileOf(reader.bytes())?.let { profiles += it }
                } else {
                    reader.skip(wire)
                }
            }
            return profiles
        }

        /** One serialized ClientProfile as a [Server], or null when it lacks user or servers. */
        private fun profileOf(bytes: ByteArray): Server? {
            val profile = JSONObject()
            var user: JSONObject? = null
            val servers = JSONArray()
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                when {
                    field == 1 && wire == 2 ->
                        profile.put("profileName", reader.bytes().toString(Charsets.UTF_8))
                    field == 2 && wire == 2 -> user = userOf(reader.bytes())
                    field == 3 && wire == 2 -> endpointOf(reader.bytes())?.let { servers.put(it) }
                    field == 4 && wire == 0 -> {
                        val mtu = reader.varint().toInt()
                        if (mtu > 0) profile.put("mtu", mtu)
                    }
                    field == 5 && wire == 2 ->
                        profile.put("multiplexing", multiplexingOf(reader.bytes()))
                    field == 6 && wire == 0 -> {
                        val mode = reader.varint().toInt()
                        if (mode != 0) profile.put("handshakeMode", handshakeName(mode))
                    }
                    // field 7 (trafficPattern) is deliberately skipped: see the note on parseMierus
                    else -> reader.skip(wire)
                }
            }
            if (user == null || servers.length() == 0) return null
            profile.put("user", user)
            profile.put("servers", servers)
            return mieruOf(profile)
        }

        private fun userOf(bytes: ByteArray): JSONObject? {
            val user = JSONObject()
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                when {
                    field == 1 && wire == 2 ->
                        user.put("name", reader.bytes().toString(Charsets.UTF_8))
                    field == 2 && wire == 2 ->
                        user.put("password", reader.bytes().toString(Charsets.UTF_8))
                    // field 3 is the hashed password: it belongs to the server, not to a client
                    else -> reader.skip(wire)
                }
            }
            return user.optString("name").takeIf { it.isNotBlank() }?.let { user }
        }

        private fun endpointOf(bytes: ByteArray): JSONObject? {
            val endpoint = JSONObject()
            val bindings = JSONArray()
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                when {
                    field == 1 && wire == 2 ->
                        endpoint.put("ipAddress", reader.bytes().toString(Charsets.UTF_8))
                    field == 2 && wire == 2 ->
                        endpoint.put("domainName", reader.bytes().toString(Charsets.UTF_8))
                    field == 3 && wire == 2 -> bindingOf(reader.bytes())?.let { bindings.put(it) }
                    else -> reader.skip(wire)
                }
            }
            if (bindings.length() == 0) return null
            endpoint.put("portBindings", bindings)
            return endpoint
        }

        private fun bindingOf(bytes: ByteArray): JSONObject? {
            val binding = JSONObject()
            var protocol = 2 // TCP: the wire default when the field is absent
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                when {
                    field == 1 && wire == 0 -> binding.put("port", reader.varint().toInt())
                    field == 2 && wire == 0 -> protocol = reader.varint().toInt()
                    field == 3 && wire == 2 ->
                        binding.put("portRange", reader.bytes().toString(Charsets.UTF_8))
                    else -> reader.skip(wire)
                }
            }
            if (!binding.has("port") && !binding.has("portRange")) return null
            binding.put("protocol", protocolName(protocol))
            return binding
        }

        private fun multiplexingOf(bytes: ByteArray): JSONObject {
            val multiplexing = JSONObject()
            val reader = ProtoReader(bytes)
            while (!reader.done()) {
                val (field, wire) = reader.tag() ?: break
                when {
                    field == 1 && wire == 0 ->
                        multiplexing.put("level", multiplexingName(reader.varint().toInt()))
                    else -> reader.skip(wire)
                }
            }
            return multiplexing
        }

        private fun protocolName(value: Int): String = if (value == 1) "UDP" else "TCP"

        private fun multiplexingName(value: Int): String = when (value) {
            1 -> "MULTIPLEXING_OFF"
            2 -> "MULTIPLEXING_LOW"
            3 -> "MULTIPLEXING_MIDDLE"
            4 -> "MULTIPLEXING_HIGH"
            else -> "MULTIPLEXING_DEFAULT"
        }

        private fun handshakeName(value: Int): String = when (value) {
            1 -> "HANDSHAKE_STANDARD"
            2 -> "HANDSHAKE_NO_WAIT"
            else -> "HANDSHAKE_DEFAULT"
        }

        /**
         * A tiny protobuf wire-format reader, just enough for a mieru client config.
         *
         * mieru share links carry a serialized ClientConfig and there is no protobuf runtime on
         * the classpath (adding one is not an option), so the handful of fields this app reads is
         * decoded here. It never throws: truncated or nonsensical input yields defaults and empty
         * strings, and the caller turns that into "no servers" rather than a crash.
         */
        private class ProtoReader(private val data: ByteArray) {
            private var at = 0

            fun done(): Boolean = at >= data.size

            /** @returns (field number, wire type), or null at the end of the message. */
            fun tag(): Pair<Int, Int>? {
                if (done()) return null
                val key = varint()
                return (key ushr 3).toInt() to (key and 0x7).toInt()
            }

            fun varint(): Long {
                var value = 0L
                var shift = 0
                while (at < data.size && shift <= 63) {
                    val byte = data[at++].toInt() and 0xFF
                    value = value or ((byte and 0x7F).toLong() shl shift)
                    if (byte and 0x80 == 0) return value
                    shift += 7
                }
                return value
            }

            /** The payload of a length-delimited field, clamped to what is actually there. */
            fun bytes(): ByteArray {
                val length = varint().toInt()
                if (length <= 0) return ByteArray(0)
                val end = minOf(at + length, data.size)
                val out = data.copyOfRange(at, end)
                at = end
                return out
            }

            fun skip(wire: Int) {
                when (wire) {
                    0 -> varint()
                    1 -> drop(8)
                    2 -> {
                        val length = varint().toInt()
                        if (length > 0) drop(length)
                    }
                    5 -> drop(4)
                    // groups (3 and 4) are not used by this schema
                    else -> return
                }
            }

            private fun drop(n: Int) {
                at = minOf(at + n, data.size)
            }
        }

        private fun splitOnce(value: String, marker: Char): Pair<String, String>? {
            val at = value.indexOf(marker)
            if (at < 0) return null
            return value.substring(0, at) to value.substring(at + 1)
        }

        private fun hostPortOf(value: String): Pair<String, Int>? {
            val hostPart = value.substringBefore('/').substringBefore('#')
            val colon = hostPart.lastIndexOf(':')
            if (colon < 0) return null
            val host = hostPart.substring(0, colon).removeSurrounding("[", "]")
            val port = hostPart.substring(colon + 1).toIntOrNull() ?: return null
            if (host.isBlank() || port <= 0 || port > 65535) return null
            return host to port
        }

        private fun queryOf(query: String): Map<String, String> = queryPairs(query).toMap()

        private fun queryPairs(query: String): List<Pair<String, String>> =
            // the fragment is the remark, not a parameter: `…#Немецкий узел` must not end up
            // glued to the last value
            query.substringBefore('#').split('&').mapNotNull { pair ->
                val at = pair.indexOf('=')
                if (at <= 0) null else pair.substring(0, at) to
                    URLDecoder.decode(pair.substring(at + 1), "UTF-8")
            }

        private fun fragmentOf(value: String): String {
            val at = value.indexOf('#')
            if (at < 0) return ""
            return URLDecoder.decode(value.substring(at + 1), "UTF-8")
        }
    }
}
