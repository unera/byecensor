package ru.uvw.byecensor.logic

/**
 * Who may configure byecensor or ask it for the journal.
 *
 * Kept pure so the rule is testable without a device: the only allowed callers are the
 * companion dshnc node and the app itself. A null package means an unknown caller — it is
 * refused, because Android gives no package at all for a plain startActivity from another
 * app's Service context, and allowing it would open the activity to every app on the phone.
 */
object CallerCheck {
    const val DSHNC = "ru.uvw.dshnc"

    fun allows(calling: String?, own: String): Boolean =
        calling != null && (calling == DSHNC || calling == own)
}
