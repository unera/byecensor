package ru.uvw.byecensor.logic

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turning a pasted mieru profile into the config the mieru client actually accepts.
 *
 * The profile is kept whole on purpose (see [Server.raw]), so the app does not model mieru's
 * settings — but it does have to fix the one mistake the format invites: `ipAddress` takes an IP
 * literal and nothing else, while a hostname belongs in `domainName`. A person editing a profile by
 * hand writes `"ipAddress": "x.uvw.ru"`, the client answers
 * `failed to parse IP address "x.uvw.ru"` and refuses to start, and what the user sees is "прокси
 * не работает" with no obvious cause. Moving the value is a two-line courtesy that removes the trap.
 */
object Mieru {
    /** The profile with a hostname moved from `ipAddress` to `domainName`, where it belongs. */
    fun normalize(profile: JSONObject): JSONObject {
        val copy = runCatching { JSONObject(profile.toString()) }.getOrDefault(profile)
        val servers = copy.optJSONArray("servers") ?: return copy
        for (index in 0 until servers.length()) {
            val server = servers.optJSONObject(index) ?: continue
            val address = server.optString("ipAddress")
            val domain = server.optString("domainName")
            if (address.isNotBlank() && domain.isBlank() && !isIpLiteral(address)) {
                server.put("domainName", address)
                server.put("ipAddress", "")
            }
        }
        return copy
    }

    /**
     * The full client config: one profile, plus the two loopback ports the app talks to.
     *
     * @param socksPort the door xray dials; @param rpcPort the one mieru insists on having.
     */
    fun clientConfig(
        profile: JSONObject,
        socksPort: Int,
        rpcPort: Int,
        user: String = "",
        password: String = "",
    ): JSONObject {
        val normalized = normalize(profile)
        if (normalized.optString("profileName").isBlank()) {
            normalized.put("profileName", "default")
        }
        val config = JSONObject()
            .put("profiles", JSONArray().put(normalized))
            .put("activeProfile", normalized.optString("profileName"))
            .put("rpcPort", rpcPort)
            .put("socks5Port", socksPort)
            .put("loggingLevel", "WARN")
        if (user.isNotBlank() && password.isNotBlank()) {
            config.put("socks5Authentication", JSONArray().put(
                JSONObject().put("user", user).put("password", password),
            ))
        }
        return config
    }

    /**
     * The profile ready for the client: the fields fixed, the name kept as the name.
     *
     * The resolution is the client's own business now: since 0.34.2 the mieru client is built with
     * cgo, so its resolver asks Android's netd for addresses instead of reading /etc/resolv.conf.
     * Handing it the name lets it pick IPv6 or IPv4 itself and fall back when one of them is not
     * reachable — resolving here used to pin it to an IPv4 address and break on IPv6-only networks.
     */
    fun prepare(profile: JSONObject): JSONObject = normalize(profile)

    /**
     * Names and literal addresses a profile may dial, after preparation.
     *
     * Both are needed for the routing rules that keep the cascade from looping: the name for the
     * domain rule, the literal for the ip rule.
     */
    fun addresses(profile: JSONObject): Pair<List<String>, List<String>> {
        val servers = profile.optJSONArray("servers") ?: return emptyList<String>() to emptyList()
        val domains = LinkedHashSet<String>()
        val literals = LinkedHashSet<String>()
        for (index in 0 until servers.length()) {
            val server = servers.optJSONObject(index) ?: continue
            val address = server.optString("ipAddress").trim()
            val domain = server.optString("domainName").trim()
            if (domain.isNotBlank()) domains.add(domain)
            if (address.isNotBlank()) {
                if (isIpLiteral(address)) literals.add(address) else domains.add(address)
            }
        }
        return domains.toList() to literals.toList()
    }

    /** An IPv4 dotted quad or something with colons that looks like IPv6 — no name resolution here. */
    fun isIpLiteral(value: String): Boolean =
        value.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) ||
            (value.contains(':') && value.matches(Regex("^[0-9a-fA-F:.]+$")))
}
