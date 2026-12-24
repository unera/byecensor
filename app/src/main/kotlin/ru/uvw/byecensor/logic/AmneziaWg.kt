package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.util.Base64
import java.util.zip.Inflater

/**
 * AmneziaWG profiles.
 *
 * The profile is the usual WireGuard `.conf` text plus the obfuscation keys (Jc/Jmin/Jmax, S1/S2,
 * H1-H4, I1-I5). Since the app has no fields for all of them, the text is kept whole in
 * [Server.raw] and the client config is built from it — the same reason mieru keeps its JSON.
 *
 * Links: the native AmneziaVPN share link `vpn://` is Base64URL of a Qt qCompress'ed JSON
 * container (uint32 big-endian uncompressed size + zlib). Inside, `containers[].awg.last_config`
 * is a JSON string whose `config` field is the `.conf` text. `amneziawg://`, `awg://`,
 * `wireguard://`, `wg://` and gvpn's `amnezia+data://` carry either Base64 (URL-safe, padding
 * optional) of the same text or a URI-shaped form
 * (`amneziawg://PRIVATE_KEY@host:port?publickey=…&address=…`).
 */
object AmneziaWg {
    /** A parsed `.conf`: keys are lower-cased, values trimmed. */
    class Profile(
        private val iface: Map<String, String>,
        private val peer: Map<String, String>,
    ) {
        fun i(key: String): String = iface[key.lowercase()].orEmpty()
        fun p(key: String): String = peer[key.lowercase()].orEmpty()
    }

    fun looksLikeConfig(text: String): Boolean =
        text.contains("[Interface]", ignoreCase = true) && text.contains("[Peer]", ignoreCase = true)

    fun parseProfile(text: String): Profile? {
        val iface = LinkedHashMap<String, String>()
        val peer = LinkedHashMap<String, String>()
        var current: MutableMap<String, String>? = null
        var sawInterface = false
        var sawPeer = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                when (line.substring(1, line.length - 1).trim().lowercase()) {
                    "interface" -> {
                        current = iface
                        sawInterface = true
                    }
                    "peer" -> {
                        current = peer
                        sawPeer = true
                    }
                    else -> current = null
                }
                continue
            }
            val at = line.indexOf('=')
            if (at <= 0 || current == null) continue
            current[line.substring(0, at).trim().lowercase()] = line.substring(at + 1).trim()
        }
        if (!sawInterface || !sawPeer) return null
        return Profile(iface, peer)
    }

    /** host:port from an endpoint value; brackets survive both IPv4 and IPv6 literals. */
    fun endpointOf(value: String): Pair<String, Int>? {
        val v = value.trim()
        if (v.isEmpty()) return null
        val host: String
        val portText: String
        if (v.startsWith("[")) {
            val end = v.indexOf(']')
            if (end < 0 || end + 1 >= v.length || v[end + 1] != ':') return null
            host = v.substring(1, end)
            portText = v.substring(end + 2)
        } else {
            val colon = v.lastIndexOf(':')
            if (colon <= 0) return null
            host = v.substring(0, colon)
            portText = v.substring(colon + 1)
        }
        val port = portText.toIntOrNull() ?: return null
        if (host.isBlank() || port <= 0 || port > 65535) return null
        return host to port
    }

    /** Decode Base64 the way links use it: standard or URL-safe, padding optional. */
    fun decodeBase64(text: String): ByteArray? {
        var s = text.trim().replace("\n", "").replace("\r", "")
        if (s.isEmpty()) return null
        val pad = (4 - s.length % 4) % 4
        s += "=".repeat(pad)
        return runCatching { Base64.getUrlDecoder().decode(s) }
            .recoverCatching { Base64.getDecoder().decode(s) }
            .getOrNull()
    }

    /** Qt's qCompress output: 4-byte big-endian length of the plain text, then a zlib stream. */
    private fun inflate(bytes: ByteArray): ByteArray? {
        fun attempt(data: ByteArray): ByteArray? = runCatching {
            val inf = Inflater()
            inf.setInput(data)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && inf.needsInput()) break
                out.write(buf, 0, n)
            }
            inf.end()
            out.toByteArray()
        }.getOrNull()
        if (bytes.size > 4) attempt(bytes.copyOfRange(4, bytes.size))?.let { return it }
        return attempt(bytes)
    }

    /** What a `vpn://` link carries: the `.conf` text and, when present, the server description. */
    class Imported(val conf: String, val name: String)

    fun decodeVpnLink(link: String): Imported? {
        val payload = link.substringAfter("://", "")
        val bytes = decodeBase64(payload) ?: return null
        val text = (inflate(bytes) ?: bytes).toString(Charsets.UTF_8).trim()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val description = json.optString("description")
        val containers = json.optJSONArray("containers")
        val candidates = ArrayList<JSONObject>()
        if (containers != null) {
            for (i in 0 until containers.length()) {
                containers.optJSONObject(i)?.let { candidates += it }
            }
        } else {
            json.optJSONObject("containers")?.let { obj ->
                for (key in obj.keys()) obj.optJSONObject(key)?.let { candidates += it }
            }
        }
        for (c in candidates) {
            val awg = c.optJSONObject("awg")
                ?: c.optJSONObject("wireguard")
                ?: c.optJSONObject("amnezia-awg")
                ?: c
            val conf = confFromAwg(awg) ?: continue
            return Imported(conf, description)
        }
        return null
    }

    private fun confFromAwg(awg: JSONObject): String? {
        val last = awg.opt("last_config")
        val configs = ArrayList<String>()
        when (last) {
            is String -> {
                if (last.isNotBlank()) {
                    runCatching { JSONObject(last) }.getOrNull()
                        ?.optString("config")?.takeIf { it.isNotBlank() }?.let { configs += it }
                    if (configs.isEmpty() && last.contains("[Interface]")) configs += last
                }
            }
            is JSONObject -> last.optString("config").takeIf { it.isNotBlank() }?.let { configs += it }
        }
        awg.optString("config").takeIf { it.isNotBlank() }?.let { configs += it }
        return configs.firstOrNull { looksLikeConfig(it) }
    }

    /**
     * The `.conf` out of a scheme link: `amneziawg://…`, `awg://…`, `wireguard://…`, `wg://…`.
     *
     * The body is either Base64 of a `.conf`/Amnezia container, or the URI-shaped form
     * `scheme://privatekey@host:port?publickey=…&address=…` with the same keys as the `.conf`.
     */
    fun decodeSchemeLink(link: String): Imported? {
        val body = link.substringAfter("://")
        val fragment = body.substringAfter('#', "")
        val name = pct(fragment)
        val rest = body.substringBefore('#')
        if (rest.contains('@')) {
            val uri = runCatching { java.net.URI("http://$rest") }.getOrNull() ?: return null
            val userInfo = uri.userInfo ?: return null
            val priv = pct(userInfo)
            val host = uri.host?.removeSurrounding("[", "]") ?: return null
            val port = if (uri.port > 0) uri.port else 51820
            val conf = StringBuilder()
            conf.appendLine("[Interface]")
            conf.appendLine("PrivateKey = $priv")
            val params = parseQuery(uri.rawQuery)
            fun q(vararg keys: String): String? =
                keys.firstNotNullOfOrNull { params[it]?.takeIf { v -> v.isNotBlank() } }
            q("address", "ip")?.let { conf.appendLine("Address = $it") }
            q("dns")?.let { conf.appendLine("DNS = $it") }
            q("mtu")?.let { conf.appendLine("MTU = $it") }
            for (key in listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")) {
                params[key]?.let { conf.appendLine("${key.uppercase().replace("JC", "Jc").replace("JMIN", "Jmin").replace("JMAX", "Jmax")} = $it") }
            }
            conf.appendLine("[Peer]")
            q("publickey", "public_key", "pubkey")?.let { conf.appendLine("PublicKey = $it") }
            conf.appendLine("Endpoint = ${if (host.contains(':')) "[$host]:$port" else "$host:$port"}")
            q("allowedips", "allowed_ips", "allowed-ips")?.let { conf.appendLine("AllowedIPs = $it") }
            q("keepalive", "persistentkeepalive", "persistent_keepalive", "persistentkeepaliveinterval")?.let {
                conf.appendLine("PersistentKeepalive = $it")
            }
            return Imported(conf.toString(), name)
        }
        val bytes = decodeBase64(rest) ?: return null
        val text = (inflate(bytes) ?: bytes).toString(Charsets.UTF_8).trim()
        if (looksLikeConfig(text)) return Imported(text, name)
        // maybe a native Amnezia JSON container packed as base64 too
        runCatching { JSONObject(text) }.getOrNull()?.let { json ->
            val description = json.optString("description").ifBlank { name }
            val containers = json.optJSONArray("containers") ?: return@let
            for (i in 0 until containers.length()) {
                val c = containers.optJSONObject(i) ?: continue
                val awg = c.optJSONObject("awg") ?: c.optJSONObject("wireguard") ?: continue
                val confText = confFromAwg(awg)
                if (confText != null) return Imported(confText, description)
            }
        }
        return null
    }

    /** Percent-decoding as RFC 3986 says: a plus sign is a plus sign, not a space. */
    private fun pct(value: String): String =
        runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(value)

    private fun parseQuery(query: String?): Map<String, String> {
        if (query.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val at = pair.indexOf('=')
            if (at <= 0) continue
            val k = pair.substring(0, at).lowercase().replace("_", "").replace("-", "")
            val v = pct(pair.substring(at + 1))
            out[k] = v
        }
        // alias back to canonical lowercase without separators
        return out
    }

    /** One `.conf` text into a [Server] (host/port come from the Endpoint). */
    fun server(text: String, name: String = ""): Server? {
        val profile = parseProfile(text) ?: return null
        val priv = profile.i("privatekey")
        val pub = profile.p("publickey")
        val endpoint = profile.p("endpoint")
        if (priv.isBlank() || pub.isBlank() || endpoint.isBlank()) return null
        if (splitList(profile.i("address")).isEmpty()) return null
        val (host, port) = endpointOf(endpoint) ?: return null
        return Server(
            id = "${Server.AMNEZIAWG}:$host:$port:${priv.hashCode()}",
            name = name.trim(),
            protocol = Server.AMNEZIAWG,
            host = host,
            port = port,
            secret = priv,
            transport = "udp",
            raw = text.trim() + "\n",
        )
    }

    /** Base64 (WireGuard key) to the hex the UAPI wants; exactly 32 bytes or a clear error. */
    private fun hexKey(base64: String): String {
        val text = base64.trim()
        val raw = runCatching { Base64.getDecoder().decode(text) }.getOrNull()
            ?: runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()
            ?: throw IllegalArgumentException(tr("ключ amneziawg не разобран: {}", text.take(12)))
        require(raw.size == 32) { tr("ключ amneziawg не той длины: {} байт", raw.size) }
        return raw.joinToString("") { "%02x".format(it) }
    }

    private fun splitList(value: String): List<String> =
        value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** Normalise an address without a prefix to /32 or /128 for the netstack. */
    private fun prefix(value: String): String =
        if (value.contains('/')) value else if (value.contains(':')) "$value/128" else "$value/32"

    /**
     * The JSON config for the awgsocks client: the interface, the peer, the obfuscation keys and
     * the loopback SOCKS door (with the per-start credentials xray dials).
     */
    fun clientConfig(server: Server, socksPort: Int, user: String, password: String): JSONObject {
        val conf = parseProfile(server.raw) ?: throw IllegalArgumentException(tr("нет профиля amneziawg"))
        val endpoints = splitList(conf.p("endpoint"))
        val endpoint = endpoints.firstOrNull() ?: throw IllegalArgumentException(tr("у amneziawg нет Endpoint"))
        val addresses = splitList(conf.i("address")).map { prefix(it) }
        if (addresses.isEmpty()) throw IllegalArgumentException(tr("у amneziawg нет Address"))
        // no resolver in the profile: the netstack must still be able to resolve names, or every
        // hostname fails with a bare SOCKS error
        val dns = splitList(conf.i("dns")).ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
        val allowed = splitList(conf.p("allowedips")).ifEmpty {
            if (addresses.any { it.contains(':') }) listOf("0.0.0.0/0", "::/0") else listOf("0.0.0.0/0")
        }
        val json = JSONObject()
            .put("listen", "${Config.LISTEN}:$socksPort")
            .put("user", user)
            .put("password", password)
            .put("addresses", JSONArray(addresses))
            .put("dns", JSONArray(dns))
            .put("mtu", conf.i("mtu").toIntOrNull() ?: 1420)
            .put("private_key", hexKey(conf.i("privatekey")))
            .put("peer_public_key", hexKey(conf.p("publickey")))
            .put("endpoint", endpoint)
            .put("allowed_ips", JSONArray(allowed))
        conf.p("persistentkeepalive").toIntOrNull()?.let { if (it > 0) json.put("keepalive", it) }
        for (key in listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")) {
            conf.i(key).toIntOrNull()?.let { if (it > 0) json.put(key, it) }
        }
        for (key in listOf("h1", "h2", "h3", "h4")) {
            conf.i(key).toLongOrNull()?.let { if (it != 0L) json.put(key, it) }
        }
        for (key in listOf("i1", "i2", "i3", "i4", "i5")) {
            val v = conf.i(key)
            if (v.isNotBlank()) json.put(key, v)
        }
        return json
    }
}
