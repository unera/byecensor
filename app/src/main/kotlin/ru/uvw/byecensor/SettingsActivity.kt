package ru.uvw.byecensor

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import ru.uvw.byecensor.logic.Updater
import ru.uvw.byecensor.store.Store

/**
 * The menu: one row per screen, and the switch that is looked at most often stays here.
 *
 * Split rather than piled into one list: the port and the password are looked at once a year,
 * the log is looked at when something is broken, and mixing them makes both harder to find.
 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var store: Store
    /** Сколько серверов было на экране: меню живёт в фоне, а список меняется на других экранах. */
    private var shownServers = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0b"))
            setPadding(0, dp(24), 0, dp(24))
        }
        setContentView(ScrollView(this).apply { addView(root) })

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(20), dp(8), dp(20), dp(14))
            setOnClickListener { finish() }
            addView(TextView(this@SettingsActivity).apply {
                text = "←"
                textSize = 22f
                setTextColor(Color.parseColor("#d0d0d0"))
                setPadding(0, 0, dp(14), 0)
            })
            addView(TextView(this@SettingsActivity).apply {
                text = "Настройки"
                textSize = 20f
                setTextColor(Color.WHITE)
            })
        })

        // the switch that a person looks for first, kept on the menu itself
        val autostart = Ui.card(this)
        autostart.addView(Ui.title(this, "Соединяться при старте"))
        val state = TextView(this).apply {
            text = if (store.autostart) "включено" else "выключено"
            textSize = 15f
            setTextColor(if (store.autostart) Color.parseColor("#7bd88f") else Color.parseColor("#e0574f"))
            setPadding(0, dp(4), 0, 0)
        }
        autostart.addView(state)
        autostart.addView(Ui.line(this,
            "Прокси поднимется после загрузки телефона и после обновления приложения. " +
                "Если Android откажет — придёт уведомление с кнопкой"))
        autostart.setOnClickListener {
            store.autostart = !store.autostart
            state.text = if (store.autostart) "включено" else "выключено"
            state.setTextColor(
                if (store.autostart) Color.parseColor("#7bd88f") else Color.parseColor("#e0574f"),
            )
        }
        root.addView(autostart)

        root.addView(section("Автоматическое обновление программы", updateSummary(), "update"))
        root.addView(section("Параметры подключения", "${store.port} · ${store.user}", "params"))
        val direct = store.directDomains.size
        val through = store.proxyDomains.size
        root.addView(section(
            "Маршрутизация",
            "${direct} напрямую · ${through} через прокси",
            "routing",
        ))
        root.addView(section("Подписка", store.subscription.ifBlank { "не задана" }, "subscription"))
        root.addView(section("Автозапуск приложений", launchSummary(), "launch"))
        shownServers = store.servers.size
        root.addView(section("Серверы", if (shownServers == 0) "пусто" else "$shownServers шт.", "servers"))
        root.addView(section("Журнал ядра", "строки, которые сказал ядро", "log"))

        // The last row is the way out. The service is a thing that keeps running with no window in
        // front of it, and until now the only doors out were the tile and the system's own app
        // screen — which is where people went looking for "stop" and found "force stop" instead.
        val exit = Ui.card(this)
        exit.addView(TextView(this).apply {
            text = "Остановить и выйти"
            textSize = 18f
            setTextColor(Color.parseColor("#e0574f"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        exit.addView(Ui.line(this, "служба остановится, прокси выключится, приложение закроется"))
        exit.isClickable = true
        exit.setOnClickListener { stopAndExit() }
        root.addView(exit)
    }

    /**
     * Stop the proxy and close every screen of this app.
     *
     * The tunnel goes first: an interface whose kernel has stopped is a black hole — it keeps the
     * phone's traffic with nothing reading it, and every app reports "no network" with nothing on
     * the screen to explain why. Then the service, then the screens: leaving them alive over a
     * stopped proxy shows a state that no longer exists.
     */
    private fun stopAndExit() {
        if (TunService.isUp()) runCatching { TunService.stop(this) }
        runCatching { ProxyService.stop(this) }
        finishAffinity()
    }

    /**
     * Rebuild the menu when the list behind it changed.
     *
     * The count is written once, when the screen is built; adding or forgetting a server on another
     * screen while this one waits in the background left "2 шт." over a list of four. Coming back
     * is the moment to notice.
     */
    override fun onResume() {
        super.onResume()
        val now = Store(this).servers.size
        if (shownServers >= 0 && now != shownServers) recreate()
    }

    /** Что показать в меню про обновления: расписание, и не ждёт ли установки скачанное. */
    private fun updateSummary(): String {
        val interval = Updater.Interval.of(store.updateInterval)
        val pending = store.pendingUpdateVersion
        return when {
            pending != null -> "скачано $pending · ждёт установки"
            interval == Updater.Interval.NEVER -> "проверка выключена"
            else -> "проверять ${interval.label}"
        }
    }

    /** Что показать в меню про автозапуск приложений: сколько их и с какими паузами. */
    private fun launchSummary(): String {
        val apps = store.launchApps.size
        if (apps == 0) return "выключен"
        return "$apps шт. · ${store.launchFirstDelay} с, затем ${store.launchBetweenDelay} с"
    }

    private fun section(title: String, value: String, key: String) =
        Ui.row(this, title, value, "нажмите, чтобы открыть") {
            startActivity(Intent(this, SectionActivity::class.java).putExtra("section", key))
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
