package ru.uvw.byecensor.logic

/**
 * Telling a journal line's severity apart.
 *
 * The journal mixes three voices, and none of them speaks a format of its own:
 *
 * - this app's own lines, in Russian ("tun: интерфейс поднят", "ошибка: …");
 * - the xray kernel's lines, `2026/12/03 16:18:34.567052 [Warning] …`, or a bare
 *   `Failed to start: …` when it dies before it has a logger at all;
 * - the mieru client's lines, `2026-12-03T16:18:34+03:00 FATAL …`.
 *
 * Recognising them is a matter of a few words, and the words are worth writing down once — in the
 * app, in colour, and in a test — instead of judging each screenful by eye. Errors are red,
 * warnings yellow, everything else stays grey.
 */
object Journal {
    enum class Level { INFO, WARN, ERROR }

    private val errors = listOf(
        "[error]", "[fatal]", "fatal", "panic", "failed", "failure", "error",
        "bad file descriptor", "permission denied", "connection refused",
        "ошибка", "не удалось", "отказ", "не поднялось", "не отвечает",
    )

    private val warnings = listOf(
        "[warning]", "[warn]", "warning", " warn", "deprecated", "deprecat", "предупреждение",
    )

    fun level(line: String): Level {
        val lower = line.lowercase()
        // sing-box на Android всегда пробует прочитать packages.xml для process-правил;
        // обычному приложению файл недоступен — это не наша проблема и не ошибка
        if (lower.contains("initialize package manager") && lower.contains("packages.xml")) {
            return Level.INFO
        }
        // строки тестов всегда жёлтые, даже если внутри есть слово «ошибка» или «timeout»:
        // это отчёт о проверке, а не поломка самого журнала
        if (lower.contains("тест [") || lower.contains("тест всех:")) return Level.WARN
        if (errors.any { lower.contains(it) }) return Level.ERROR
        if (warnings.any { lower.contains(it) }) return Level.WARN
        return Level.INFO
    }
}
