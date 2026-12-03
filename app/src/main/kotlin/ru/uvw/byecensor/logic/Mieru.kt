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
    fun clientConfig(profile: JSONObject, socksPort: Int, rpcPort: Int): JSONObject {
        val normalized = normalize(profile)
        if (normalized.optString("profileName").isBlank()) {
            normalized.put("profileName", "default")
        }
        return JSONObject()
            .put("profiles", JSONArray().put(normalized))
            .put("activeProfile", normalized.optString("profileName"))
            .put("rpcPort", rpcPort)
            .put("socks5Port", socksPort)
            .put("loggingLevel", "INFO")
    }

    /** An IPv4 dotted quad or something with colons that looks like IPv6 — no name resolution here. */
    private fun isIpLiteral(value: String): Boolean =
        value.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) ||
            (value.contains(':') && value.matches(Regex("^[0-9a-fA-F:.]+$")))
}
