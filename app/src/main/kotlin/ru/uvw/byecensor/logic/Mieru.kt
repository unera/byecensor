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
     * The profile with a hostname resolved by the caller, for the client that cannot resolve it.
     *
     * The mieru client is a Go program started as a child of this app. On Android a Go binary
     * without cgo looks for DNS in /etc/resolv.conf, which is not how Android resolves names — the
     * names live in netd, per network. Result: a profile with `domainName` starts, then cannot
     * reach its server, while the same profile with an `ipAddress` works. Xray gets away with
     * names because it resolves them through its own machinery; mieru has no such luxury.
     *
     * So the name is resolved here, by the app, with Android's own resolver — and the profile that
     * goes to the client carries the address. The stored profile keeps the name: it is what the
     * person wrote, and it is what will be resolved again at the next start, so a server that moves
     * to another address is followed without editing anything.
     *
     * @param resolve a resolver: name in, one address out (null when it did not resolve). Passed in
     *   so the rule is testable without a network.
     */
    fun withResolvedAddress(profile: JSONObject, resolve: (String) -> String?): JSONObject {
        val copy = runCatching { JSONObject(profile.toString()) }.getOrDefault(profile)
        val servers = copy.optJSONArray("servers") ?: return copy
        for (index in 0 until servers.length()) {
            val server = servers.optJSONObject(index) ?: continue
            val address = server.optString("ipAddress")
            val domain = server.optString("domainName")
            if (address.isNotBlank() || domain.isBlank()) continue
            val resolved = resolve(domain) ?: continue
            server.put("ipAddress", resolved)
            server.remove("domainName")
        }
        return copy
    }

    /**
     * The whole preparation: fix the fields, then resolve what is a name.
     *
     * The order matters and was wrong: a profile that puts a hostname in `ipAddress` (which is what
     * `mierus://` links do — see Server.parseMierus) was skipped by the resolver, because its
     * `ipAddress` was not blank, and only afterwards did [normalize] move the name to `domainName`.
     * The client then had a name it cannot resolve and no address — the exact failure this whole
     * code exists to prevent.
     */
    fun prepare(profile: JSONObject, resolve: (String) -> String?): JSONObject =
        withResolvedAddress(normalize(profile), resolve)

    /**
     * Resolve a name, but never block longer than [timeoutMs].
     *
     * The resolver runs inside the single thread that rebuilds the kernel, and a stuck DNS lookup
     * there would stop every other rebuild — including the stop somebody asks for. The lookup runs
     * on its own thread and is simply abandoned when it takes too long.
     */
    fun resolve(name: String, timeoutMs: Long = 1_500): String? {
        val task = java.util.concurrent.FutureTask<String?> {
            runCatching {
                java.net.InetAddress.getAllByName(name)
                    .sortedBy { it is java.net.Inet6Address }
                    .firstOrNull()
                    ?.hostAddress
            }.getOrNull()
        }
        Thread(task, "mieru-resolve").apply { isDaemon = true }.start()
        return runCatching {
            task.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    /**
     * Names and literal addresses a profile may dial, after preparation.
     *
     * Both are needed for the routing rules that keep the cascade from looping: the name for the
     * domain rule, the address for the ip rule — the client dials the address.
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
