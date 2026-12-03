package ru.uvw.byecensor.logic

/**
 * The rules of the server list: what makes two entries the same server, and how a list changes.
 *
 * Pure on purpose. The list is the only place in this app where a mistake costs somebody a
 * configuration they typed by hand, so the rules are testable without a phone: two servers stay
 * apart when anything that reaches the kernel differs, and a rename never eats a neighbour.
 */
object ServerList {
    /**
     * What makes two entries the same server.
     *
     * Everything the kernel is actually told about the connection — not just the address and the
     * credentials. A first version compared protocol/host/port/user/secret/transport only, and two
     * real servers (the same host with TLS and with REALITY, or a websocket path /a against /b)
     * looked identical: adding the second one silently did nothing, and reading the list silently
     * dropped it. The name is left out on purpose — a rename is not a new server.
     */
    fun signature(server: Server): String = listOf(
        server.protocol,
        server.host,
        server.port.toString(),
        server.user,
        server.secret,
        server.transport,
        server.security,
        server.path,
        server.sni,
        server.hostHeader,
        server.flow,
        server.method,
        server.fingerprint,
    ).joinToString("|")

    /**
     * One entry per server, and the later entry wins.
     *
     * The later one is the one a person just edited: when both an old and a renamed copy exist, the
     * older copy must not be the one that survives. The position of the first occurrence is kept, so
     * healing a list does not reorder it under somebody's finger.
     */
    fun unique(servers: List<Server>): List<Server> {
        val bySignature = LinkedHashMap<String, Server>()
        for (server in servers) bySignature[signature(server)] = server
        return bySignature.values.toList()
    }

    /** Add what is not there yet. @returns the new list and how many were added. */
    fun add(current: List<Server>, incoming: List<Server>): Pair<List<Server>, Int> {
        val known = LinkedHashMap<String, Server>()
        for (server in unique(current)) known[signature(server)] = server
        var added = 0
        for (server in incoming) {
            val key = signature(server)
            if (key !in known) {
                known[key] = server
                added++
            }
        }
        return known.values.toList() to added
    }

    /**
     * Put [edited] in place of [old], keeping its position, and drop exact duplicates around it.
     *
     * The lookup is by id first and by signature second: an edit can change the id (the id carries
     * the name) while the server stays the same.
     */
    fun replace(current: List<Server>, old: Server, edited: Server): List<Server> {
        val list = current.toMutableList()
        val index = list.indexOfFirst { it.id == old.id }
            .takeIf { it >= 0 }
            ?: list.indexOfFirst { signature(it) == signature(old) }
        if (index >= 0) list[index] = edited else list.add(edited)
        return unique(list)
    }
}
