package ru.uvw.byecensor.logic

/**
 * The apps started once the proxy is up, and the pauses between them.
 *
 * Pure arithmetic and list keeping: the service already owns threads and processes, and "wait two
 * seconds, then three between the rest" is the part worth writing down where a test can see it.
 */
object Autostart {
    /** Wait after the proxy answers: the tunnel has just come up, and an app started into a dead
     *  proxy stays dead — it resolved its hosts before there was anything to resolve them through. */
    const val DEFAULT_FIRST = 2

    /** Wait between two apps: a phone opens one launcher at a time, and the rest queue behind it. */
    const val DEFAULT_BETWEEN = 3

    /** No interval above two minutes makes sense here, and a stored 999999 would read as a hang. */
    const val MAX = 120

    /** The list as stored: no blanks, no duplicates, the order kept. */
    fun clean(apps: List<String>): List<String> =
        apps.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** The list with `added` appended, skipping the packages it already holds. */
    fun add(apps: List<String>, added: Collection<String>): List<String> {
        val known = clean(apps)
        return known + added.map { it.trim() }.filter { it.isNotEmpty() && it !in known }.distinct()
    }

    fun remove(apps: List<String>, pkg: String): List<String> =
        clean(apps).filterNot { it == pkg }

    /**
     * How long to wait before each app, in milliseconds, in the order they will be opened.
     *
     * The first wait is the one that lets the proxy settle; every next one is the gap between two
     * launches. Both are the person's numbers, clamped to something a phone can survive.
     */
    fun delays(count: Int, first: Int, between: Int): List<Long> {
        if (count <= 0) return emptyList()
        val head = seconds(first) * 1000L
        val tail = seconds(between) * 1000L
        return (0 until count).map { if (it == 0) head else tail }
    }

    fun seconds(value: Int): Int = value.coerceIn(0, MAX)

    /**
     * Read a typed interval: "2", "2 с", " 7 s ".
     *
     * @returns null when there is no number in front — a row that silently saves zero on a typo
     *   would start the apps instantly and look like the pauses do not work.
     */
    fun parse(raw: String): Int? {
        val digits = raw.trim().takeWhile { it.isDigit() }
        if (digits.isEmpty()) return null
        return seconds(digits.toIntOrNull() ?: return null)
    }

    /** "2 с" — the way a row shows it. */
    fun label(value: Int): String = tr("{} с", seconds(value))
}
