package ru.uvw.byecensor.logic

/**
 * ByeDPI as an uplink: a local SOCKS proxy that desyncs the first packets of a connection so the
 * provider's DPI cannot match the domain. No server, no tunnel — the exit is this phone's own
 * address. xray keeps the ingress and the routing; its "proxy" outbound just points at the
 * loopback door this client opens.
 *
 * The defaults are split at byte 1 (`-s 1`) plus the UDP group. ByeByeDPI's own default uses OOB
 * (`-o 1 -e 97`) instead, and that one turned out to be broken on a real Russian network: the
 * urgent byte arrives in-band, the server sees a malformed request (HTTP 400) and TLS dies.
 * Every provider needs its own combination, so the string is editable.
 */
object Byedpi {
    /** The ByeDPI pseudo-profile shown in the connection list. */
    fun profile(): Server = Server(
        id = "byedpi",
        name = "ByeDPI",
        protocol = Server.BYEDPI,
        host = "",
        port = 0,
        secret = "",
        transport = "local",
    )

    /**
     * The default desync parameters, without `-i`/`-p`: the listening address is always loopback
     * and the port is this app's own (see [arguments]).
     */
    const val DEFAULT_ARGS = "-c 512 -b 16384 -K t,h -s 1 -A n -K u -a 1 -A n"

    /** Sites the strategy test asks by default: the ones providers most often break by DPI. */
    const val DEFAULT_TEST_SITES = "rutracker.org youtube.com"

    /**
     * What the "подобрать" screen tries by default. Deliberately short and our own: the methods
     * byedpi documents (split, disorder, oob, fake, tlsrec) in the combinations that cover most
     * providers' DPI. The person edits the list freely; no verbatim list is borrowed from another
     * app, so the licence stays ours.
     */
    fun defaultStrategies(): List<String> {
        val base = "-c 512 -b 16384 -K t,h"
        val tail = "-A n -K u -a 1 -A n"
        return listOf(
            "$base -s 1 $tail",
            "$base -d 1 $tail",
            "$base -s 1 -d 1 $tail",
            "$base -o 1 -e 97 $tail",
            "$base -f -1 -t 8 $tail",
            "$base -d 1 --auto=torst --tlsrec 1+s $tail",
            "$base -s 1 --auto=torst --tlsrec 1+s $tail",
            "$base -d 1 -s 1 -t 8 $tail",
            "$base -o 1 -d 1 -e 97 $tail",
            "$base -r 1+s $tail",
        )
    }

    /** Split a typed command line into arguments: whitespace, with simple quotes honoured. */
    fun split(raw: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var has = false
        for (ch in raw) {
            when {
                quote != null -> if (ch == quote) quote = null else { current.append(ch); has = true }
                ch == '"' || ch == '\'' -> { quote = ch; has = true }
                ch.isWhitespace() -> if (has) { out += current.toString(); current.clear(); has = false }
                else -> { current.append(ch); has = true }
            }
        }
        if (has) out += current.toString()
        return out
    }

    /** The full command line: the person's parameters plus our listening address and port last. */
    fun arguments(port: Int, raw: String): List<String> {
        val args = split(raw).toMutableList()
        // last wins in byedpi's parser, so whatever the person typed cannot move the door
        args += listOf("-i", Config.LISTEN, "-p", port.toString())
        return args
    }
}
