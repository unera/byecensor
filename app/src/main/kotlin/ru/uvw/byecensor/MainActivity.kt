package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Probe
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.Traffic
import ru.uvw.byecensor.logic.Updater
import ru.uvw.byecensor.store.Store

/**
 * The one screen: how long it has been up, the button that starts it, and the configurations.
 *
 * The shape follows what people already know from other clients — a clock, one big button, the
 * state in a pill, and the list of configurations under it — because a proxy client is a thing
 * used in a hurry and from memory.
 */
class MainActivity : AppCompatActivity() {
    /** The system's "may this app make a VPN" question, recognised by its request code. */
    private val requestVpn = 7001
    private lateinit var store: Store
    private lateinit var button: ImageView
    private lateinit var clock: TextView
    private lateinit var pill: TextView
    private lateinit var result: TextView
    private lateinit var configs: LinearLayout
    private lateinit var probes: LinearLayout
    /** Одна кнопка тестов: три проверки умещаются в её меню. */
    private lateinit var probeMark: ImageView
    private lateinit var chevron: TextView
    /** Слева от кнопки — эта сессия, справа — всего с последнего сброса. */
    private var sessionTraffic: TrafficColumn? = null
    private var totalTraffic: TrafficColumn? = null
    /** Open or folded, as the person left it last time. */
    private var expanded = false
    private val ticker = Handler(Looper.getMainLooper())
    /** Last measured latency per configuration id, in milliseconds. */
    private val latency = mutableMapOf<String, Int>()
    /** Один запрос к GitHub за одно открытие экрана, сколько бы раз он ни возобновлялся. */
    private var updateAsked = false
    private var updateCheckStarted = false
    /** Последний честный ответ порта: спрашивали сокетом, а не флагом в памяти. */
    private var kernelAlive = false
    private var kernelMisses = 0
    private var restartsTried = 0
    private var lastAliveCheck = 0L
    private var lastRestartAt = 0L
    /** Переключатель tun: его приходится возвращать назад, когда система не дала разрешение. */
    private var tunSwitch: Toggle? = null
    /** Пока идёт переключение, кнопка занята: рестарт ядра занимает секунды, а не мгновение. */
    private lateinit var spinner: android.widget.ProgressBar
    private var transitionArmed = false
    private var transitionArmedAt = 0L
    private var transitionUntil = 0L
    /** Сколько ждать рестарта ядра, прежде чем вернуть кнопке право нажатия. */
    private val transitionMs = 15_000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        // the list opens or stays folded exactly as the person left it
        expanded = store.listExpanded
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0b"))
        }
        // Колонка, а не наложение: прокрутка занимает всё, что осталось, панель внизу — ровно
        // своей высоты. Раньше панель висела поверх содержимого, и при коротком списке
        // серверов её серый фон занимал всю пустоту экрана.
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0b"))
        }
        column.addView(ScrollView(this).apply {
            // без явного фона прокрутка показывает цвет темы — светлую полосу под содержимым
            setBackgroundColor(Color.parseColor("#0b0b0b"))
            addView(root)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
        ))
        column.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#111111"))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(10), dp(24), dp(10))
            // помощь слева, настройки справа: две крайние точки полосы, между ними пусто
            addView(TextView(this@MainActivity).apply {
                text = tr("? помощь")
                textSize = 14f
                setTextColor(Color.parseColor("#8b8b8b"))
                isClickable = true
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, HelpActivity::class.java))
                }
            })
            addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_settings)
                isClickable = true
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                }
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            })
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        setContentView(column)
        build(root)
    }

    override fun onResume() {
        super.onResume()
        askForBatteryFreedom()
        // Порядок: сначала вопрос про скачанное обновление, потом всё остальное. Если человек
        // ушёл на другой экран и вернулся, вопрос вернётся вместе с ним — как и обещано.
        updateAsked = false
        askInstallUpdate()
        lookForUpdate()
        // прокси живёт всегда: приложение открыто — значит локальный порт уже слушает, и
        // приложениям не нужно ждать, пока человек нажмёт что-то
        if (!ProxyService.State.running) ProxyService.start(this)
        // a VpnService does not outlive the app process: the interface comes back on its own when
        // both switches say so, and goes away when either of them stopped saying it
        TunService.reconcile(this)
        // на входе в экран — свежие цифры, а не те, что были на прошлом тике
        if (ProxyService.State.running) ProxyService.pollTraffic(this)
        if (store.configDirty) {
            // Starting the service already builds from the stored settings, so a flag left over
            // from an earlier session must not turn "opened the app" into "reconnected".
            val starting = !ProxyService.State.running
            store.configDirty = false
            if (!starting) {
                runCatching { ProxyService.reload(this, tr("настройки изменены")) }
                pending(tr("применяю настройки…"))
            }
        }
        refresh()
        ticker.post(object : Runnable {
            override fun run() {
                refresh()
                watchKernel()
                ticker.postDelayed(this, 1000)
            }
        })
    }

    override fun onPause() {
        ticker.removeCallbacksAndMessages(null)
        super.onPause()
    }


    /**
     * Ask once for the battery exemption.
     *
     * A foreground service is supposed to be enough, and in plain Android it is. Phones with
     * their own battery rules freeze a sideloaded app the moment it leaves the screen, and then
     * the proxy socket accepts connections that nobody serves — the app that points at it says
     * "no network" while this screen still shows it running.
     */
    private fun askForBatteryFreedom() {
        val power = getSystemService(PowerManager::class.java) ?: return
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        if (store.askedBatteryFreedom) return
        store.askedBatteryFreedom = true
        AlertDialog.Builder(this)
            .setTitle(tr("Не давать системе усыплять прокси"))
            .setMessage(
                tr("Пока прокси работает, телефон будет держать его процесс. Без этого экран ") +
                    tr("гаснет — и приложения видят «нет сети», хотя прокси запущен."),
            )
            .setPositiveButton(tr("Разрешить")) { _, _ ->
                runCatching {
                    startActivity(Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:$packageName"),
                    ))
                }
            }
            .setNegativeButton(tr("Позже"), null)
            .show()
    }

    /**
     * Ask whether to install the update that is already downloaded.
     *
     * The question repeats on every return to this screen until it is answered with «Установить»
     * or until the person turns checking off: an update that was downloaded and then forgotten
     * is exactly how a phone stays on an old version for months.
     */
    private fun askInstallUpdate() {
        if (updateAsked) return
        val file = store.pendingUpdate(this) ?: run {
            // файл пропал (почистили данные, удалили вручную) — не обещаем то, чего нет
            if (store.pendingUpdateFile != null) {
                store.pendingUpdateVersion = null
                store.pendingUpdateFile = null
            }
            return
        }
        if (isFinishing || isDestroyed) return
        updateAsked = true
        val version = store.pendingUpdateVersion ?: return
        if (!Updater.newer(version, Updater.currentVersion(this))) {
            // обновление уже установлено (или файл от другой версии): вопрос больше не про что
            store.pendingUpdateVersion = null
            store.pendingUpdateFile = null
            return
        }
        // «Позже» не отменяет обновление: файл остаётся, и следующий вход спросит снова
        UpdateUi.offerInstall(
            this, version, file,
            onDecline = { result.text = tr("обновление {} ждёт: спрошу при следующем входе", version) },
            // the waiting update is cleared only when the running version actually changes:
            // a failed install must leave the offer in place for the next try
            onStarted = {},
        )
    }

    /**
     * Look for a newer release — by the schedule from the settings, in the background.
     *
     * Nothing is said while it runs: a check that fails (no network, GitHub down, a phone behind
     * a captive portal) is not news, and saying it on every launch would train the person to
     * ignore this screen's messages. A downloaded update, on the other hand, does speak.
     */
    private fun lookForUpdate() {
        if (updateCheckStarted) return
        updateCheckStarted = true
        if (!store.updateDue()) return
        if (store.pendingUpdate(this) != null) return
        store.lastUpdateCheck = System.currentTimeMillis()
        Thread {
            val outcome = Updater.checkAndDownload(this)
            val version = outcome.version ?: return@Thread
            val file = outcome.file ?: return@Thread
            store.pendingUpdateVersion = version
            store.pendingUpdateFile = file.name
            runOnUiThread {
                updateAsked = false
                askInstallUpdate()
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Ask the port, not the flags, whether the proxy is alive — and raise it again when it is not.
     *
     * The failure this exists for: the phone reboots, the boot receiver starts the service, and
     * the service ends up half-born (a kernel that never came up, or a service the system quietly
     * stopped while the app's in-memory flag still says "running"). Everything driven by that flag
     * then refuses to do anything: the big button reloads a service that has nothing to reload,
     * and the proxy stays down until someone kills the service from the notification shade.
     *
     * A connect to the port has no such memory. When it stops answering twice in a row, the
     * service is stopped with `stopService` and started again — not asked, told.
     */
    private fun watchKernel() {
        val now = System.currentTimeMillis()
        if (now - lastAliveCheck < 5_000) return
        lastAliveCheck = now
        // the kernel's own port, not the user-facing one: FrontPort answers even when the kernel
        // behind it is dead, and that made the screen believe a broken proxy was running
        val port = FrontPort.kernelPort(store.port)
        Thread {
            val alive = Probe.portOpen(port)
            runOnUiThread { onKernelVerdict(alive, port) }
        }.apply { isDaemon = true }.start()
    }

    private fun onKernelVerdict(alive: Boolean, port: Int) {
        if (isFinishing || isDestroyed) return
        kernelAlive = alive
        if (alive) {
            kernelMisses = 0
            restartsTried = 0
            // порт ответил — значит ядро живо, даже если флаг остался снятым
            if (!ProxyService.State.ready) ProxyService.State.ready = true
            return
        }
        if (!ProxyService.State.ready && !ProxyService.State.running) {
            // ничего не запущено: это не поломка, а пауза — экран сам поднимет службу
            return
        }
        val now = System.currentTimeMillis()
        // старт ядра занимает до пятнадцати секунд; всё, что моложе, — это ещё не отказ
        if (now - ProxyService.State.startedAt < 20_000) return
        kernelMisses += 1
        if (kernelMisses < 2) return
        if (now - lastRestartAt < 25_000) return
        if (restartsTried >= 3) {
            if (kernelMisses == 2) {
                val why = ProxyService.State.error ?: tr("ядро молчит")
                result.text = tr("прокси не поднимается сам: {}", why)
                ProxyService.State.log(tr("ошибка: три перезапуска подряд не помогли — {}", why))
            }
            return
        }
        kernelMisses = 0
        restartsTried += 1
        lastRestartAt = now
        ProxyService.State.log(tr("порт {} не отвечает — перезапускаю службу", port))
        result.text = tr("прокси не отвечает — перезапускаю…")
        runCatching { ProxyService.restart(this) }
    }

    private fun build(root: LinearLayout) {
        // время — вверху: это первое, что хочется увидеть
        root.addView(TextView(this).apply {
            text = tr("Время подключения")
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9c9c9"))
            setPadding(0, dp(10), 0, dp(2))
        })
        clock = TextView(this).apply {
            text = "00:00:00"
            textSize = 32f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(android.graphics.Typeface.MONOSPACE)
            letterSpacing = 0.08f
        }
        root.addView(clock)

        // тесты — на строку ниже, мельче. Слева режим vpn, справа одна кнопка: три проверки
        // спрашивают редко и по одной, а места три квадрата занимали на полстроки
        probes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(10), dp(5), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(tunMode())
            addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            addView(probeColumn())
        }
        root.addView(probes)

        button = ImageView(this).apply {
            isClickable = true
            setPadding(dp(26), dp(26), dp(26), dp(26))
            setOnClickListener { buttonPressed() }
        }

        // The button's own place, with a spinner behind it. Switching modes rebuilds the kernel and
        // takes seconds; a button that keeps accepting taps during that window turned one press
        // into three, and the last of them undid the first.
        spinner = android.widget.ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor("#4f8fe0"),
            )
            visibility = View.GONE
        }
        val buttonHolder = FrameLayout(this).apply {
            // the square belongs to the holder, not to the icon: the icon disappears while a switch
            // is under way, and an empty spot where the button was looks like a bug
            background = rounded(Color.parseColor("#161616"), 26f)
            addView(button, FrameLayout.LayoutParams(dp(110), dp(110)))
            addView(spinner, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        }

        // трафик — по бокам от кнопки, где его видно не отрывая глаз от состояния: слева то,
        // что ушло за эту сессию, справа — всего с последнего сброса (долгий тап сбрасывает).
        // Родные счётчики ядра живут в его памяти и умирают вместе с ним, поэтому правые числа
        // хранятся в Store и переживают рестарт ядра, обновление и перезагрузку телефона.
        val trafficRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(18) }
        }
        val sessionColumn = trafficColumn(tr("сессия"))
        sessionTraffic = sessionColumn
        trafficRow.addView(sessionColumn.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        trafficRow.addView(buttonHolder, LinearLayout.LayoutParams(dp(110), dp(110)))
        val totalColumn = trafficColumn(tr("всего"))
        totalTraffic = totalColumn
        totalColumn.view.setOnLongClickListener {
            askTrafficReset()
            true
        }
        trafficRow.addView(totalColumn.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // версия — над кнопкой: в переписке чаще всего спрашивают именно её, а искать её
        // в настройках ради одной строки — лишний путь
        root.addView(TextView(this).apply {
            text = tr("версия {}", appVersion())
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6b7280"))
            setPadding(0, dp(12), 0, 0)
        })
        root.addView(trafficRow)

        pill = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9c9c9"))
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = rounded(Color.parseColor("#161616"), 20f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(16)
            }
        }
        root.addView(pill)

        result = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8b8b8b"))
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        root.addView(result)

        // configurations: a header that folds, and one row per server
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1a1a1a"))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener {
                expanded = !expanded
                store.listExpanded = expanded
                refreshConfigs()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(12), dp(18), dp(12), 0) }
        }
        header.addView(TextView(this).apply {
            text = tr("КОНФИГУРАЦИИ")
            textSize = 14f
            letterSpacing = 0.1f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        chevron = TextView(this).apply {
            text = "⌄"
            textSize = 20f
            setTextColor(Color.parseColor("#4f8fe0"))
        }
        header.addView(chevron)
        root.addView(header)

        configs = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(12), 0, dp(12), 0) }
        }
        root.addView(configs)
    }

    private fun glyph(text: String, size: Float, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.parseColor("#4f8fe0"))
        setPadding(dp(16), dp(4), dp(4), dp(4))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radiusDp.toInt()).toFloat()
        setColor(color)
    }

    /**
     * Two numbers with a caption: down on top, up under it.
     *
     * Down first because that is the direction people watch — a video that is not playing is a
     * download problem far more often than an upload one.
     */
    private inner class TrafficColumn(val view: LinearLayout, val up: TextView, val down: TextView) {
        fun set(downBytes: Long, upBytes: Long) {
            // ↑ и ↓ — это U+2191 и U+2193 с селектором текстового начертания (U+FE0E):
            // без него некоторые прошивки подставляют вместо стрелки цветной эмодзи
            down.text = "\u2193\uFE0E " + Traffic.format(downBytes)
            up.text = "\u2191\uFE0E " + Traffic.format(upBytes)
        }
    }

    private fun trafficColumn(title: String): TrafficColumn {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val down = TextView(this).apply {
            textSize = 14f
            text = tr("\u2193\uFE0E 0 Б")
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#c9c9c9"))
            setTypeface(android.graphics.Typeface.MONOSPACE)
        }
        val up = TextView(this).apply {
            textSize = 14f
            text = tr("\u2191\uFE0E 0 Б")
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8b8b8b"))
            setTypeface(android.graphics.Typeface.MONOSPACE)
        }
        val caption = TextView(this).apply {
            text = title
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#6b7280"))
            setPadding(0, dp(4), 0, 0)
        }
        column.addView(down)
        column.addView(up)
        column.addView(caption)
        // a column is a tappable thing only on the right, where the long tap resets the total
        column.isClickable = true
        return TrafficColumn(column, up, down)
    }

    /** Reset the lifetime counter — the session one keeps counting, it is this run's own. */
    private fun askTrafficReset() {
        AlertDialog.Builder(this)
            .setTitle(tr("Сбросить счётчик трафика?"))
            .setMessage(tr("Сумма «всего» начнётся с нуля. Трафик этой сессии останется как есть."))
            .setPositiveButton(tr("Сбросить")) { _, _ ->
                store.trafficUp = 0
                store.trafficDown = 0
                ProxyService.State.totalUp = 0
                ProxyService.State.totalDown = 0
                totalTraffic?.set(0, 0)
                result.text = tr("счётчик трафика сброшен")
            }
            .setNegativeButton(tr("Отмена"), null)
            .show()
    }

    private fun refresh() {
        pendingTicker.removeCallbacks(tick)
        val configured = store.servers.isNotEmpty()
        val running = ProxyService.State.running
        val ready = ProxyService.State.ready

        val viaServer = store.viaServer
        // while the kernel is being rebuilt the button is busy: the spinner says so, and the tap
        // that would otherwise arrive in the middle of it is refused
        val busy = transitioning()
        button.isEnabled = !busy
        button.alpha = if (busy) 0f else 1f
        spinner.visibility = if (busy) View.VISIBLE else View.GONE
        button.setImageResource(
            when {
                !configured -> R.drawable.ic_alert
                viaServer -> R.drawable.ic_pause
                else -> R.drawable.ic_power
            },
        )
        button.setColorFilter(
            when {
                !configured -> Color.parseColor("#e0574f")
                viaServer && ready -> Color.parseColor("#7bd88f")
                else -> Color.parseColor("#4f8fe0")
            },
            PorterDuff.Mode.SRC_IN,
        )

        clock.text = if (ready) uptime() else "00:00:00"
        // the tun interface is the one thing the pill has to mention on its own: in tun mode the
        // proxy is up for every app on the phone, and in "vpn не поднят" nothing is tunneled at all
        val tunUp = TunService.isUp()
        val tunMark = when {
            // with the button off there is no tun by design, and saying so on every glance would
            // only teach the person to ignore this line
            !viaServer -> ""
            tunUp -> " · vpn"
            store.tunMode -> tr(" · vpn не поднят")
            else -> ""
        }
        pill.text = when {
            !configured -> tr("нет конфигурации · напрямую")
            busy -> tr("Переключаю…")
            !viaServer -> if (ready) tr("Напрямую{}", tunMark) else tr("Поднимаю прокси…")
            ready -> tr("Соединено{}", tunMark)
            running -> tr("Запущено, ждём соединения…")
            else -> tr("Не подключено")
        }
        pill.setTextColor(
            when {
                !configured -> Color.parseColor("#e0574f")
                viaServer && ready -> Color.parseColor("#7bd88f")
                else -> Color.parseColor("#c9c9c9")
            },
        )
        // a message about a switch that has already happened is worse than no message: "включаю
        // сервер…" used to sit under the button long after the port answered
        if (ProxyService.State.ready && pendingActive) {
            pendingActive = false
            pendingTicker.removeCallbacks(tick)
            if (result.text.startsWith(pendingText)) result.text = ""
        }
        // the interface is a state, not an event: while both switches say "on" and it is missing,
        // it is brought back by itself instead of waiting for another tap
        val now = System.currentTimeMillis()
        if (!busy && store.viaServer && store.tunMode && !tunUp &&
            now - lastTunAttempt > 5_000
        ) {
            lastTunAttempt = now
            TunService.reconcile(this)
        }
        // the other direction, and the one people notice: the interface is up while the mode says
        // off. A VPN badge, everything tunneled, and a switch that promises the opposite.
        if (!busy && !store.tunMode && tunUp && now - lastTunAttempt > 5_000) {
            lastTunAttempt = now
            ProxyService.State.log(tr("tun: интерфейс поднят, а режим выключен — снимаю"))
            TunService.stop(this)
            // one direct question after the teardown, not a poll: the kernel may hold a duplicate
            // of the descriptor for a moment, and the interface dies with it
            button.postDelayed({ TunService.verifyGone(this) }, 3_000)
        }
        probes.visibility = if (configured) View.VISIBLE else View.GONE
        // the switch keeps its stored position either way; dimming says that right now it decides
        // nothing, because the whole-phone carrying it is about only happens through the server
        tunSwitch?.alpha = if (viaServer) 1f else 0.55f
        sessionTraffic?.set(ProxyService.State.sessionDown, ProxyService.State.sessionUp)
        totalTraffic?.set(ProxyService.State.totalDown, ProxyService.State.totalUp)
        refreshConfigs()
    }

    /**
     * The list of configurations.
     *
     * Folded, it shows the one that is in use — that is the only line worth a glance. Unfolded, it
     * shows everything, because that is what unfolding is for.
     */
    private fun refreshConfigs() {
        chevron.text = if (expanded) "⌄" else "›"
        val servers = store.servers
        val selectedNow = store.selected()
        // The list is rebuilt only when something in it actually changed. It used to be rebuilt
        // every second with the clock, and a tap that landed during the rebuild went to a view that
        // was already being thrown away — which is why switching a profile sometimes needed twenty
        // taps.
        val key = buildString {
            append(expanded).append('|').append(selectedNow?.id).append('|')
            for (server in servers) append(server.id).append(server.name).append(',')
        }
        if (key == configsKey && configs.childCount > 0) return
        configsKey = key
        configs.removeAllViews()
        if (servers.isEmpty()) {
            configs.addView(Ui.line(this, tr("пусто: нажмите + и вставьте ссылку или подписку")).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12))
            })
            return
        }
        val selected = store.selected()
        val visible = if (expanded) servers else listOfNotNull(selected ?: servers.first())
        for (server in visible) {
            configs.addView(configRow(server, server.id == selected?.id))
        }
    }

    /** One configuration: name, protocol and transport, the measured latency, and its own menu. */
    private fun configRow(server: Server, active: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(if (active) Color.parseColor("#2a6bd4") else Color.parseColor("#171717"))
            isClickable = true
            setOnClickListener {
                // the tap says "use this one", and using the one in use is not a reason to
                // rebuild anything: tapping the active profile must not reconnect
                val alreadyActive = store.selected()?.id == server.id
                store.select(server)
                // a running kernel holds the old server: restart it so the tap does what it says
                if (!alreadyActive && ProxyService.State.running) {
                    runCatching { ProxyService.reload(this@MainActivity, tr("смена профиля")) }
                    result.text = tr("переключаю на {}…", server.title())
                    // a different server is a rebuild like any other: the button waits it out
                    armTransition()
                }
                refresh()
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(this).apply {
            text = server.title()
            textSize = 17f
            setTextColor(Color.WHITE)
        })
        texts.addView(TextView(this).apply {
            text = "${server.protocol.uppercase()} / ${server.transport.uppercase()}"
            textSize = 12f
            setTextColor(if (active) Color.parseColor("#dce6ff") else Color.parseColor("#8b8b8b"))
        })
        row.addView(texts)
        latency[server.id]?.let { ms ->
            row.addView(TextView(this).apply {
                text = "${ms}ms"
                textSize = 12f
                setTextColor(Color.parseColor("#7bd88f"))
                setPadding(0, 0, dp(12), 0)
            })
        }
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_proxy)
            setColorFilter(
                if (active) Color.WHITE else Color.parseColor("#9a9a9a"),
                PorterDuff.Mode.SRC_IN,
            )
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            isClickable = true
            setOnClickListener { details(server) }
        })
        return row
    }

    /**
     * Everything about one configuration, and the questions worth asking about it.
     *
     * The actions are a list rather than dialog buttons: all three of the dialog's buttons were
     * already taken, and editing the link is what people look for after a server was pasted — a
     * link that turned out wrong should not have to be deleted and pasted again.
     *
     * The proxy test belongs to the configuration the kernel is running. Offering it on another
     * one would test a different server and report the answer as if it were about this one — so
     * for an inactive row the second button makes it active instead, and says why.
     */
    private fun details(server: Server) {
        val active = store.selected()?.id == server.id
        val running = ProxyService.State.running
        val text = buildString {
            if (server.protocol == Server.BYEDPI) {
                appendLine(tr("BYEDPI · локальный обход DPI, без сервера"))
                appendLine(store.byedpiArgs)
            } else {
                appendLine("${server.protocol.uppercase()} · ${server.host}:${server.port}")
                appendLine(tr("транспорт: {}, защита: {}", server.transport, server.security))
            }
            if (server.sni.isNotBlank()) appendLine("sni: ${server.sni}")
            if (server.path.isNotBlank()) appendLine("path: ${server.path}")
            if (server.fingerprint.isNotBlank()) appendLine(tr("отпечаток TLS: {}", server.fingerprint))
            latency[server.id]?.let { appendLine(tr("задержка: {} мс", it)) }
            if (!active) appendLine()
            if (!active) append(tr("проверка прокси идёт через активный конфиг, а этот — не он"))
        }.trim()

        val actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dialog = AlertDialog.Builder(this)
            .setTitle(server.title())
            .setMessage(text)
            .setView(actions)
            .setNegativeButton(tr("Закрыть"), null)
            .create()

        fun action(label: String, run: () -> Unit) {
            actions.addView(TextView(this).apply {
                this.text = label
                textSize = 16f
                setTextColor(Color.parseColor("#4f8fe0"))
                setPadding(dp(20), dp(14), dp(20), dp(14))
                setOnClickListener { dialog.dismiss(); run() }
            })
        }

        if (server.protocol != Server.BYEDPI) {
            action(tr("Переименовать")) { rename(server) }
            action(tr("Изменить ссылку")) { editLink(server) }
        }
        if (server.protocol == Server.MIERU) {
            action(tr("Скопировать ссылку mieru")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("mieru", server.mierusLink()))
                android.widget.Toast.makeText(
                    this, tr("ссылка скопирована"), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        if (server.protocol == Server.NAIVE) {
            action(tr("Скопировать ссылку naive")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("naive", server.naiveLink()))
                android.widget.Toast.makeText(
                    this, tr("ссылка скопирована"), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        if (server.protocol == Server.HYSTERIA2) {
            action(tr("Скопировать ссылку hysteria2")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("hysteria2", server.hysteria2Link()))
                android.widget.Toast.makeText(
                    this, tr("ссылка скопирована"), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        if (server.protocol == Server.TUIC) {
            action(tr("Скопировать ссылку tuic")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("tuic", server.tuicLink()))
                android.widget.Toast.makeText(
                    this, tr("ссылка скопирована"), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        if (server.protocol == Server.AMNEZIAWG) {
            action(tr("Скопировать конфиг amneziawg")) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("amneziawg", server.link()))
                android.widget.Toast.makeText(
                    this, tr("ссылка скопирована"), android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
        if (server.protocol != Server.BYEDPI) action(tr("Проверить сервер")) {
            pending(tr("проверяю uplink…"))
            setProbesBusy(true)
            Thread {
                val answer = Probe.server(server)
                runOnUiThread {
                    showResult(answer)
                    answer.text.substringAfter(tr("отвечает,")).trim().substringBefore(tr(" мс"))
                        .toIntOrNull()?.let { latency[server.id] = it; refreshConfigs() }
                }
            }.apply { isDaemon = true }.start()
        }
        if (active && running) {
            action(tr("Проверить прокси")) {
                pending(tr("проверяю прокси…"))
                setProbesBusy(true)
                Thread {
                    val answer = Probe.socksHttps(store.port, store.user, store.password)
                    runOnUiThread { showResult(answer) }
                }.apply { isDaemon = true }.start()
            }
        } else if (!active) {
            action(tr("Сделать активным")) {
                val alreadyActive = store.selected()?.id == server.id
                store.select(server)
                if (!alreadyActive && running) {
                    runCatching { ProxyService.reload(this, tr("смена профиля")) }
                    armTransition()
                }
                refresh()
            }
        }
        action(tr("Забыть")) { confirmForget(server) }
        dialog.show()
    }

    /**
     * Rename a server without touching anything else about it.
     *
     * A name is a label, not an address: the id stays, the list keeps its order, and the kernel
     * does not need to be restarted over it.
     */
    private fun rename(server: Server) {
        val input = EditText(this).apply {
            setText(server.title())
            setTextColor(Color.WHITE)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Имя сервера"))
            .setView(input)
            .setPositiveButton(tr("Сохранить")) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) {
                    result.text = tr("имя не может быть пустым")
                } else {
                    store.replace(server, server.renamed(name))
                    result.text = tr("переименовано: {}", name)
                    refresh()
                }
            }
            .setNegativeButton(tr("Отмена"), null)
            .show()
    }

    /** The share link of a saved server, editable in place: see [LinkEditor]. */
    private fun editLink(server: Server) {
        LinkEditor.show(
            context = this,
            store = store,
            server = server,
            onSaved = { saved ->
                result.text = tr("ссылка сохранена: {}", saved.title())
                result.setTextColor(Color.parseColor("#7bd88f"))
                if (ProxyService.State.running && store.selected()?.id == saved.id) {
                    runCatching { ProxyService.reload(this) }
                }
                refresh()
            },
        )
    }

    /** The wait before a verdict: white, because it is neither good news nor bad yet. */
    private var pendingSeconds = 0
    private val pendingTicker = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            pendingSeconds += 1
            result.text = pendingText + " " + pendingSeconds + tr(" с")
            pendingTicker.postDelayed(this, 1000)
        }
    }
    private var pendingText = ""
    /** Идёт ли сейчас ожидание: пока оно идёт, под кнопкой считается счётчик секунд. */
    private var pendingActive = false
    /** Когда в последний раз просили поднять tun — чтобы не спрашивать каждую секунду. */
    private var lastTunAttempt = 0L
    /** Что сейчас нарисовано в списке конфигураций: по этому ключу видно, нужна ли перерисовка. */
    private var configsKey = ""

    private fun pending(text: String) {
        pendingText = text
        pendingActive = true
        pendingSeconds = 0
        pendingTicker.removeCallbacks(tick)
        pendingTicker.postDelayed(tick, 1000)
        result.text = text
        result.setTextColor(Color.WHITE)
    }

    /** Deleting a configuration is not undoable, so it asks first, with its name. */
    private fun confirmForget(server: Server) {
        AlertDialog.Builder(this)
            .setTitle(tr("Удалить конфигурацию?"))
            .setMessage(tr("Вы уверены, что хотите удалить «{}»?", server.title()))
            .setNegativeButton(tr("Отмена"), null)
            .setPositiveButton(tr("Удалить")) { _, _ ->
                store.forget(server)
                refresh()
            }
            .show()
    }

    /** Prefix a message with "ошибка" unless the message already says that word. */
    private fun withPrefix(text: String): String =
        if (text.startsWith(tr("ошибка"), ignoreCase = true)) text else tr("ошибка: {}", text)

    /** Download the configured file through the tunnel and report the rate. */
    private fun testSpeed() {
        if (!ProxyService.State.ready) {
            result.text = tr("прокси ещё поднимается — нажми через пару секунд")
            return
        }
        pending(tr("измеряю скорость…"))
        setProbesBusy(true)
        Thread {
            if (!proxyAnswers()) {
                runOnUiThread {
                    showResult(Probe.Result(false, tr("прокси на {} не отвечает — смотри журнал", store.port)))
                }
                return@Thread
            }
            val answer = Probe.speed(store.speedUrl, store.port, store.user, store.password)
            runOnUiThread {
                showResult(answer)
                probeMark.setImageResource(R.drawable.ic_proxy)
            }
        }.apply { isDaemon = true }.start()
    }

    /** Does UDP/443 (QUIC) make it through the tunnel to a real QUIC server. */
    private fun testQuic() {
        if (!ProxyService.State.ready) {
            result.text = tr("прокси ещё поднимается — нажми через пару секунд")
            return
        }
        pending(tr("проверяю QUIC (UDP/443)…"))
        setProbesBusy(true)
        val run = startProbeRun()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (finishProbeRun(run)) {
                showResult(Probe.Result(false, tr("проверка не уложилась: ") + Probe.stage.ifBlank { tr("неизвестный шаг") }))
            }
        }, 20_000)
        Thread {
            if (!proxyAnswers()) {
                runOnUiThread {
                    if (finishProbeRun(run)) {
                        showResult(Probe.Result(false, tr("прокси на {} не отвечает — смотри журнал", store.port)))
                    }
                }
                return@Thread
            }
            val answer = try {
                Probe.quic(store.port, store.user, store.password)
            } catch (error: Throwable) {
                Probe.Result(false, tr("проверка сорвалась: ") + (error.message ?: error.javaClass.simpleName))
            }
            runOnUiThread {
                if (finishProbeRun(run)) showResult(answer)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun showResult(answer: Probe.Result) {
        pendingActive = false
        pendingTicker.removeCallbacks(tick)
        // тест только что прогнал трафик: счётчики надо забрать у ядра, не дожидаясь тика
        ProxyService.pollTraffic(this)
        setProbesBusy(false)
        result.text = if (answer.ok) answer.text else withPrefix(answer.text)
        result.setTextColor(
            if (answer.ok) Color.parseColor("#7bd88f") else Color.parseColor("#e0574f"),
        )
        probeMark.background = rounded(
            if (answer.ok) Color.parseColor("#14301f") else Color.parseColor("#3a1a18"), 16f,
        )
        probeMark.setColorFilter(
            if (answer.ok) Color.parseColor("#7bd88f") else Color.parseColor("#e0574f"),
            android.graphics.PorterDuff.Mode.SRC_IN,
        )
    }

    /** Is the upstream reachable: the question about the chosen server. */
    private fun testUplink() {
        refreshNetwork()
        val server = store.selected() ?: run {
            result.text = tr("сервер не выбран")
            return
        }
        pending(tr("проверяю uplink…"))
        setProbesBusy(true)
        Thread {
            val answer = if (Probe.udpOnly(server.protocol)) {
                if (!ProxyService.State.running) {
                    Probe.Result(false, tr("прокси не запущен — UDP-сервер проверяется через туннель"))
                } else {
                    Probe.uplink(server, store.port, store.user, store.password)
                }
            } else {
                Probe.server(server)
            }
            runOnUiThread {
                showResult(answer)
                answer.text.substringAfter(tr("отвечает,")).trim().substringBefore(tr(" мс"))
                    .toIntOrNull()?.let { latency[server.id] = it; refreshConfigs() }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Is the local proxy actually there — asked of the port, not of a flag in memory.
     *
     * The flag belongs to whatever service instance this process happens to hold, and it lies in
     * both directions: a kernel left over from a killed process serves traffic while the flag says
     * nothing is running (the tun mode made that easy to see), and a flag set right before the
     * kernel dies says the opposite. The port is the only thing that knows. The flag still
     * short-circuits the happy path, so the common case costs nothing.
     *
     * Only ever called from a worker thread: the fallback is a real socket.
     */
    private fun proxyAnswers(): Boolean =
        ProxyService.State.running || Probe.portOpen(store.port, timeoutMs = 700)

    /** Does traffic come out of the other end, over HTTPS. */
    /** One run at a time: a second press cancels the right to display the first one's result. */
    private var probeRun = 0
    private var probeDone = 0

    private fun startProbeRun(): Int {
        probeRun += 1
        return probeRun
    }

    /** Returns true only for the run that is still current and has not reported yet. */
    private fun finishProbeRun(run: Int): Boolean {
        if (run != probeRun || run == probeDone) return false
        probeDone = run
        return true
    }

    /** Probes must leave through the network the phone is on now, not through a stale default. */
    private fun refreshNetwork() {
        Probe.network = runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork
        }.getOrNull()
    }

    private fun testProxy() {
        if (!ProxyService.State.ready) {
            result.text = tr("прокси ещё поднимается — нажми через пару секунд")
            return
        }
        pending(tr("проверяю прокси…"))
        setProbesBusy(true)
        val run = startProbeRun()
        // A socket timeout is not a promise: DNS, a TLS handshake and a stalled tunnel can each
        // outlast it. The watchdog is what guarantees the screen always ends with an answer.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (finishProbeRun(run)) {
                showResult(Probe.Result(false, tr("проверка не уложилась: ") + Probe.stage.ifBlank { tr("неизвестный шаг") }))
            }
        }, 20_000)
        Thread {
            // asked from this thread, not from the screen: a socket on the UI thread is
            // NetworkOnMainThreadException, and that is a crash rather than a failed test
            if (!proxyAnswers()) {
                runOnUiThread {
                    if (finishProbeRun(run)) {
                        showResult(Probe.Result(false, tr("прокси на {} не отвечает — смотри журнал", store.port)))
                    }
                }
                return@Thread
            }
            val answer = try {
                // 8 seconds per attempt: the whole run has to stay short enough to wait through
                Probe.proxy(store.port, store.user, store.password, timeoutMs = 8000)
            } catch (error: Throwable) {
                Probe.Result(false, tr("проверка сорвалась: ") + (error.message ?: error.javaClass.simpleName))
            }
            ProxyService.State.log(tr("проба прокси: {}", answer.text.replace('\n', ' ')))
            runOnUiThread {
                if (finishProbeRun(run)) showResult(answer)
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * The WhatsApp doors on their own, away from the proxy test: the two answers are independent
     * (the proxy can be fine while a door is dead, and the other way round), so one result must
     * not bury the other. Shown only while at least one door is configured.
     */
    private fun testWhatsapp() {
        val chat = store.waChatPort
        val media = store.waMediaPort
        if (chat <= 0 && media <= 0) {
            result.text = tr("порты WhatsApp выключены")
            return
        }
        pending(tr("проверяю прокси WhatsApp…"))
        setProbesBusy(true)
        Thread {
            val parts = mutableListOf<String>()
            var ok = true
            if (chat > 0) {
                val answer = runCatching { Probe.whatsappPort(chat, expectOwnCertificate = true) }
                    .getOrElse { Probe.Result(false, it.message ?: it.javaClass.simpleName) }
                ok = ok && answer.ok
                parts += tr("WA чат {}: ", chat) + if (answer.ok) answer.text else withPrefix(answer.text)
            }
            if (media > 0) {
                val answer = runCatching { Probe.whatsappPort(media, expectOwnCertificate = false) }
                    .getOrElse { Probe.Result(false, it.message ?: it.javaClass.simpleName) }
                ok = ok && answer.ok
                parts += tr("WA медиа {}: ", media) + if (answer.ok) answer.text else withPrefix(answer.text)
            }
            val text = parts.joinToString("\n")
            ProxyService.State.log(tr("проба WA: {}", text.replace('\n', ' ')))
            runOnUiThread { showResult(Probe.Result(ok, text)) }
        }.apply { isDaemon = true }.start()
    }

    /**
     * The single test button, with its word underneath.
     *
     * The three checks it opens are the same three as before; folding them into a menu is what
     * freed the row for the tun switch. The square still takes the colour of the last verdict, so
     * "it worked" and "it did not" are readable without opening anything.
     */
    private fun probeColumn(): LinearLayout {
        probeMark = ImageView(this).apply {
            setImageResource(R.drawable.ic_proxy)
            contentDescription = tr("тесты")
            isClickable = true
            background = rounded(Color.parseColor("#161616"), 14f)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            setOnClickListener { probeMenu() }
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(probeMark)
            addView(TextView(this@MainActivity).apply {
                text = tr("тест")
                textSize = 8f
                setTextColor(Color.parseColor("#8b8b8b"))
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            })
        }
    }

    /** The tests in one menu: which one is wanted is the operator's question, not ours. */
    private fun probeMenu() {
        // ByeDPI has no server to check: the question "is the server reachable" has no meaning
        // there, the only real test is the proxy one (and it goes through byedpi).
        val names = mutableListOf(tr("проверить прокси"), tr("скорость"), tr("проверить QUIC"))
        val actions = mutableListOf<() -> Unit>({ testProxy() }, { testSpeed() }, { testQuic() })
        if (store.waChatPort > 0 || store.waMediaPort > 0) {
            names.add(1, tr("проверить whatsapp-прокси"))
            actions.add(1, { testWhatsapp() })
        }
        if (store.selected()?.protocol != Server.BYEDPI) {
            names.add(0, tr("проверить сервер"))
            actions.add(0, { testUplink() })
        }
        AlertDialog.Builder(this)
            .setItems(names.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    /** The tun switch with its word: on the left, where the two extra test squares used to be. */
    private fun tunMode(): LinearLayout {
        tunSwitch = Toggle(this, store.tunMode) { on -> setTunMode(on) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tunSwitch)
            // подпись — правее переключателя и того же серого, что слово «тест» под кнопкой:
            // это подпись, а не заголовок, и ярче кнопки она быть не должна
            addView(TextView(this@MainActivity).apply {
                text = tr("режим vpn")
                textSize = 13f
                setTextColor(Color.parseColor("#8b8b8b"))
                setPadding(dp(10), 0, 0, 0)
            })
        }
    }

    /**
     * Turn the tun mode on or off.
     *
     * On means asking the system for a VPN interface first — that question is the person's to
     * answer, and a "no" puts the switch back rather than leaving it lying. Off takes the interface
     * down and restarts the kernel without the tun inbound, so every app goes back to needing its
     * own proxy settings.
     */
    private fun setTunMode(on: Boolean) {
        store.tunMode = on
        if (!on) {
            TunService.stop(this)
            result.text = tr("режим vpn выключен")
            result.setTextColor(Color.parseColor("#c9c9c9"))
            // taking the interface down restarts the kernel too, and that takes the same seconds
            armTransition()
            return
        }
        if (!store.viaServer) {
            // the switch is a preference: the interface belongs to "через сервер", not to it
            result.text = tr("vpn поднимется вместе с кнопкой")
            result.setTextColor(Color.parseColor("#c9c9c9"))
            refresh()
            return
        }
        ensureTun()
    }

    /**
     * Raise the tun interface, asking the system for the right to make one the first time.
     *
     * One path for every way the interface can be wanted — the switch, the big button, the return
     * to this screen — so a missing permission is asked for once and never silently bypassed.
     */
    private fun ensureTun() {
        if (TunService.State.up) return
        val consent = runCatching { android.net.VpnService.prepare(this) }.getOrNull()
        if (consent != null) {
            runCatching { startActivityForResult(consent, requestVpn) }.onFailure {
                store.tunMode = false
                tunSwitch?.setChecked(false)
                result.text = tr("не удалось спросить про VPN: {}", it.message)
            }
            return
        }
        TunService.start(this)
        pending(tr("поднимаю vpn…"))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != requestVpn) return
        if (resultCode == RESULT_OK) {
            TunService.start(this)
            pending(tr("поднимаю vpn…"))
            armTransition()
        } else {
            store.tunMode = false
            tunSwitch?.setChecked(false)
            result.text = tr("без разрешения на VPN туннель не включается")
            result.setTextColor(Color.parseColor("#e0574f"))
        }
    }

    /** While a probe runs, neither asks again: a second tap would race the first answer. */
    private fun setProbesBusy(busy: Boolean) {
        probeMark.isEnabled = !busy
        probeMark.alpha = if (busy) 0.4f else 1f
    }

    private fun uptime(): String {
        val started = ProxyService.State.startedAt
        if (started == 0L) return "00:00:00"
        val seconds = (System.currentTimeMillis() - started) / 1000
        return "%02d:%02d:%02d".format(seconds / 3600, (seconds % 3600) / 60, seconds % 60)
    }

    /**
     * The button chooses what the proxy does, not whether it exists.
     *
     * The local SOCKS is always up — that is the whole point of this app: an app is pointed at
     * `127.0.0.1:1099` once. Pressing the button switches between "carry traffic to the server"
     * and "hand it to the network as is", and the kernel is restarted with the other config.
     */
    private fun buttonPressed() {
        if (transitioning()) {
            result.text = tr("ещё не переключилось: подожди, пока крутилка остановится")
            return
        }
        if (store.servers.isEmpty()) {
            result.text = tr("жду ссылку в буфере обмена")
            addFromClipboard()
            return
        }
        store.viaServer = !store.viaServer
        // the tun preference only decides how "через сервер" is carried: with the button off the
        // interface goes down, so the system stops showing a VPN that carries nothing
        if (store.viaServer) {
            if (store.tunMode) ensureTun()
        } else {
            TunService.stop(this)
        }
        // A reload only replaces a kernel that exists. When the port does not answer there is
        // nothing to replace, and asking politely produced a button that did nothing at all.
        if (ProxyService.State.running && kernelAlive) {
            runCatching { ProxyService.reload(this) }
        } else {
            restartsTried = 0
            kernelMisses = 0
            runCatching { ProxyService.restart(this) }
        }
        pending(if (store.viaServer) tr("включаю сервер…") else tr("переключаю напрямую…"))
        armTransition()
        button.postDelayed({ refresh() }, 600)
    }

    /**
     * Mark the start of a switch that rebuilds the kernel.
     *
     * The switch itself is a couple of lines of state, but making it true takes the service a few
     * seconds: the old kernel is stopped, the new one is started, and only then does the port
     * answer again. During that window the button is a spinner, and a tap on it is refused instead
     * of queued — pressing three times out of doubt used to end on the third press, which undid
     * the first two.
     */
    private fun armTransition() {
        transitionArmed = true
        transitionArmedAt = System.currentTimeMillis()
        transitionUntil = transitionArmedAt + transitionMs
        refresh()
    }

    /** Is a switch still under way? Self-clearing: ready, or a timeout, ends it. */
    private fun transitioning(): Boolean {
        if (!transitionArmed) return false
        val now = System.currentTimeMillis()
        if (now >= transitionUntil) {
            endTransition()
            return false
        }
        // "ready" means the port answered. The grace period covers the moment between the tap and
        // the service picking the change up, when ready is still true from the previous kernel.
        if (ProxyService.State.ready && now - transitionArmedAt > 1_200) {
            endTransition()
            return false
        }
        return true
    }

    /**
     * The switch is over — successfully or not.
     *
     * The "поднимаю vpn… 3 с" line under the button is a running counter, and it used to keep
     * counting after the tunnel had already been refused. Whatever went wrong is said once, here,
     * instead of a spinner that never ends.
     */
    private fun endTransition() {
        transitionArmed = false
        pendingActive = false
        pendingTicker.removeCallbacks(tick)
        // only a real error is reported: the interface may simply have been re-raised by this
        // moment, and a made-up complaint under the button is worse than silence
        val why = ProxyService.State.error
        if (why != null && store.tunMode && store.viaServer && !TunService.State.up) {
            result.text = withPrefix(why)
            result.setTextColor(Color.parseColor("#e0574f"))
        }
    }

    private fun addFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            result.text = tr("в буфере пусто")
            return
        }
        val single = Server.parseAll(text)
        if (single.isNotEmpty()) {
            val added = store.add(single)
            result.text = if (added == 0) tr("такая ссылка уже есть") else tr("добавлено серверов: {}", added)
            refresh()
            return
        }
        // a mieru profile arrives as JSON and not as a link: that is the form its client reads,
        // and the one its own export writes
        val imported = Server.parseJson(text)
        if (imported.isNotEmpty()) {
            val added = store.add(imported)
            result.text = if (added == 0) tr("такой профиль уже есть") else tr("добавлено профилей: {}", added)
            refresh()
            return
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            store.subscription = text.trim()
            result.text = tr("тяну подписку…")
            Thread {
                val answer = Probe.subscription(text.trim())
                val fetched = if (answer.ok) {
                    runCatching { ru.uvw.byecensor.logic.Subscription.fetch(text.trim()) }
                        .getOrDefault(emptyList())
                } else emptyList()
                val added = if (fetched.isNotEmpty()) store.add(fetched) else 0
                runOnUiThread {
                    result.text = when {
                        !answer.ok -> answer.text
                        added == 0 -> tr("в подписке нет новых серверов")
                        else -> tr("из подписки добавлено: {}", added)
                    }
                    refresh()
                }
            }.apply { isDaemon = true }.start()
            return
        }
        result.text = tr("в буфере не ссылка и не профиль: нужна vless://…, naive+https://…, JSON mieru или адрес подписки")
    }

    /** The version the system knows: BuildConfig would need a build feature this app does not use. */
    private fun appVersion(): String = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull() ?: "—"

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
