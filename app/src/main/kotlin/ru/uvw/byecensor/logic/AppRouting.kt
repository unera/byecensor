package ru.uvw.byecensor.logic

/**
 * Which apps the VPN interface carries and which it leaves alone.
 *
 * Android's VpnService has two lists and they cannot be mixed: `addDisallowedApplication` names
 * apps that bypass the tunnel, `addAllowedApplication` names the only apps that use it. A VPN
 * builder with neither list carries every app, which is what the phone does when no per-app
 * routing is configured at all.
 *
 * The switch `direct` says what the chosen apps mean: checked — they go around the tunnel
 * (blacklist, the default), unchecked — only they go through it (whitelist). An empty list is
 * "carry everything" in both cases: there is no VpnService way to say "carry nobody", and an
 * empty whitelist would silently turn into the same thing, so it is stated here once.
 */
object AppRouting {
    enum class Mode {
        /** Every app goes through the tunnel (the app itself is always excluded separately). */
        ALL,
        /** The listed apps bypass the tunnel; everything else goes through it. */
        EXCLUDE,
        /** Only the listed apps go through the tunnel; everything else is direct. */
        ONLY,
    }

    data class Plan(val mode: Mode, val packages: List<String>)

    fun plan(direct: Boolean, selected: List<String>): Plan {
        val packages = Autostart.clean(selected)
        if (packages.isEmpty()) return Plan(Mode.ALL, emptyList())
        return Plan(if (direct) Mode.EXCLUDE else Mode.ONLY, packages)
    }

    /** What the interface was built with, to tell a stale tunnel from a current one. */
    fun key(plan: Plan): String = plan.mode.name + ":" + plan.packages.joinToString(",")
}
