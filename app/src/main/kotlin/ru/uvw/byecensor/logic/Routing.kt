package ru.uvw.byecensor.logic

/**
 * The two routing lists as a file a person can edit, and back.
 *
 * The format is YAML — the same file opens in any YAML tool — but only the part that makes sense
 * for these lists is understood: a section name, a list under it, comments and blank lines. That is
 * a deliberate limit: a full YAML parser in the APK would be a dependency the size of the feature,
 * and nobody writes anchors or multi-line scalars into a list of domains.
 *
 * ```
 * # Маршруты Bye, Censor!
 * direct:
 *   - www.ru
 *   - 1.2.3.4
 * vpn:
 *   - ya.ru
 *   - 3.4.5.5/24
 * ```
 *
 * Both kinds of entry live in one list, and the kind is decided by looking at the value: a literal
 * address or a subnet goes into xray's `ip` field, everything else into `domain`. Until this
 * existed, an address written into these lists was sent to the kernel as a domain and matched
 * nothing — which looked like "the routing ignores my IP".
 */
object Routing {
    /** Which list an entry belongs to, and what it is. */
    data class Entry(val value: String, val isAddress: Boolean)

    data class Lists(val direct: List<String>, val vpn: List<String>) {
        val isEmpty: Boolean get() = direct.isEmpty() && vpn.isEmpty()
    }

    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}(/\d{1,2})?$""")
    private val IPV6 = Regex("""^[0-9a-fA-F:]+(/\d{1,3})?$""")

    /** True when the entry is an address or a subnet rather than a name. */
    fun isAddress(value: String): Boolean {
        val trimmed = value.trim()
        return IPV4.matches(trimmed) || (trimmed.contains(':') && IPV6.matches(trimmed))
    }

    /** Split one list into what the kernel wants: names and addresses are different fields. */
    fun split(values: List<String>): Pair<List<String>, List<String>> {
        val names = mutableListOf<String>()
        val addresses = mutableListOf<String>()
        for (value in values.map { it.trim() }.filter { it.isNotBlank() }.distinct()) {
            if (isAddress(value)) addresses.add(value) else names.add(value)
        }
        return names to addresses
    }

    /**
     * Read the file.
     *
     * Tolerant on purpose: `direct:` and `[direct]` both start a section, an item may or may not
     * carry a leading dash, indentation is irrelevant, `#` starts a comment anywhere. A file edited
     * on a computer, in a chat client, or by hand on the phone all arrive here.
     */
    fun parse(text: String): Lists {
        val direct = LinkedHashSet<String>()
        val vpn = LinkedHashSet<String>()
        var current: MutableSet<String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val header = line.removeSuffix(":").trim().removeSurrounding("[", "]").lowercase()
            if (line.endsWith(":") || (line.startsWith("[") && line.endsWith("]"))) {
                current = when (header) {
                    "direct", "напрямую", "directly" -> direct
                    "vpn", "proxy", "через прокси", "through" -> vpn
                    else -> null
                }
                continue
            }
            val item = line.removePrefix("-").removePrefix("*").trim()
            if (item.isEmpty()) continue
            current?.add(item)
        }
        return Lists(direct.toList(), vpn.toList())
    }

    /** The file: a header that explains the format, then the two lists. */
    fun format(direct: List<String>, vpn: List<String>): String {
        val builder = StringBuilder()
        builder.appendLine("# Маршруты Bye, Censor!")
        builder.appendLine("# Домены и IP-адреса можно писать вперемешку, подсети тоже: 10.0.0.0/8")
        builder.appendLine("# «vpn» важнее «direct»: что попало в оба списка, пойдёт через сервер")
        builder.appendLine()
        builder.appendLine("direct:")
        for (value in direct.map { it.trim() }.filter { it.isNotBlank() }) {
            builder.appendLine("  - $value")
        }
        builder.appendLine("vpn:")
        for (value in vpn.map { it.trim() }.filter { it.isNotBlank() }) {
            builder.appendLine("  - $value")
        }
        return builder.toString()
    }
}
