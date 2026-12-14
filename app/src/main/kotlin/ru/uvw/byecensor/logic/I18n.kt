package ru.uvw.byecensor.logic

import java.util.Locale

/**
 * Interface languages: Russian is the source one, English and Chinese are translations keyed by
 * the Russian text (with `{}` for substituted values).
 *
 * The app has no XML layouts and no string resources — every screen is built in code — so the
 * dictionary is keyed by the string itself: a missing translation falls back to the Russian line
 * instead of showing a bare resource id, and a new line needs no extra bookkeeping.
 */
object I18n {
    /** "ru", "en" or "zh"; the default matches the old app, which always spoke Russian. */
    @Volatile
    var lang: String = "ru"

    /**
     * A stored choice: "ru", "en", "zh", or empty ("system") to follow the phone.
     *
     * An unsupported system language falls back to Russian — the source language of every line.
     */
    fun apply(choice: String?, system: Locale = Locale.getDefault()) {
        val code = choice?.trim().orEmpty().ifEmpty { system.language }
        lang = when {
            code.startsWith("zh", ignoreCase = true) -> "zh"
            code.startsWith("en", ignoreCase = true) -> "en"
            else -> "ru"
        }
    }

    fun t(template: String, vararg args: Any?): String {
        val translated = when (lang) {
            "en" -> I18nEn.EN[template] ?: template
            "zh" -> I18nZh.ZH[template] ?: template
            else -> template
        }
        if (args.isEmpty()) return translated
        return fill(translated, args)
    }

    /** Replace `{}` in order with the arguments; `{{` and `}}` are literal braces. */
    private fun fill(template: String, args: Array<out Any?>): String {
        val out = StringBuilder(template.length + 16)
        var index = 0
        var i = 0
        while (i < template.length) {
            when {
                template.startsWith("{}", i) && index < args.size -> {
                    out.append(args[index++].toString())
                    i += 2
                }
                template.startsWith("{{", i) -> {
                    out.append('{')
                    i += 2
                }
                template.startsWith("}}", i) -> {
                    out.append('}')
                    i += 2
                }
                else -> {
                    out.append(template[i])
                    i += 1
                }
            }
        }
        return out.toString()
    }
}

/** Short alias used at every place a line is shown. */
fun tr(template: String, vararg args: Any?): String = I18n.t(template, *args)
