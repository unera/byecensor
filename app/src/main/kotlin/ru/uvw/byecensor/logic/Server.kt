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
 * `trojan://`, `ss://`. A mieru profile has no link in that family — its own form is the JSON the
 * mieru client reads — so the same parser takes that JSON too, and [MIERU] marks what came out of
 * it: the mieru kernel is a local process this app starts itself, not a server xray dials.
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
    /** mieru user name. The password of the same pair is [secret], as for every other protocol. */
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
            "у mieru нет аутбаунда xray: трафик в него несёт локальный клиент"
        }
        val outbound = JSONObject().put("tag", "proxy").put("protocol", protocol)
        // Mux keeps one connection for every stream instead of opening a new one per request:
        // less churn means less to notice for the middlebox that resets connections on volume.
        // It cannot be combined with xtls-rprx-vision — the server then speaks another framing and
        // the kernel reports "unexpected response version" — so mux is only for plain vless/vmess.
        if (mux && flow.isBlank() && (protocol == "vless" || protocol == "vmess")) {
            outbound.put("mux", JSONObject()
                .put("enabled", true)
                .put("concurrency", -1)
                .put("xudpConcurrency", -1))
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
            else -> throw IllegalArgumentException("протокол не поддержан: $protocol")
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
            // mieru has no share link of its own family here: its editable form is the profile
            // JSON the client reads, so the editor shows exactly what would be handed to it
            MIERU -> mieruProfile()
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

    companion object {
        /** The protocol name of a mieru profile: a local client process, not a wire protocol. */
        const val MIERU = "mieru"

        /** @returns the server, or null when the text is not a link we understand. */
        fun parse(text: String): Server? {
            val link = text.trim()
            return when {
                link.startsWith("vless://", true) -> parseVless(link)
                link.startsWith("vmess://", true) -> parseVmess(link)
                link.startsWith("trojan://", true) -> parseTrojan(link)
                link.startsWith("ss://", true) -> parseShadowsocks(link)
                link.startsWith("{") -> parseJson(link).firstOrNull()
                else -> null
            }
        }

        /** Every link found in a pasted text: subscription bodies are one link per line. */
        fun parseAll(text: String): List<Server> = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { parse(it) }
            .toList()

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

        private fun queryOf(query: String): Map<String, String> =
            // the fragment is the remark, not a parameter: `…#Немецкий узел` must not end up
            // glued to the last value
            query.substringBefore('#').split('&').mapNotNull { pair ->
                val at = pair.indexOf('=')
                if (at <= 0) null else pair.substring(0, at) to
                    URLDecoder.decode(pair.substring(at + 1), "UTF-8")
            }.toMap()

        private fun fragmentOf(value: String): String {
            val at = value.indexOf('#')
            if (at < 0) return ""
            return URLDecoder.decode(value.substring(at + 1), "UTF-8")
        }
    }
}
