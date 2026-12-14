package ru.uvw.byecensor.logic

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Geo data files: where they come from, what is inside them, and how a route entry names a
 * category.
 *
 * Xray answers `geoip:ru` and `geosite:ru` in routing rules from two files — geoip.dat and
 * geosite.dat — that are not shipped with the app (10 MB in the APK, and only useful to people
 * who route by country). The files are downloaded from one of the sources the person picks, kept
 * in filesDir/geo, and refreshed once a day; a changed file is what restarts the kernel.
 */
object Geo {
    /** One source of the pair: a base URL that answers `geoip.dat` and `geosite.dat`. */
    data class Source(val key: String, val title: String, val base: String)

    /** The same three sources v2RayTun offers, in the same order. */
    val SOURCES: List<Source> = listOf(
        Source(
            "loyalsoldier",
            "Loyalsoldier",
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/",
        ),
        Source(
            "runetfreedom",
            tr("runetfreedom (Россия)"),
            "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/",
        ),
        Source(
            "iran",
            "Iran-v2ray-rules",
            "https://github.com/Chocolate4U/Iran-v2ray-rules/releases/latest/download/",
        ),
    )

    private const val GEOIP = "geoip:"
    private const val GEOSITE = "geosite:"
    /** Both real files are tens of megabytes; anything above this is a bad answer or a trap. */
    private const val MAX_FILE = 200L * 1024 * 1024

    fun source(key: String?): Source? = SOURCES.firstOrNull { it.key == key }

    /** Where the downloaded pair lives: filesDir/geo. */
    fun dir(filesDir: File): File = File(filesDir, "geo")

    /** True when both files are on disk. */
    fun present(dir: File): Boolean =
        File(dir, "geoip.dat").exists() && File(dir, "geosite.dat").exists()

    /**
     * One routing entry that names a geo category, parsed: "geoip:ru" → kind geoip, code RU.
     *
     * Xray accepts the prefixes in lower case only, so the parser takes any case and
     * [canonical] gives back what the kernel understands. `geoip:` may be negated with `!` —
     * `!geoip:ru` is an ip rule — while `geosite:` may not. `geosite:category-ru@ads` carries
     * attributes after `@`, and the category checked against the file is the part before it.
     */
    data class Entry(val kind: String, val code: String, val attrs: String, val negate: Boolean) {
        fun canonical(): String = (if (negate) "!" else "") + kind + ":" + code + attrs
    }

    fun parseEntry(value: String): Entry? {
        var text = value.trim()
        var negate = false
        if (text.startsWith("!")) {
            negate = true
            text = text.substring(1).trim()
        }
        val lower = text.lowercase()
        val kind = when {
            lower.startsWith(GEOIP) -> "geoip"
            lower.startsWith(GEOSITE) -> "geosite"
            else -> return null
        }
        if (kind == "geosite" && negate) return null
        var rest = text.substring(if (kind == "geoip") GEOIP.length else GEOSITE.length)
        var attrs = ""
        val at = rest.indexOf('@')
        if (at >= 0) {
            // attributes exist on geosite rules only
            if (kind == "geoip") return null
            attrs = rest.substring(at)
            rest = rest.substring(0, at)
        }
        val code = rest.trim().uppercase()
        if (code.isEmpty()) return null
        return Entry(kind, code, attrs, negate)
    }

    /** The canonical string xray will read, or null when it is not a geo entry at all. */
    fun canonicalEntry(value: String): String? = parseEntry(value)?.canonical()

    fun entry(value: String): Pair<String, String>? = parseEntry(value)?.let { it.kind to it.code }

    fun isEntry(value: String): Boolean = parseEntry(value) != null

    /**
     * The categories a geo file carries.
     *
     * Both files are protobuf lists of entries, and the only thing this app needs is the first
     * string of each entry — the category code: `entry = 1 { country_code = 1 "RU" ... }`. So the
     * reader is twenty lines of wire format and no protobuf runtime in the APK.
     */
    fun codes(bytes: ByteArray): Set<String> {
        val result = LinkedHashSet<String>()
        var at = 0
        while (at < bytes.size) {
            val tag = varint(bytes, at) ?: break
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            when (wire) {
                0 -> at = varint(bytes, tag.second)?.second ?: break
                1 -> at = tag.second + 8
                2 -> {
                    val length = varint(bytes, tag.second) ?: break
                    val start = length.second
                    val end = start + length.first.toInt()
                    if (length.first < 0 || end > bytes.size || end < start) break
                    if (field == 1) {
                        codeOf(bytes, start, end)?.takeIf { it.isNotBlank() }?.let { result.add(it.uppercase()) }
                    }
                    at = end
                }
                5 -> at = tag.second + 4
                else -> break
            }
            if (at < 0 || at > bytes.size) break
        }
        return result
    }

    fun codes(file: File): Set<String> {
        if (!file.exists()) return emptySet()
        return try {
            codes(file.readBytes())
        } catch (_: IOException) {
            emptySet()
        }
    }

    private val cacheLock = Any()
    private var cacheKey = ""
    private var cacheValue: Pair<Set<String>, Set<String>> = emptySet<String>() to emptySet()

    /**
     * Categories of the pair in [dir], cached by file stamps.
     *
     * Reading and parsing 30 MB on every kernel start (a network change alone restarts it) is a
     * cost with no reason: the files do not change between downloads.
     */
    fun categories(dir: File): Pair<Set<String>, Set<String>> {
        val ip = File(dir, "geoip.dat")
        val site = File(dir, "geosite.dat")
        val key = "${ip.absolutePath}:${ip.length()}:${ip.lastModified()}:${site.length()}:${site.lastModified()}"
        synchronized(cacheLock) {
            if (key == cacheKey) return cacheValue
        }
        val value = codes(ip) to codes(site)
        synchronized(cacheLock) {
            cacheKey = key
            cacheValue = value
        }
        return value
    }

    /** The category code of one entry message: its field 1 string. */
    private fun codeOf(bytes: ByteArray, from: Int, to: Int): String? {
        var at = from
        while (at < to) {
            val tag = varint(bytes, at) ?: return null
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            var next = tag.second
            when (wire) {
                0 -> next = varint(bytes, next)?.second ?: return null
                1 -> next += 8
                2 -> {
                    val length = varint(bytes, next) ?: return null
                    val end = length.second + length.first.toInt()
                    if (end > to || end < length.second) return null
                    if (field == 1) return String(bytes, length.second, length.first.toInt(), Charsets.UTF_8)
                    next = end
                }
                5 -> next += 4
                else -> return null
            }
            at = next
        }
        return null
    }

    private fun varint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var at = start
        while (at < bytes.size && shift <= 63) {
            val byte = bytes[at].toInt() and 0xff
            result = result or ((byte and 0x7f).toLong() shl shift)
            at += 1
            if (byte and 0x80 == 0) return result to at
            shift += 7
        }
        return null
    }

    /** A route entry that names a geo category. */
    data class Missing(val entry: String, val kind: String, val code: String)

    /**
     * Which of the `geoip:`/`geosite:` entries have no category in the files.
     *
     * The kernel refuses a whole config over one unknown category, so the caller drops what the
     * files do not have and says so in the journal — a typo costs a rule, not the internet.
     */
    fun missing(entries: List<String>, geoip: Set<String>, geosite: Set<String>): List<Missing> =
        entries.mapNotNull { value ->
            val entry = parseEntry(value) ?: return@mapNotNull null
            val known = if (entry.kind == "geoip") geoip else geosite
            if (entry.code in known) null else Missing(value.trim(), entry.kind, entry.code)
        }.distinctBy { it.entry }

    data class Files(val geoip: ByteArray, val geosite: ByteArray)

    /**
     * Download the pair from one source.
     *
     * The download is byte-for-byte what the URL answers; the only check here is that the file
     * parses as a geo list with at least one category — a captive portal page or an error page
     * saved as geoip.dat would otherwise replace a working file.
     */
    fun fetch(
        source: Source,
        timeoutMs: Int = 30_000,
        onProgress: (name: String, read: Long, total: Long) -> Unit = { _, _, _ -> },
    ): Files {
        val geoip = get(source.base + "geoip.dat", timeoutMs) { read, total ->
            onProgress("geoip.dat", read, total)
        }
        val geosite = get(source.base + "geosite.dat", timeoutMs) { read, total ->
            onProgress("geosite.dat", read, total)
        }
        require(codes(geoip).isNotEmpty()) { tr("geoip.dat с {} не похож на geoip.dat", source.title) }
        require(codes(geosite).isNotEmpty()) { tr("geosite.dat с {} не похож на geosite.dat", source.title) }
        return Files(geoip, geosite)
    }

    /**
     * Download the pair into [dir] and say whether the files changed.
     *
     * The checksum is of the downloaded file against what is already on disk: equal means the
     * source has nothing new and the kernel need not be touched; a different sum is a new file,
     * and the caller restarts the kernel on it. A failed download throws and leaves the old files
     * where they are. One download at a time, whoever asks — the UI and the daily check share it.
     */
    @Synchronized
    fun install(
        dir: File,
        source: Source,
        timeoutMs: Int = 30_000,
        onProgress: (name: String, read: Long, total: Long) -> Unit = { _, _, _ -> },
    ): Boolean {
        val files = fetch(source, timeoutMs, onProgress)
        return installFiles(dir, files.geoip, files.geosite)
    }

    /**
     * Put an already downloaded pair in place, atomically as a pair.
     *
     * Both files are written next to the old ones under unique names, and only when both are on
     * disk are they renamed over the old pair — a crash in the middle leaves the previous version
     * intact rather than half of one version and half of another.
     */
    fun installFiles(dir: File, geoip: ByteArray, geosite: ByteArray): Boolean {
        if (geoip.isEmpty() || geosite.isEmpty()) throw IOException(tr("пустой геофайл"))
        val changed = !same(dir, "geoip.dat", geoip) || !same(dir, "geosite.dat", geosite)
        if (!changed) return false
        dir.mkdirs()
        val suffix = ".tmp-" + java.lang.Long.toHexString(System.nanoTime())
        val tmpIp = File(dir, "geoip.dat$suffix")
        val tmpSite = File(dir, "geosite.dat$suffix")
        try {
            tmpIp.writeBytes(geoip)
            tmpSite.writeBytes(geosite)
            if (!tmpIp.renameTo(File(dir, "geoip.dat")) ||
                !tmpSite.renameTo(File(dir, "geosite.dat"))
            ) {
                throw IOException(tr("не удалось заменить геофайлы"))
            }
            return true
        } finally {
            tmpIp.delete()
            tmpSite.delete()
        }
    }

    private fun same(dir: File, name: String, data: ByteArray): Boolean {
        val file = File(dir, name)
        if (!file.exists()) return false
        return try {
            sha256(file) == sha256(data)
        } catch (_: IOException) {
            false
        }
    }

    fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun get(
        url: String,
        timeoutMs: Int,
        onProgress: (read: Long, total: Long) -> Unit,
    ): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "byecensor")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code: $url")
            val total = connection.contentLengthLong
            // a header that claims gigabytes must not become a gigabyte allocation
            val initial = if (total in 1..MAX_FILE) minOf(total.toInt(), 4 * 1024 * 1024) else 1 shl 20
            val out = java.io.ByteArrayOutputStream(initial)
            val buffer = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                var read = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    read += n
                    if (read > MAX_FILE) throw IOException(tr("файл слишком большой: {}", url))
                    out.write(buffer, 0, n)
                    onProgress(read, total)
                }
            }
            return out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }
}
