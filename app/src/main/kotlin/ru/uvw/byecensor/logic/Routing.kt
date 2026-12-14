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

    private val IPV4_LIKE = Regex("""^\d{1,3}(\.\d{1,3}){3}(/\d{1,3})?$""")

    /** Prefixes xray's domain matcher understands; such an entry is a name, never an address. */
    private val DOMAIN_PREFIXES = listOf("domain:", "full:", "keyword:", "regexp:", "dotless:", "geosite:")

    fun isDomainRule(value: String): Boolean =
        DOMAIN_PREFIXES.any { value.trim().lowercase().startsWith(it) }

    /**
     * True when the entry is a valid address or subnet.
     *
     * Shape is not enough: `999.1.1.1` and `1.2.3.4/33` look like addresses, but the kernel refuses
     * a rule with an invalid CIDR outright — the whole config fails and the proxy is dead. One bad
     * line in an imported file would cost a person their internet, so validity is checked here and
     * invalid entries are dropped with a warning rather than passed on.
     */
    fun isAddress(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        val slash = trimmed.indexOf('/')
        val address = if (slash >= 0) trimmed.substring(0, slash) else trimmed
        val prefix = if (slash >= 0) trimmed.substring(slash + 1).toIntOrNull() else null
        if (slash >= 0 && (prefix == null || prefix < 0)) return false
        return if (address.contains(':')) isValidIpv6(address) && (prefix == null || prefix <= 128)
        else isValidIpv4(address) && (prefix == null || prefix <= 32)
    }

    /**
     * Entries that look like an address but are not one.
     *
     * The import screen shows these to the person: silently dropping a line somebody typed is how
     * "the routing ignores my entry" starts.
     */
    fun rejected(values: List<String>): List<String> = values.map { it.trim() }
        .filter { it.isNotBlank() }
        .filter { !Geo.isEntry(it) }
        .filter { !isDomainRule(it) }
        .filter { it.contains(':') || IPV4_LIKE.matches(it) }
        .filter { !isAddress(it) }
        .distinct()

    private fun isValidIpv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                part.toInt() in 0..255
        }
    }

    /**
     * IPv6 without a resolver: an address literal never needs DNS, and asking the system to parse
     * it would block the thread that rebuilds the kernel.
     */
    private fun isValidIpv6(value: String): Boolean {
        if (!value.contains(':')) return false
        if (!value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return false
        }
        val halves = value.split("::")
        if (halves.size > 2) return false
        val groups = halves.flatMap { it.split(':').filter { group -> group.isNotEmpty() } }
        if (groups.isEmpty()) return value == "::"
        if (halves.size == 2) {
            // "::" stands for at least one group of zeroes
            if (groups.size > 7) return false
        } else if (groups.size != 8) {
            return false
        }
        return groups.all { group ->
            group.length <= 4 && group.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' } ||
                // a trailing dotted quad is allowed in the last group
                group.contains('.') && isValidIpv4(group)
        }
    }

    /**
     * Entries that will not work: an address that looks like one but is not valid, and a geo
     * category the chosen geo files do not carry (or the files are off altogether).
     *
     * The same rule the kernel start applies — shown in the routing screen in red, so a typo is
     * seen while it is typed instead of found in the journal after a restart.
     */
    fun invalid(values: List<String>, geoip: Set<String>, geosite: Set<String>): Set<String> {
        val broken = rejected(values).toSet()
        val missing = Geo.missing(values, geoip, geosite).map { it.entry }.toSet()
        // No leading-dot rule here: the router parses a plain domain entry as Domain_Substr
        // (substring), so ".ru" is a valid and useful pattern — it matches "…ru" and nothing else,
        // while a bare "ru" also matches "rutracker.org".
        return values.map { it.trim() }.filter { it in broken || it in missing }.toSet()
    }

    /**
     * The entry the kernel is told.
     *
     * A leading dot is what people write for "the whole zone" — ".ru" — and the bare form is a
     * substring in the router, which also catches "www.rutracker.org". So ".ru" becomes
     * "domain:ru": same intent, but matched on a label boundary. Anything else goes as written.
     */
    fun normalized(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length > 1 && trimmed.startsWith(".")) return "domain:" + trimmed.substring(1)
        Geo.canonicalEntry(trimmed)?.let { return it }
        val lower = trimmed.lowercase()
        for (prefix in DOMAIN_PREFIXES) {
            if (lower.startsWith(prefix)) return prefix + trimmed.substring(prefix.length)
        }
        return trimmed
    }

    /** Split one list into what the kernel wants: names and addresses are different fields. */
    fun split(values: List<String>): Pair<List<String>, List<String>> {
        val names = mutableListOf<String>()
        val addresses = mutableListOf<String>()
        val broken = rejected(values).toSet()
        for (raw in values.map { it.trim() }.filter { it.isNotBlank() }.distinct()) {
            if (raw in broken) continue
            val value = normalized(raw)
            val geo = Geo.entry(value)
            if (geo != null) {
                // the kernel reads geoip: from the ip field and geosite: from the domain field
                if (geo.first == "geoip") addresses.add(value) else names.add(value)
                continue
            }
            if (isDomainRule(value)) {
                names.add(value)
                continue
            }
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
        // A file written by Notepad or saved from a chat often starts with a byte order mark, and
        // `trim()` does not remove it: the first header would be unrecognised and its whole section
        // silently lost.
        for (raw in text.removePrefix("\uFEFF").lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val header = line.removeSuffix(":").trim().removeSurrounding("[", "]").lowercase()
            // only known names start a section: `example.com:` or `2001:db8::` are entries that
            // happen to end with a colon, and treating them as headers swallowed them and
            // everything after them
            if (line.endsWith(":") || (line.startsWith("[") && line.endsWith("]"))) {
                when (header) {
                    "direct", tr("напрямую"), "directly" -> current = direct
                    "vpn", "proxy", tr("через прокси"), "through" -> current = vpn
                    else -> current?.add(line.removeSuffix(":"))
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
        builder.appendLine(tr("# Маршруты Bye, Censor!"))
        builder.appendLine(tr("# Домены и IP-адреса можно писать вперемешку, подсети тоже: 10.0.0.0/8"))
        builder.appendLine(tr("# geoip:ru и geosite:ru — категории из файла геоданных (включается в настройках)"))
        builder.appendLine(tr("# «vpn» важнее «direct»: что попало в оба списка, пойдёт через сервер"))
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
