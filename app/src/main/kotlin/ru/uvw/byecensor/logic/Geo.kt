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
            "runetfreedom (Россия)",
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

    fun source(key: String?): Source? = SOURCES.firstOrNull { it.key == key }

    /** Where the downloaded pair lives: filesDir/geo. */
    fun dir(filesDir: File): File = File(filesDir, "geo")

    /** True when both files are on disk. */
    fun present(dir: File): Boolean =
        File(dir, "geoip.dat").exists() && File(dir, "geosite.dat").exists()

    /**
     * A routing entry that names a geo category: "geoip:ru" → ("geoip", "RU"), "geosite:ru" →
     * ("geosite", "RU"); anything else → null.
     *
     * The category is upper-cased because that is how it is stored inside the files (the country
     * codes are uppercase there), while people write them in any case.
     */
    fun entry(value: String): Pair<String, String>? {
        val trimmed = value.trim()
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith(GEOIP) -> "geoip" to trimmed.substring(GEOIP.length).trim().uppercase()
            lower.startsWith(GEOSITE) -> "geosite" to trimmed.substring(GEOSITE.length).trim().uppercase()
            else -> null
        }
    }

    fun isEntry(value: String): Boolean = entry(value) != null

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

    fun codes(file: File): Set<String> =
        if (!file.exists()) emptySet() else runCatching { codes(file.readBytes()) }.getOrDefault(emptySet())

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
            val (kind, code) = entry(value) ?: return@mapNotNull null
            val known = if (kind == "geoip") geoip else geosite
            if (code.isNotEmpty() && code in known) null else Missing(value.trim(), kind, code)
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
        require(codes(geoip).isNotEmpty()) { "geoip.dat с ${source.title} не похож на geoip.dat" }
        require(codes(geosite).isNotEmpty()) { "geosite.dat с ${source.title} не похож на geosite.dat" }
        return Files(geoip, geosite)
    }

    /**
     * Download the pair into [dir] and say whether the files changed.
     *
     * The checksum is of the downloaded file against what is already on disk: equal means the
     * source has nothing new and the kernel need not be touched; a different sum is a new file,
     * and the caller restarts the kernel on it. A failed download throws and leaves the old files
     * where they are.
     */
    fun install(
        dir: File,
        source: Source,
        timeoutMs: Int = 30_000,
        onProgress: (name: String, read: Long, total: Long) -> Unit = { _, _, _ -> },
    ): Boolean {
        val files = fetch(source, timeoutMs, onProgress)
        val changed = !same(dir, "geoip.dat", files.geoip) || !same(dir, "geosite.dat", files.geosite)
        if (!changed) return false
        dir.mkdirs()
        write(dir, "geoip.dat", files.geoip)
        write(dir, "geosite.dat", files.geosite)
        return true
    }

    private fun same(dir: File, name: String, data: ByteArray): Boolean {
        val file = File(dir, name)
        return file.exists() && sha256(file.readBytes()) == sha256(data)
    }

    private fun write(dir: File, name: String, data: ByteArray) {
        val file = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) {
            file.writeBytes(data)
            tmp.delete()
        }
    }

    fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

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
            val out = java.io.ByteArrayOutputStream(if (total in 1..Int.MAX_VALUE) total.toInt() else 1 shl 20)
            val buffer = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                var read = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    read += n
                    onProgress(read, total)
                }
            }
            return out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }
}
