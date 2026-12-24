package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Geo
import ru.uvw.byecensor.logic.Autostart
import ru.uvw.byecensor.logic.Byedpi
import ru.uvw.byecensor.logic.ByedpiProbe
import ru.uvw.byecensor.logic.Probe
import ru.uvw.byecensor.logic.Routing
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.Updater
import ru.uvw.byecensor.logic.UpdateScheduler
import ru.uvw.byecensor.store.Store
import java.io.File

/**
 * One settings screen, chosen by the `section` extra.
 *
 * A single activity rather than six: every section is the same shape — a back arrow, a title, a
 * few rows — and six classes would be six copies of that shape with different words.
 */
class SectionActivity : AppCompatActivity() {
    /** Поле журнала и его таймер живого обновления. */
    private var journalText: TextView? = null
    private var journalTestButton: View? = null
    private var journalCancelButton: View? = null
    private var journalSpinner: View? = null
    @Volatile private var testAllCancel = false
    private var journalTick: Runnable? = null
    private val journalHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var store: Store
    private lateinit var root: LinearLayout
    private lateinit var section: String
    /** Выбор файла с маршрутами: код запроса, по которому его узнают в onActivityResult. */
    private val REQUEST_ROUTING = 3001
    /** Состояние разрешения на установку: с ним экран понимает, что надо перерисоваться. */
    private var canInstall = false

    /** Подбор ByeDPI: идёт ли прогон, не попросили ли остановить, что уже получилось. */
    private var byedpiTesting = false
    private var byedpiStop = false
    private var byedpiResults: List<Triple<String, Int, Int>> = emptyList()
    private var byedpiProgress = ""

    override fun onResume() {
        super.onResume()
        // человек уходил на системный экран и, возможно, что-то там переключил
        if (section == "update") {
            if (Updater.canInstall(this) != canInstall) render()
            return
        }
        // «Серверы» возвращаются из «Подбора ByeDPI»: выбранная стратегия уже лежит в настройках,
        // а экран под ним ещё показывает прежние параметры — перерисовываем, чтобы не выглядело,
        // будто выбор потерялся
        if (section == "servers") render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        section = intent.getStringExtra("section").orEmpty()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0b"))
            setPadding(0, dp(24), 0, dp(24))
        }
        // журнал живёт своей прокруткой и должен занимать весь экран: общий ScrollView вокруг
        // него оставлял бы снизу пустую серую полосу
        if (section == "log") {
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0b0b0b"))
            }
            column.addView(root)
            setContentView(column)
        } else {
            setContentView(ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#0b0b0b"))
                addView(root)
            })
        }
        render()
    }

    /**
     * Draw the section that this screen is.
     *
     * Called once from [onCreate] and again after something was edited: a screen that redraws
     * itself in place cannot go stale, which is what `render()` was doing badly here — the list
     * kept showing the name the server had before the edit until the person left and came back.
     */
    private fun render() {
        journalTick?.let { journalHandler.removeCallbacks(it) }
        journalTick = null
        journalText = null
        root.removeAllViews()
        when (section) {
            "params" -> params()
            "update" -> update()
            "routing" -> routing()
            "subscription" -> subscription()
            "servers" -> servers()
            "byedpitest" -> byedpiTest()
            "launch" -> launch()
            "log" -> log()
            else -> finish()
        }
    }

    private fun title(): String = when (section) {
        "params" -> tr("Параметры подключения")
        "update" -> tr("Автоматическое обновление программы")
        "routing" -> tr("Маршрутизация")
        "subscription" -> tr("Подписка")
        "servers" -> tr("Серверы")
        "byedpitest" -> tr("Подбор параметров ByeDPI")
        "launch" -> tr("Автозапуск приложений")
        "log" -> tr("Журнал ядра")
        else -> ""
    }

    /** Save one value and mark the kernel's config stale. */
    private fun saved() {
        store.configDirty = true
        render()
    }

    private fun header(text: String, action: Int = 0, onAction: (() -> Unit)? = null) {
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(14))
            addView(TextView(this@SectionActivity).apply {
                this.text = "←"
                textSize = 22f
                setTextColor(Color.parseColor("#d0d0d0"))
                setPadding(dp(4), dp(4), dp(14), dp(4))
                isClickable = true
                setOnClickListener { finish() }
            })
            addView(TextView(this@SectionActivity).apply {
                this.text = text
                textSize = 20f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (action != 0 && onAction != null) {
                addView(ImageView(this@SectionActivity).apply {
                    setImageResource(action)
                    setColorFilter(Color.parseColor("#d0d0d0"), android.graphics.PorterDuff.Mode.SRC_IN)
                    isClickable = true
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(Color.parseColor("#181818"))
                    }
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                    setOnClickListener { onAction() }
                })
            }
        })
    }

    /**
     * «Автоматическое обновление программы»: расписание, ручная проверка, установка, разрешения.
     *
     * One screen instead of two rows in the menu, because these are steps of one story: how often
     * to look, what came back, what to do with it, and what Android must allow for the last step.
     */
    private fun update() {
        header(title())

        val intervalCard = Ui.card(this)
        intervalCard.addView(Ui.title(this, tr("Проверять обновления")))
        val interval = Updater.Interval.of(store.updateInterval)
        intervalCard.addView(Ui.line(this, interval.label).apply {
            setTextColor(Color.parseColor("#7bd88f"))
        })
        val detail = Ui.line(this, updateDetail(interval))
        intervalCard.addView(detail)
        intervalCard.addView(Ui.line(this,
            tr("Новая версия скачивается сама, а при открытии главного экрана приложение ") +
                tr("спросит, устанавливать ли её")))
        intervalCard.isClickable = true
        intervalCard.setOnClickListener {
            val options = Updater.Interval.entries.map { it.label }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(tr("Проверять обновления"))
                .setSingleChoiceItems(options, Updater.Interval.entries.indexOf(interval)) { dialog, which ->
                    store.updateInterval = Updater.Interval.entries[which].key
                    UpdateScheduler.reschedule(this)
                    dialog.dismiss()
                    render()
                }
                .setNegativeButton(tr("Отмена"), null)
                .show()
        }
        root.addView(intervalCard)

        // Проверка руками: то же, что делает запуск, но по нажатию и с ответом на экране.
        // Скачанное сразу предлагается поставить — ждать следующего входа в главный экран,
        // когда человек уже здесь и явно попросил, было бы странно.
        lateinit var checkButton: TextView
        val state = Ui.line(this, store.pendingUpdateVersion?.let { tr("скачано {}, ждёт установки", it) } ?: "")
        checkButton = Ui.button(this, tr("Проверить обновления")) { checkNow(checkButton, state) }
        root.addView(checkButton)
        root.addView(state.apply { setPadding(dp(28), 0, dp(28), dp(6)) })

        // an update that is already installed is no longer pending
        val pendingVersion0 = store.pendingUpdateVersion
        if (pendingVersion0 != null && !Updater.newer(pendingVersion0, Updater.currentVersion(this))) {
            store.pendingUpdateVersion = null
            store.pendingUpdateFile = null
        }
        val pending = store.pendingUpdate(this)
        val pendingVersion = store.pendingUpdateVersion
        if (pending != null && pendingVersion != null && Updater.newer(pendingVersion, Updater.currentVersion(this))) {
            root.addView(Ui.button(this, tr("Установить обновление {}", pendingVersion)) {
                UpdateUi.install(this, pending)
            })
        }

        // Разрешение — последний шаг этой же истории: без него установка упирается в системный
        // экран, и хорошо бы, чтобы человек узнал об этом здесь, а не в момент обновления.
        canInstall = Updater.canInstall(this)
        val integration = Ui.card(this)
        integration.addView(Ui.title(this, tr("Интеграция с Android")))
        integration.addView(Ui.state(
            this,
            if (canInstall) tr("установка программ: разрешено") else tr("установка программ: запрещено"),
            canInstall,
        ))
        integration.addView(Ui.line(this,
            tr("Без этого разрешения приложение не может поставить скачанное обновление. ") +
                tr("Разрешение даётся системе, а не приложению: Android откроет свой экран")))
        // Тап по всему пункту, а не отдельная кнопка: пункт и есть одно действие, и вторая
        // кнопка внутри него только спрашивала, которую из двух нажимать.
        integration.addView(Ui.line(this, tr("нажмите, чтобы открыть настройки Android"), mono = false).apply {
            setTextColor(Color.parseColor("#4f8fe0"))
        })
        integration.isClickable = true
        integration.setOnClickListener {
            runCatching { Updater.openInstallPermission(this) }
                .onFailure { toast(tr("системный экран не открылся: {}", it.message)) }
        }
        root.addView(integration)
    }

    /** Один запрос к GitHub по нажатию: скачать и сразу предложить установку. */
    private fun checkNow(button: TextView, state: TextView) {
        button.isEnabled = false
        button.alpha = 0.6f
        button.text = tr("проверяю…")
        state.text = ""
        store.lastUpdateCheck = System.currentTimeMillis()
        UpdateScheduler.reschedule(this)
        Thread {
            val outcome = Updater.checkAndDownload(this)
            runOnUiThread {
                button.isEnabled = true
                button.alpha = 1f
                button.text = tr("Проверить обновления")
                val file = outcome.file
                val version = outcome.version
                if (file == null || version == null) {
                    state.text = outcome.text
                    return@runOnUiThread
                }
                store.pendingUpdateVersion = version
                store.pendingUpdateFile = file.name
                state.text = tr("скачано {}, ждёт установки", version)
                // Отказ здесь не отменяет обновление: файл остаётся, и главный экран спросит
                // сам — ровно так, как если бы версию нашла фоновая проверка.
                // the screen shows the downloaded version and the install button too, so a
                // failed install leaves it visible instead of the app forgetting the update
                render()
                UpdateUi.offerInstall(
                    this, version, file,
                    onDecline = { toast(tr("обновление {} ждёт: спрошу на главном экране", version)) },
                    onDismiss = { AppLaunch.fireIfArmed(this) },
                )
            }
        }.apply { isDaemon = true }.start()
    }

    /** Когда проверяли в прошлый раз — и не ждёт ли установки скачанное. */
    private fun updateDetail(interval: Updater.Interval): String {
        if (interval == Updater.Interval.NEVER) return tr("проверка выключена")
        val last = store.lastUpdateCheck
        if (last == 0L) return tr("ещё не проверяли")
        val minutes = (System.currentTimeMillis() - last) / 60_000
        val ago = when {
            minutes < 1 -> tr("только что")
            minutes < 60 -> tr("{} мин назад", minutes)
            minutes < 60 * 24 -> tr("{} ч назад", minutes / 60)
            else -> tr("{} дн назад", minutes / (60 * 24))
        }
        return tr("последняя проверка: {}", ago)
    }

    /** Everything an app needs to reach the proxy: the port and the credentials. */
    private fun params() {
        header(title())
        root.addView(valueRow(tr("Порт"), store.port.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || port !in 1024..65535) {
                toast(tr("порт должен быть числом от 1024 до 65535"))
            } else {
                store.port = port
                saved()
            }
        })
        root.addView(valueRow(tr("Логин"), store.user) { value ->
            if (value.isBlank()) toast(tr("логин не может быть пустым")) else {
                store.user = value
                saved()
            }
        })
        root.addView(valueRow(tr("Пароль"), store.password) { value ->
            if (value.isBlank()) toast(tr("пароль не может быть пустым")) else {
                store.password = value
                saved()
            }
        })
        root.addView(valueRow(tr("Порт HTTP"), store.httpPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast(tr("0 — выключить, иначе порт от 1024 до 65535"))
            } else {
                store.httpPort = port
                saved()
            }
        })
        root.addView(Ui.line(this,
            tr("HTTP-прокси нужен браузерам: они не умеют SOCKS с паролем. 0 — выключено. ") +
                tr("Логин и пароль у него те же")).apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })

        // Telegram принимает настройки прокси ссылкой t.me/socks: адрес, порт, логин и пароль
        // оно вписывает само, и человеку не надо переносить четыре значения с экрана на экран.
        // Логин и пароль берутся из текущих настроек, так что ссылка всегда описывает то, что
        // действительно слушает 127.0.0.1.
        lateinit var telegramButton: TextView
        telegramButton = Ui.button(this, tr("Настроить Telegram автоматически")) {
            configureTelegram(telegramButton)
        }
        root.addView(telegramButton)
        root.addView(Ui.line(this,
            tr("Ядро перезапустится, потом откроется Telegram с уже вписанным прокси ") +
                tr("127.0.0.1:{} — останется включить «Использовать прокси»", store.port)).apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })

        root.addView(valueRow(tr("Порт WhatsApp (чат)"), store.waChatPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast(tr("0 — выключить, иначе порт от 1024 до 65535"))
            } else {
                store.waChatPort = port
                saved()
            }
        })
        root.addView(valueRow(tr("Порт WhatsApp (медиа)"), store.waMediaPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast(tr("0 — выключить, иначе порт от 1024 до 65535"))
            } else {
                store.waMediaPort = port
                saved()
            }
        })
        root.addView(Ui.line(this,
            tr("WhatsApp умеет ходить через собственный прокси-сервер. Впиши порт чата и порт медиа ") +
                tr("(0 — выключено), а в самом WhatsApp укажи хост 127.0.0.1 и эти порты: ") +
                tr("Настройки → Данные и хранилище → Прокси → Настроить прокси. Звонки через прокси ") +
                tr("не работают — это ограничение WhatsApp, а не приложения")).apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })

        // WhatsApp умеет принимать настройки ссылкой wa.me/proxy — тогда хост и порты оно
        // заполняет само. Ссылка нужна только как повод открыть WhatsApp: человеку её видеть
        // незачем, а если он пойдёт руками, у него под рукой те же два значения.
        //
        // Кнопка появляется только когда заданы оба порта. Ссылка с нулём в порту выглядит как
        // удавшаяся настройка и не работает — худший вид ошибки, потому что её потом ищут глазами.
        val waChat = store.waChatPort
        val waMedia = store.waMediaPort
        if (waChat > 0 && waMedia > 0) {
            lateinit var button: TextView
            button = Ui.button(this, tr("Настроить WhatsApp автоматически")) {
                configureWhatsApp(button, waChat, waMedia)
            }
            root.addView(button)
            root.addView(Ui.line(this,
                tr("Ядро перезапустится, потом откроется WhatsApp с уже вписанным адресом ") +
                    tr("127.0.0.1 и портами {} и {} — останется нажать «Готово»", waChat, waMedia)).apply {
                setPadding(dp(28), dp(2), dp(28), dp(6))
            })
        } else {
            root.addView(Ui.line(this,
                tr("Задай оба порта — и здесь появится кнопка, которая настроит WhatsApp сама")).apply {
                setPadding(dp(28), dp(2), dp(28), dp(6))
            })
        }
        root.addView(Ui.card(this).apply {
            // mux cannot be combined with xtls-rprx-vision: that flow is a different framing on
            // the same connection, and the kernel answers "unexpected response version". Saying so
            // here is better than a switch that silently does nothing.
            val flow = store.selected()?.flow.orEmpty()
            val possible = flow.isBlank()
            val label = Ui.line(this@SectionActivity, "")
            val paint = {
                label.text = when {
                    !possible -> tr("Мультиплексирование: недоступно (в ссылке flow={})", flow)
                    store.muxEnabled -> tr("Мультиплексирование: включено")
                    else -> tr("Мультиплексирование: выключено")
                }
                label.setTextColor(
                    when {
                        !possible -> Color.parseColor("#9a9a9a")
                        store.muxEnabled -> Color.parseColor("#7bd88f")
                        else -> Color.parseColor("#e0574f")
                    },
                )
            }
            paint()
            addView(label)
            setOnClickListener {
                if (!possible) {
                    toast(tr("эта конфигурация ходит с xtls-rprx-vision, mux с ней несовместим"))
                    return@setOnClickListener
                }
                store.muxEnabled = !store.muxEnabled
                // no recreate here: re-creating the screen threw the person back a level,
                // and this row is readable on its own without a redraw
                store.configDirty = true
                paint()
                toast(if (store.muxEnabled) tr("мультиплексирование включено") else tr("выключено"))
            }
        })
        root.addView(Ui.line(this,
            tr("Одно соединение на все запросы вместо нового на каждый. Меньше поводов ") +
                tr("придраться тому, кто считает соединения, но первый запрос платит за общую ") +
                tr("сессию. Не работает вместе с xtls-rprx-vision — там mux недоступен")).apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })
        root.addView(valueRow(tr("Адрес теста скорости"), store.speedUrl) { value ->
            if (!value.startsWith("http")) {
                toast(tr("нужен адрес вида https://…"))
            } else {
                store.speedUrl = value
                saved()
            }
        })
        root.addView(Ui.line(this,
            tr("Кнопка «скорость» на главном экране скачивает этот адрес через туннель и показывает ") +
                tr("скорость. По умолчанию — файл Cloudflare на двадцать мегабайт; можно указать свой")).apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })
        root.addView(Ui.line(this, tr("Эти значения вводятся в приложении, которое будет ходить через прокси")).apply {
            setPadding(dp(28), dp(10), dp(28), 0)
        })

        // The journal's own door: a tool on this phone asks it for the log over loopback. Off by
        // giving it port 0; without the right token the door answers "forbidden" and nothing else.
        root.addView(Ui.title(this, tr("Доступ к журналу")).apply {
            setPadding(dp(24), dp(18), dp(24), dp(4))
        })
        root.addView(valueRow(tr("Порт журнала"), store.journalPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast(tr("0 — выключить, иначе порт от 1024 до 65535"))
            } else {
                store.journalPort = port
                restartJournal()
                saved()
            }
        })
        root.addView(valueRow(tr("Токен журнала"), store.journalToken) { value ->
            if (value.length < 8) {
                toast(tr("токен короче 8 символов — такой подберут"))
            } else {
                store.journalToken = value
                restartJournal()
                saved()
            }
        })
        root.addView(Ui.line(this, when {
            store.journalPort > 0 ->
                tr("Журнал доступен только с этого телефона: http://127.0.0.1:{}/", store.journalPort) +
                    tr("journal?token=<токен> — и только пока работает прокси. Токен отличает ") +
                    tr("инструмент от любого другого приложения на телефоне")
            else ->
                tr("Дверь закрыта: журнал можно прочитать только на экране «Журнал ядра» — ") +
                    tr("долгое нажатие копирует его в буфер")
        }).apply { setPadding(dp(28), dp(2), dp(28), dp(6)) })
    }

    /**
     * Two lists of domains.
     *
     * The second one wins: a name that is on "always through the server" goes through the server
     * even if it also appears on "direct". Each name is a plate — long-press removes it, and the
     * field at the bottom adds one, with a square that takes it from the clipboard.
     */
    private fun routing() {
        header(title())
        root.addView(TextView(this).apply {
            text = tr("Маршрутизация трафика")
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(20), dp(4), dp(20), dp(4))
        })
        // The lists are a file: edited on a computer, sent in a chat, pasted back. Both buttons do
        // exactly that, without a text field in between.
        root.addView(Ui.button(this, tr("Экспортировать маршруты")) { exportRouting() })
        root.addView(Ui.button(this, tr("Импортировать из файла")) { importRouting() })
        // Файл из телеграма не всегда доходит до выбора файла: некоторые прошивки открывают
        // «Недавние» без проводника. Буфер обмена — путь, который работает всегда.
        root.addView(Ui.button(this, tr("Импортировать из буфера")) { importRoutingFromClipboard() })
        root.addView(Ui.line(this,
            tr("Файл — обычный YAML: секции direct и vpn, домены и IP-адреса вперемешку, ") +
                tr("подсети тоже; с выбранным файлом геоданных — geoip:ru и geosite:category-ru. ") +
                tr("Зона .ru уходит как domain:ru; без префикса запись — подстрока (keyword:), ") +
                tr("а для регулярки есть regexp:")).apply {
            setPadding(dp(28), 0, dp(28), dp(8))
        })
        val loaded = geoCodes()
        val invalid = if (loaded == null) {
            emptySet()
        } else {
            Routing.invalid(store.directDomains + store.proxyDomains, loaded.first, loaded.second)
        }
        domainSection(
            title = tr("Напрямую"),
            hint = tr("Эти домены идут мимо сервера. Долгое нажатие — удалить. Красным — не сработают"),
            values = store.directDomains,
            onForget = { value -> store.directDomains = store.directDomains - value; store.configDirty = true },
            onAdd = { value -> store.directDomains = store.directDomains + value; store.configDirty = true },
            invalid = invalid,
        )
        domainSection(
            title = tr("Всегда через прокси"),
            hint = tr("Эти домены идут через сервер, даже если попали в список выше. Красным — не сработают"),
            values = store.proxyDomains,
            onForget = { value -> store.proxyDomains = store.proxyDomains - value; store.configDirty = true },
            onAdd = { value -> store.proxyDomains = store.proxyDomains + value; store.configDirty = true },
            invalid = invalid,
        )
        if (invalid.isNotEmpty()) {
            root.addView(Ui.line(this, tr("Не сработают: ") + invalid.joinToString(", ")).apply {
                setTextColor(Color.parseColor("#e0574f"))
                setPadding(dp(20), 0, dp(20), dp(8))
            })
        }
        // Geo files are an optional download: without a chosen source there is nothing to read,
        // and a geoip:/geosite: entry in the lists is simply dropped at start with a line in the log.
        geoSection()
        appRoutingSection()
    }

    private fun appRoutingHint(): String =
        (if (store.appDirect)
            tr("Выбранные приложения идут напрямую, мимо VPN: для них система не считает VPN включённым. ")
        else
            tr("Через VPN идут только выбранные приложения, остальные — напрямую, мимо VPN. ")) +
            tr("Пока список пуст, через VPN идут все приложения.")

    /**
     * Which apps the VPN interface carries and which it leaves out — the same blacklist/whitelist
     * pair a VpnService builder takes (ByeByeDPI calls it «приложение идёт через VPN/мимо VPN»).
     *
     * Every installed launcher app is listed with an indicator: tap toggles it in place, so
     * choosing five apps does not throw the screen back to the top each time. The list is baked
     * into the interface at establish(), and the interface is rebuilt on the way back to the main
     * screen (TunService.reconcile sees the changed plan).
     */
    private fun appRoutingSection() {
        root.addView(TextView(this).apply {
            text = tr("Маршрутизация приложений")
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(20), dp(24), dp(20), dp(2))
        })
        val hint = Ui.line(this, appRoutingHint())
        root.addView(hint.apply { setPadding(dp(20), 0, dp(20), dp(10)) })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(6))
        }
        row.addView(Toggle(this, store.appDirect) { on ->
            store.appDirect = on
            hint.text = appRoutingHint()
        })
        row.addView(TextView(this).apply {
            text = tr("Выбранные приложения идут напрямую")
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(12), 0, 0, 0)
        })
        root.addView(row)
        root.addView(Ui.line(this, tr("Работает в режиме vpn (tun); изменения применятся при возврате на главный экран"))
            .apply { setPadding(dp(20), 0, dp(20), dp(10)) })
        val selected = store.appRoutingApps.toMutableSet()
        val apps = Launcher.installed(this)
        if (apps.isEmpty()) {
            root.addView(Ui.line(this, tr("приложений не видно")).apply { setPadding(dp(20), 0, dp(20), dp(8)) })
            return
        }
        for (app in apps) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(8), dp(20), dp(8))
                isClickable = true
            }
            val mark = TextView(this).apply {
                text = if (app.pkg in selected) "✓" else "○"
                textSize = 15f
                setTextColor(Color.parseColor(if (app.pkg in selected) "#7bd88f" else "#6f6f6f"))
                setPadding(0, 0, dp(12), 0)
            }
            val label = TextView(this).apply {
                text = app.label
                textSize = 15f
                setTextColor(Color.parseColor(if (app.pkg in selected) "#ffffff" else "#9a9a9a"))
            }
            item.addView(mark)
            item.addView(label)
            item.setOnClickListener {
                val now = if (app.pkg in selected) {
                    selected.remove(app.pkg)
                    false
                } else {
                    selected.add(app.pkg)
                    true
                }
                store.appRoutingApps = selected.toList()
                mark.text = if (now) "✓" else "○"
                mark.setTextColor(Color.parseColor(if (now) "#7bd88f" else "#6f6f6f"))
                label.setTextColor(Color.parseColor(if (now) "#ffffff" else "#9a9a9a"))
            }
            root.addView(item)
        }
    }

    private var geoCacheKey = ""
    private var geoCache: Pair<Set<String>, Set<String>>? = null
    private var geoLoading = false

    /**
     * The categories the current geo files carry.
     *
     * Empty when no source is selected or the files are gone; null while they are being read —
     * parsing 30 MB of protobuf from the UI thread froze the screen for a noticeable moment.
     */
    private fun geoCodes(): Pair<Set<String>, Set<String>>? {
        if (store.geoSource.isBlank()) return emptySet<String>() to emptySet()
        val dir = Geo.dir(filesDir)
        val ip = File(dir, "geoip.dat")
        val site = File(dir, "geosite.dat")
        val key = "${store.geoSource}:${ip.length()}:${ip.lastModified()}:${site.length()}:${site.lastModified()}"
        geoCache?.let { if (key == geoCacheKey) return it }
        if (geoLoading) return null
        geoLoading = true
        Thread {
            val value = Geo.categories(dir)
            runOnUiThread {
                geoLoading = false
                geoCacheKey = key
                geoCache = value
                if (!isFinishing && !isDestroyed) render()
            }
        }.apply { isDaemon = true }.start()
        return null
    }

    /** The geo-data selector: which source the files come from, or none at all. */
    private fun geoSection() {
        val current = Geo.source(store.geoSource)
        val card = Ui.card(this)
        card.addView(Ui.title(this, tr("Использовать файл геоданных")))
        card.addView(Ui.line(this, current?.title ?: tr("не использовать")))
        card.addView(Ui.line(this,
            tr("geoip:… и geosite:… в списках работают, только когда файл выбран и скачан. ") +
                tr("Файл перекачивается раз в сутки; новый файл перезапускает ядро")))
        card.setOnClickListener { pickGeoSource() }
        root.addView(card)
        val saved = Geo.source(store.geoFilesSource)
        if (current == null && saved != null && Geo.present(Geo.dir(filesDir))) {
            root.addView(Ui.line(this, tr("сохранённые файлы: {} — включатся без скачивания", saved.title))
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
        }
        val loaded = geoCodes()
        if (current != null && loaded == null) {
            root.addView(Ui.line(this, tr("считаю категории геофайлов…"))
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
            return
        }
        // Only the category counts: the lists themselves carry the entries the user chose,
        // and a template of four categories next to them just repeated what was already there.
        val (geoip, geosite) = loaded ?: (emptySet<String>() to emptySet())
        if (current != null && (geoip.isNotEmpty() || geosite.isNotEmpty())) {
            root.addView(Ui.line(this, tr("geoip: {} категорий · geosite: {} категорий", geoip.size, geosite.size))
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
        }
    }

    private fun pickGeoSource() {
        val labels = listOf(tr("не использовать")) + Geo.SOURCES.map { it.title }
        AlertDialog.Builder(this)
            .setTitle(tr("Использовать файл геоданных"))
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    // files stay on disk: switching geo data off and on again takes the same
                    // version back without downloading it again
                    store.geoSource = ""
                    store.configDirty = true
                    render()
                } else {
                    val source = Geo.SOURCES[which - 1]
                    if (store.geoFilesSource == source.key && Geo.present(Geo.dir(filesDir))) {
                        store.geoSource = source.key
                        store.configDirty = true
                        render()
                        toast(tr("используются сохранённые геофайлы"))
                    } else {
                        downloadGeo(source)
                    }
                }
            }
            .show()
    }

    /** Fetch the pair for the chosen source right away, with a progress bar while it runs. */
    private fun downloadGeo(source: Geo.Source) {
        val state = Ui.line(this, tr("начинаю…"))
        val bar = android.widget.ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal,
        ).apply {
            max = 1000
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(18))
            addView(bar)
            addView(state)
        }
        var cancelled = false
        val dialog = AlertDialog.Builder(this)
            .setTitle(source.title)
            .setView(body)
            .setNegativeButton(tr("Отмена")) { _, _ -> cancelled = true }
            .setCancelable(false)
            .create()
        dialog.show()
        ProxyService.State.log(tr("геоданные: скачиваю {}", source.title))
        Thread {
            val started = System.currentTimeMillis()
            val result = runCatching {
                var shown = 0L
                var shownName = ""
                Geo.install(Geo.dir(filesDir), source) { name, read, total ->
                    if (cancelled) throw java.util.concurrent.CancellationException(tr("отменено"))
                    val now = System.currentTimeMillis()
                    // Progress at most once per second, and the bar starts over for the second
                    // file: the first one finished at 100%, the second is a new download.
                    if (name == shownName && now - shown < 1000) return@install
                    shownName = name
                    shown = now
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (total > 0) {
                            bar.isIndeterminate = false
                            bar.progress = ((read * 1000) / total).toInt()
                            state.text = tr("{}: {} из {} КБ", name, read / 1024, total / 1024)
                        } else {
                            bar.isIndeterminate = true
                            state.text = tr("{}: {} КБ", name, read / 1024)
                        }
                    }
                }
            }
            runOnUiThread {
                dialog.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { changed ->
                    if (store.geoSource.isNotBlank() && store.geoSource != source.key) {
                        // the person picked another source while this download was running
                        ProxyService.State.log(tr("геоданные: {} скачан, но выбран уже другой источник", source.title))
                        return@onSuccess
                    }
                    store.geoSource = source.key
                    store.geoFilesSource = source.key
                    store.geoCheckedAt = System.currentTimeMillis()
                    store.configDirty = true
                    ProxyService.State.log(
                        tr("геоданные: {} — ", source.title) +
                            (if (changed) tr("скачано") else tr("без изменений")) +
                            tr(", {} мс", System.currentTimeMillis() - started),
                    )
                    render()
                    toast(if (changed) tr("геофайлы скачаны") else tr("геофайлы уже актуальны"))
                }.onFailure {
                    if (it is java.util.concurrent.CancellationException) {
                        ProxyService.State.log(tr("геоданные: скачивание отменено"))
                        return@onFailure
                    }
                    ProxyService.State.log(tr("геоданные: не скачалось — {}", it.message))
                    toast(tr("не скачалось: {}", it.message))
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Write the routing lists to a file and let the person send it somewhere.
     *
     * The share sheet is opened right away: an exported file that has to be found in a file manager
     * afterwards is a file that never gets sent.
     */
    private fun exportRouting() {
        val text = Routing.format(store.directDomains, store.proxyDomains)
        val file = File(File(filesDir, "routing"), "routing.yaml").apply {
            parentFile?.mkdirs()
            writeText(text)
        }
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(this, "$packageName.updates", file)
        }.getOrNull()
        if (uri == null) {
            toast(tr("не удалось подготовить файл маршрутов"))
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/yaml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, tr("byecensor: маршруты"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, tr("Отправить маршруты"))) }
            .onFailure { toast(tr("некуда отправить файл")) }
    }

    /**
     * Let the person pick a file with routing lists.
     *
     * `GET_CONTENT` rather than `OPEN_DOCUMENT`: the document picker on some phone builds opens on
     * "Recent" with no way to reach Downloads, while `GET_CONTENT` asks whatever file browser is
     * installed — including the one that saved the file in the first place.
     */
    private fun importRouting() {
        val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "text/*", "application/yaml", "application/x-yaml", "application/octet-stream",
            ))
        }
        runCatching { startActivityForResult(Intent.createChooser(pick, tr("Файл маршрутов")), REQUEST_ROUTING) }
            .onFailure { toast(tr("не удалось открыть выбор файла")) }
    }

    /** The same import from the clipboard: the way that works when no file browser is reachable. */
    private fun importRoutingFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            toast(tr("в буфере пусто"))
            return
        }
        confirmRouting(text)
    }

    private fun applyRouting(uri: android.net.Uri) {
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                // a routing list is kilobytes; a limit keeps a wrong file from eating the heap
                val buffer = CharArray(512 * 1024)
                var length = 0
                while (length < buffer.size) {
                    val read = reader.read(buffer, length, buffer.size - length)
                    if (read <= 0) break
                    length += read
                }
                String(buffer, 0, length)
            }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            toast(tr("файл пустой или не читается"))
            return
        }
        confirmRouting(text)
    }

    /** Show what was found and replace the lists only after the person agrees. */
    private fun confirmRouting(text: String) {
        val lists = Routing.parse(text)
        if (lists.isEmpty) {
            toast(tr("в тексте нет ни direct, ни vpn — ничего не меняю"))
            return
        }
        val rejected = Routing.rejected(lists.direct + lists.vpn)
        val cleared = buildList {
            if (lists.direct.isEmpty()) add(tr("список «Напрямую»"))
            if (lists.vpn.isEmpty()) add(tr("список «Через прокси»"))
        }
        val message = buildString {
            append(tr("Напрямую: ")).append(lists.direct.size).append('\n')
            append(tr("Через прокси: ")).append(lists.vpn.size).append("\n\n")
            append(tr("Текущие списки будут заменены"))
            if (cleared.isNotEmpty()) append(tr(", а ")).append(cleared.joinToString(tr(" и "))).append(tr(" — очищен"))
            if (rejected.isNotEmpty()) {
                append(tr("\n\nПропущено как некорректные: ")).append(rejected.joinToString(", "))
            }
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Импортировать маршруты?"))
            .setMessage(message)
            .setNegativeButton(tr("Отмена"), null)
            .setPositiveButton(tr("Импортировать")) { _, _ ->
                store.directDomains = lists.direct
                store.proxyDomains = lists.vpn
                store.configDirty = true
                toast(tr("маршруты импортированы"))
                render()
            }
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_ROUTING || resultCode != RESULT_OK) return
        data?.data?.let { applyRouting(it) }
    }

    private fun domainSection(
        title: String,
        hint: String,
        values: List<String>,
        onForget: (String) -> Unit,
        onAdd: (String) -> Unit,
        invalid: Set<String> = emptySet(),
    ) {
        root.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(20), dp(18), dp(20), dp(2))
        })
        root.addView(Ui.line(this, hint).apply { setPadding(dp(20), 0, dp(20), dp(10)) })

        if (values.isEmpty()) {
            root.addView(Ui.line(this, tr("пока пусто")).apply { setPadding(dp(20), 0, dp(20), dp(8)) })
        }
        val plates = FlowLayout(this).apply {
            setPadding(dp(16), 0, dp(16), 0)
        }
        for (domain in values) {
            val bad = domain.trim() in invalid
            plates.addView(TextView(this).apply {
                text = domain
                textSize = 15f
                setTextColor(if (bad) Color.parseColor("#e0574f") else Color.WHITE)
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.parseColor(if (bad) "#2a1414" else "#1a1a1a"))
                }
                isClickable = true
                setOnLongClickListener {
                    onForget(domain)
                    render()
                    true
                }
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, dp(8), dp(8)) }
            })
        }
        root.addView(plates)

        val adder = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(0))
        }
        val input = EditText(this).apply {
            setHint(tr("домен, например ru"))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6f6f6f"))
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        adder.addView(input)
        root.addView(adder)
        root.addView(Ui.button(this, tr("Добавить в «{}»", title)) {
            val value = input.text.toString().trim()
            if (value.isBlank()) {
                toast(tr("введите домен"))
            } else {
                onAdd(value)
                render()
            }
        })
    }

    /**
     * Experiment with ByeDPI strategies live: each line of the list is tried with a fresh byedpi
     * process over SOCKS5 against the sites above, and the winning line is one tap away from
     * becoming the profile's arguments.
     */
    private fun byedpiTest() {
        header(title())
        root.addView(Ui.line(this,
            tr("Каждая строка — набор ключей byedpi. Прогон запускает byedpi с ними и проверяет сайты через локальный SOCKS: зелёные прошли все, красные — нет. Нажмите на результат, чтобы подставить его в «Параметры ByeDPI»."))
            .apply { setPadding(dp(20), 0, dp(20), dp(10)) })
        root.addView(valueRow(tr("Сайты для проверки"), store.byedpiTestSites) { value ->
            store.byedpiTestSites = value
            render()
        })
        val strategies = ByedpiProbe.strategies(store.byedpiTestStrategies)
        val strategiesCard = Ui.card(this)
        strategiesCard.addView(Ui.title(this, tr("Стратегии: {} шт.", strategies.size)))
        strategiesCard.addView(Ui.line(this, tr("нажмите, чтобы изменить список (по строке)")))
        strategiesCard.setOnClickListener {
            editMultiline(tr("Стратегии ByeDPI"), store.byedpiTestStrategies) { value ->
                store.byedpiTestStrategies = value
                render()
            }
        }
        root.addView(strategiesCard)
        if (byedpiTesting) {
            root.addView(Ui.line(this, byedpiProgress)
                .apply { setTextColor(Color.parseColor("#7bd88f")); setPadding(dp(20), dp(6), dp(20), dp(6)) })
            root.addView(Ui.button(this, tr("Остановить проверку")) { byedpiStop = true })
        } else {
            root.addView(Ui.button(this, tr("Проверить стратегии")) { startByedpiTest() })
        }
        if (byedpiResults.isNotEmpty()) {
            root.addView(TextView(this).apply {
                text = tr("Результаты — нажмите, чтобы применить")
                textSize = 16f
                setTextColor(Color.WHITE)
                setPadding(dp(20), dp(18), dp(20), dp(2))
            })
        }
        for ((strategy, passed, total) in byedpiResults) {
            val ok = total > 0 && passed == total
            val card = Ui.card(this)
            card.addView(TextView(this).apply {
                text = (if (ok) "✓ " else "✗ ") + "$passed/$total"
                textSize = 16f
                setTextColor(Color.parseColor(if (ok) "#7bd88f" else "#e0574f"))
            })
            card.addView(Ui.line(this, strategy, mono = true))
            card.setOnClickListener {
                if (byedpiTesting) {
                    toast(tr("идёт проверка — дождитесь конца"))
                } else {
                    store.byedpiArgs = strategy
                    store.configDirty = true
                    toast(tr("параметры ByeDPI применены"))
                    finish()
                }
            }
            root.addView(card)
        }
    }

    private fun startByedpiTest() {
        if (byedpiTesting) return
        val sites = ByedpiProbe.sites(store.byedpiTestSites)
        val strategies = ByedpiProbe.strategies(store.byedpiTestStrategies)
        if (sites.isEmpty()) {
            toast(tr("укажите сайты для проверки"))
            return
        }
        if (strategies.isEmpty()) {
            toast(tr("список стратегий пуст"))
            return
        }
        val binary = File(applicationInfo.nativeLibraryDir, "libbyedpi.so")
        if (!binary.exists()) {
            toast(tr("в приложении нет клиента byedpi (libbyedpi.so)"))
            return
        }
        byedpiTesting = true
        byedpiStop = false
        byedpiResults = emptyList()
        byedpiProgress = tr("проверка: 0/{}", strategies.size)
        render()
        Thread {
            val results = mutableListOf<Triple<String, Int, Int>>()
            for ((index, strategy) in strategies.withIndex()) {
                if (byedpiStop) break
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        byedpiProgress = tr("проверяю {}/{}: {}", index + 1, strategies.size, strategy)
                        render()
                    }
                }
                val passed = ByedpiProbe.testStrategy(binary, strategy, sites)
                results += Triple(strategy, passed, sites.size)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        byedpiResults = results.toList()
                        render()
                    }
                }
            }
            runOnUiThread {
                byedpiTesting = false
                byedpiStop = false
                if (!isFinishing && !isDestroyed) render()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun editMultiline(name: String, current: String, done: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 8
            setHorizontallyScrolling(false)
        }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setView(input)
            .setPositiveButton(tr("Сохранить")) { _, _ -> done(input.text.toString()) }
            .setNegativeButton(tr("Отмена"), null)
            .show()
    }

    private fun subscription() {
        header(title())
        root.addView(valueRow(tr("Адрес подписки"), store.subscription.ifBlank { tr("не задана") }) { value ->
            store.subscription = value
            saved()
        })
        root.addView(Ui.button(this, tr("Проверить подписку")) { checkSubscription() })
        root.addView(Ui.button(this, tr("Загрузить серверы")) { loadSubscription() })
    }

    private fun servers() {
        // "+" belongs here: this is the screen where servers are added
        header(title(), R.drawable.ic_plus) { addServers() }
        // ByeDPI is a mode, not a server: one switch shows it in the connection list, and the
        // arguments below are its whole configuration
        val byedpiCard = Ui.card(this)
        byedpiCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Toggle(this@SectionActivity, store.byedpiEnabled) { on ->
                store.byedpiEnabled = on
                saved()
            })
            addView(TextView(this@SectionActivity).apply {
                text = tr("ByeDPI в списке подключений")
                textSize = 16f
                setTextColor(Color.WHITE)
                setPadding(dp(12), 0, 0, 0)
            })
        })
        byedpiCard.addView(Ui.line(this,
            tr("Локальный обход DPI без сервера: IP остаётся свой, xray по-прежнему рулит маршрутами")))
        byedpiCard.addView(Ui.line(this,
            tr("Если не работает — смени ключи: -s 1 (split), -d 1 (disorder), -o 1 (oob); какой подходит, зависит от провайдера")))
        root.addView(byedpiCard)
        root.addView(valueRow(tr("Параметры ByeDPI"), store.byedpiArgs) { value ->
            if (value.isBlank()) {
                toast(tr("пустые параметры: byedpi не будет обходить DPI"))
            }
            store.byedpiArgs = value
            saved()
        })
        root.addView(Ui.button(this, tr("Подобрать параметры ByeDPI")) {
            startActivity(Intent(this, SectionActivity::class.java).putExtra("section", "byedpitest"))
        })
        val servers = store.servers.filter { it.protocol != Server.BYEDPI }
        if (servers.isEmpty()) {
            root.addView(Ui.line(this, tr("пусто: нажмите + на главном экране и вставьте ссылку")).apply {
                setPadding(dp(28), dp(10), dp(28), 0)
            })
            return
        }
        val selected = store.selected()
        for (server in servers) {
            val card = Ui.card(this)
            card.addView(Ui.title(this, (if (server.id == selected?.id) "● " else "○ ") + server.title()))
            card.addView(Ui.line(this, "${server.protocol.uppercase()} / ${server.transport.uppercase()} · ${server.host}:${server.port}"))
            card.setOnClickListener { actions(server) }
            card.setOnLongClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@SectionActivity)
                    .setTitle(tr("Удалить конфигурацию?"))
                    .setMessage(tr("Вы уверены, что хотите удалить «{}»?", server.title()))
                    .setNegativeButton(tr("Отмена"), null)
                    .setPositiveButton(tr("Удалить")) { _, _ ->
                        store.forget(server)
                        render()
                    }
                    .show()
                true
            }
            root.addView(card)
        }
        root.addView(Ui.line(this, tr("нажатие — действия, долгое — забыть")).apply {
            setPadding(dp(28), dp(10), dp(28), 0)
        })
    }

    /**
     * The apps opened once the proxy answers, and the two pauses that space them out.
     *
     * The list comes first: the pauses mean nothing without it, and a person who opens this screen
     * after adding nothing sees what to press rather than two numbers to tune.
     */
    private fun launch() {
        header(title(), R.drawable.ic_plus) { pickApps() }
        val apps = store.launchApps
        if (apps.isEmpty()) {
            root.addView(Ui.line(this, tr("пусто: нажмите + и выберите приложения")).apply {
                setPadding(dp(28), dp(10), dp(28), 0)
            })
        } else {
            for (pkg in apps) {
                val name = Launcher.label(this, pkg) ?: pkg
                val card = Ui.card(this)
                card.addView(Ui.title(this, name))
                card.addView(Ui.line(this, pkg))
                card.setOnClickListener {
                    AlertDialog.Builder(this@SectionActivity)
                        .setTitle(tr("Убрать из автозапуска?"))
                        .setMessage(tr("«{}» больше не будет открываться вместе с прокси", name))
                        .setNegativeButton(tr("Отмена"), null)
                        .setPositiveButton(tr("Убрать")) { _, _ ->
                            store.launchApps = Autostart.remove(store.launchApps, pkg)
                            render()
                        }
                        .show()
                }
                root.addView(card)
            }
            root.addView(Ui.line(this, tr("нажатие — убрать; порядок в списке — порядок запуска")).apply {
                setPadding(dp(28), dp(10), dp(28), 0)
            })
        }
        root.addView(intervalRow(tr("Пауза после запуска прокси, с"), store.launchFirstDelay) { value ->
            store.launchFirstDelay = value
            saved()
        })
        root.addView(intervalRow(tr("Пауза между приложениями, с"), store.launchBetweenDelay) { value ->
            store.launchBetweenDelay = value
            saved()
        })
        // Without this permission Android drops a background startActivity without a word, so the
        // screen says it before the list is used rather than after a launch that did nothing.
        if (!Launcher.overlayAllowed(this)) {
            val card = Ui.card(this)
            card.addView(Ui.title(this, tr("Сначала разрешите ограниченные настройки")))
            card.addView(Ui.line(this,
                tr("Android не открывает чужие приложения из фона — открывает только с разрешением ") +
                    tr("«Поверх других приложений». Но приложению не из магазина система его пока ") +
                    tr("не даёт: на странице приложения откройте меню ⋮ справа сверху и выберите ") +
                    tr("«Разрешить ограниченные настройки». Потом вернитесь сюда")))
            card.addView(Ui.button(this, tr("Открыть страницу приложения")) {
                runCatching { startActivity(Launcher.appSettings(this)) }
            })
            card.addView(Ui.button(this, tr("Поверх других приложений")) {
                runCatching { startActivity(Launcher.overlaySettings(this)) }
            })
            root.addView(card)
        }
    }

    /**
     * Choose from the apps this phone can open — several at once.
     *
     * A single-choice dialog meant adding five apps took five trips through the same list, and the
     * order of the result was the order of those trips, not the order of the list.
     */
    private fun pickApps() {
        val known = store.launchApps
        val available = Launcher.installed(this).filter { it.pkg !in known }
        if (available.isEmpty()) {
            toast(tr("все приложения уже в списке"))
            return
        }
        val picked = BooleanArray(available.size)
        AlertDialog.Builder(this)
            .setTitle(tr("Приложения"))
            .setMultiChoiceItems(available.map { it.label }.toTypedArray(), picked) { _, index, value ->
                picked[index] = value
            }
            .setNegativeButton(tr("Отмена"), null)
            .setPositiveButton(tr("Добавить")) { _, _ ->
                val add = available.filterIndexed { index, _ -> picked[index] }.map { it.pkg }
                if (add.isNotEmpty()) {
                    store.launchApps = Autostart.add(known, add)
                    render()
                }
            }
            .show()
    }

    /** One pause, edited as a number of seconds: a typo must not quietly become an instant start. */
    private fun intervalRow(name: String, current: Int, save: (Int) -> Unit): View {
        val card = Ui.card(this)
        card.addView(Ui.title(this, name))
        card.addView(Ui.line(this, Autostart.label(current)))
        card.setOnClickListener {
            edit(name, current.toString()) { raw ->
                val value = Autostart.parse(raw)
                if (value == null) {
                    toast(tr("нужно число секунд, например 2"))
                } else {
                    save(value)
                }
            }
        }
        return card
    }

    /**
     * What can be done with one saved server.
     *
     * A tap used to mean only "choose this one", so a link that turned out wrong had no door into
     * an edit: the row looked tappable, did nothing visible when it was already the chosen one,
     * and the only way out was to forget it and paste again.
     */
    private fun actions(server: Server) {
        val active = store.selected()?.id == server.id
        val labels = buildList {
            if (!active) add(tr("Сделать активным"))
            add(tr("Переименовать"))
            add(tr("Изменить ссылку"))
            if (server.protocol == Server.MIERU) add(tr("Скопировать ссылку mieru"))
            if (server.protocol == Server.NAIVE) add(tr("Скопировать ссылку naive"))
            if (server.protocol == Server.HYSTERIA2) add(tr("Скопировать ссылку hysteria2"))
            if (server.protocol == Server.TUIC) add(tr("Скопировать ссылку tuic"))
            if (server.protocol == Server.AMNEZIAWG) add(tr("Скопировать конфиг amneziawg"))
            add(tr("Забыть"))
        }
        AlertDialog.Builder(this)
            .setTitle(server.title())
            .setItems(labels.toTypedArray()) { _, index ->
                when (labels[index]) {
                    tr("Сделать активным") -> {
                        store.select(server)
                        render()
                    }
                    tr("Переименовать") -> edit(tr("Имя сервера"), server.title()) { value ->
                        if (value.isBlank()) {
                            toast(tr("имя не может быть пустым"))
                        } else {
                            store.replace(server, server.renamed(value))
                            render()
                        }
                    }
                    tr("Изменить ссылку") -> LinkEditor.show(this, store, server, onSaved = { render() })
                    tr("Скопировать ссылку mieru") -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("mieru", server.mierusLink()))
                        toast(tr("ссылка скопирована"))
                    }
                    tr("Скопировать ссылку naive") -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("naive", server.naiveLink()))
                        toast(tr("ссылка скопирована"))
                    }
                    tr("Скопировать ссылку hysteria2") -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("hysteria2", server.hysteria2Link()))
                        toast(tr("ссылка скопирована"))
                    }
                    tr("Скопировать ссылку tuic") -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("tuic", server.tuicLink()))
                        toast(tr("ссылка скопирована"))
                    }
                    tr("Скопировать конфиг amneziawg") -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("amneziawg", server.link()))
                        toast(tr("ссылка скопирована"))
                    }
                    else -> forget(server)
                }
            }
            .show()
    }

    /** Deleting a configuration is not undoable, so it asks first, with its name. */
    private fun forget(server: Server) {
        AlertDialog.Builder(this)
            .setTitle(tr("Удалить конфигурацию?"))
            .setMessage(tr("Вы уверены, что хотите удалить «{}»?", server.title()))
            .setNegativeButton(tr("Отмена"), null)
            .setPositiveButton(tr("Удалить")) { _, _ ->
                store.forget(server)
                render()
            }
            .show()
    }

    /**
     * The journal, with the lines that matter in colour.
     *
     * Three voices write here — the app, the xray kernel and the mieru client — and a reader
     * scrolling for the one line that explains a failure should not have to parse all three. The
     * classifier is [ru.uvw.byecensor.logic.Journal]; this only paints what it decided.
     */
    private fun coloured(lines: List<String>): CharSequence {
        if (lines.isEmpty()) return tr("пока пусто")
        val builder = android.text.SpannableStringBuilder()
        for (line in lines) {
            val start = builder.length
            builder.append(line).append('\n')
            val colour = when (ru.uvw.byecensor.logic.Journal.level(line)) {
                ru.uvw.byecensor.logic.Journal.Level.ERROR -> "#e0574f"
                ru.uvw.byecensor.logic.Journal.Level.WARN -> "#e0b341"
                ru.uvw.byecensor.logic.Journal.Level.INFO -> null
            } ?: continue
            builder.setSpan(
                android.text.style.ForegroundColorSpan(Color.parseColor(colour)),
                start, builder.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return builder
    }

    /**
     * The kernel's own words, in a box that scrolls on its own.
     *
     * The refresh square sits in the header, not in the flow: a button that scrolls away with the
     * text it refreshes is a button you have to hunt for.
     */
    private fun log() {
        header(title(), R.drawable.ic_refresh) { render() }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), dp(8))
        }
        val startButton = Ui.button(this, tr("тестировать всё")) { journalTestAll() }
        val cancelButton = Ui.button(this, tr("прервать тесты")) {
            testAllCancel = true
            toast(tr("останавливаю тесты…"))
        }
        val spinner = ProgressBar(this).apply { isIndeterminate = true }
        controls.addView(startButton)
        controls.addView(cancelButton)
        controls.addView(spinner)
        root.addView(controls)
        journalTestButton = startButton
        journalCancelButton = cancelButton
        journalSpinner = spinner
        updateTestAllUi()
        val lines = ProxyService.State.lines.takeLast(400)
        val text = TextView(this).apply {
            this.text = coloured(lines)
            textSize = 12f
            setTextColor(Color.parseColor("#9a9a9a"))
            setTypeface(android.graphics.Typeface.MONOSPACE)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setTextIsSelectable(true)
            // a journal is only useful if it can leave the phone: a long press puts the whole
            // thing on the clipboard, and from there it goes into a message instead of a photo
            setOnLongClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(tr("журнал"), this.text.toString()))
                toast(tr("журнал скопирован"))
                true
            }
        }
        val scroller = ScrollView(this).apply {
            addView(text)
            // weight: журнал забирает всё, что осталось от экрана, а не 420 точек из воздуха
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            ).apply { setMargins(dp(12), 0, dp(12), dp(12)) }
            setBackgroundColor(Color.parseColor("#111111"))
        }
        journalText = text
        root.addView(scroller)
        root.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
        )
        // start at the end: the last lines are the ones that matter
        scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
        // Живой журнал: если смотреть на низ — новая строка сразу видна и экран едет за ней;
        // если пролистано выше — строка просто дописывается, а позиция чтения не прыгает.
        var lastCount = -1
        var lastTail = ""
        val tick = object : Runnable {
            override fun run() {
                if (journalText !== text || isFinishing || isDestroyed) return
                val all = ProxyService.State.lines
                val count = all.size
                val tail = all.lastOrNull().orEmpty()
                if (count != lastCount || tail != lastTail) {
                    lastCount = count
                    lastTail = tail
                    val atBottom = !scroller.canScrollVertically(1)
                    text.text = coloured(all.takeLast(400))
                    if (atBottom) scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
                }
                journalHandler.postDelayed(this, 500)
            }
        }
        journalTick = tick
        journalHandler.post(tick)
    }

    override fun onDestroy() {
        byedpiStop = true
        journalTick?.let { journalHandler.removeCallbacks(it) }
        journalTick = null
        journalText = null
        super.onDestroy()
    }

    /**
     * «Тестировать всё»: по очереди поднять каждое соединение, прогнать ping → прокси → QUIC,
     * погасить и перейти к следующему. Если ping не прошёл — остальные проверки не запускаются.
     * В конце — краткий итог по каждому соединению и возврат к прежнему выбору.
     */
    @Volatile private var testingAll = false

    private fun updateTestAllUi() {
        if (testingAll) {
            journalTestButton?.visibility = View.GONE
            journalCancelButton?.visibility = View.VISIBLE
            journalSpinner?.visibility = View.VISIBLE
        } else {
            journalTestButton?.visibility = View.VISIBLE
            journalCancelButton?.visibility = View.GONE
            journalSpinner?.visibility = View.GONE
        }
    }

    private fun journalTestAll() {
        val servers = store.servers
        if (servers.isEmpty()) {
            toast(tr("нет соединений"))
            return
        }
        if (testingAll) {
            toast(tr("тест уже идёт"))
            return
        }
        testingAll = true
        testAllCancel = false
        updateTestAllUi()
        val original = store.selected()
        ProxyService.State.log(tr("тест всех: старт, соединений {}", servers.size))
        Thread({
            var wasRunning = false
            val summary = mutableListOf<String>()
            try {
                wasRunning = ProxyService.State.running || Probe.portOpen(store.port, timeoutMs = 700)
                if (wasRunning) stopProxyAndWait()
                for (server in servers) {
                    if (testAllCancel) break
                    val status = testOne(server)
                    summary += tr("тест [{}] — {}", server.title(), status)
                }
            } catch (error: Throwable) {
                ProxyService.State.log(
                    tr("тест всех: сорвалось: {}", error.message ?: error.javaClass.simpleName),
                )
            } finally {
                stopProxyAndWait()
                if (original != null) store.select(original)
                if (wasRunning && original != null) ProxyService.start(this)
                if (summary.isNotEmpty()) {
                    ProxyService.State.log(tr("тест всех: итог"))
                    for (line in summary) ProxyService.State.log(line)
                }
                if (testAllCancel) ProxyService.State.log(tr("тест всех: прервано"))
                testingAll = false
                runOnUiThread { updateTestAllUi() }
                ProxyService.State.log(tr("тест всех: конец"))
            }
        }, "test-all").apply { isDaemon = true }.start()
    }

    /** Дождаться условия или таймаута; true — дождались. */
    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private fun stopProxyAndWait() {
        if (!ProxyService.State.running && !Probe.portOpen(store.port, timeoutMs = 150)) return
        ProxyService.stop(this)
        waitUntil(10_000) {
            !ProxyService.State.running && !Probe.portOpen(store.port, timeoutMs = 150)
        }
    }

    /** Одно соединение: коннект, ping, proxy, quic (по цепочке), дисконнект; итог — одна строка статуса. */
    private fun testOne(server: Server): String {
        val name = server.title()
        val parts = mutableListOf<String>()
        val status = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + 10_000
        fun left(): Int = (deadline - System.currentTimeMillis()).toInt()
        fun result(): String = status.joinToString(", ")
        try {
            store.select(server)
            ProxyService.start(this)
            val up = waitUntil(left().coerceAtLeast(500).toLong()) {
                testAllCancel || (ProxyService.State.running && ProxyService.State.ready)
            }
            if (testAllCancel) {
                parts += tr("прервано")
                status += tr("прервано")
                return result()
            }
            if (!up) {
                parts += tr("timeout 10 с")
                status += tr("timeout 10 с")
                return result()
            }
            val port = store.port
            val user = store.user
            val pass = store.password
            val pingLeft = left()
            val ping = Probe.ping(port, user, pass, timeoutMs = pingLeft.coerceAtLeast(200))
            if (!ping.ok) {
                parts += tr("ping: {}", ping.text)
                status += "ping fail"
                return result()
            }
            parts += if (ping.ms != null) tr("ping {} мс", ping.ms) else "ping ok"
            status += "ping ok"
            if (testAllCancel) {
                parts += tr("прервано")
                status += tr("прервано")
                return result()
            }
            if (left() <= 0) {
                parts += "proxy: timeout 10 с"
                status += "proxy timeout"
                return result()
            }
            val proxy = Probe.proxy(port, user, pass, timeoutMs = left().coerceAtLeast(200))
            if (!proxy.ok) {
                parts += tr("proxy: {}", proxy.text)
                status += "proxy fail"
                return result()
            }
            parts += "proxy ok"
            status += "proxy ok"
            if (testAllCancel) {
                parts += tr("прервано")
                status += tr("прервано")
                return result()
            }
            if (left() <= 0) {
                parts += "quic: timeout 10 с"
                status += "quic timeout"
                return result()
            }
            val quic = Probe.quic(port, user, pass, timeoutMs = left().coerceAtLeast(200))
            if (!quic.ok) {
                parts += tr("quic: {}", quic.text)
                status += "quic fail"
                return result()
            }
            parts += "quic ok"
            status += "quic ok"
            return result()
        } catch (error: Throwable) {
            parts += tr("сорвалось: {}", error.message ?: error.javaClass.simpleName)
            status += tr("сорвалось")
            return result()
        } finally {
            ProxyService.State.log(tr("тест [{}]: {}", name, parts.joinToString("; ")))
            stopProxyAndWait()
        }
    }

    /** Links and subscriptions both arrive from the clipboard; this is where they are taken in. */
    private fun addServers() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            toast(tr("в буфере пусто"))
            return
        }
        val direct = ru.uvw.byecensor.logic.Server.parseAll(text)
        if (direct.isNotEmpty()) {
            val added = store.add(direct)
            toast(if (added == 0) tr("такие ссылки уже есть") else tr("добавлено: {}", added))
            render()
            return
        }
        // a mieru profile is JSON, not a link: the second engine comes in through this door
        val imported = ru.uvw.byecensor.logic.Server.parseJson(text)
        if (imported.isNotEmpty()) {
            val added = store.add(imported)
            toast(if (added == 0) tr("такой профиль уже есть") else tr("добавлено профилей: {}", added))
            render()
            return
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            store.subscription = text.trim()
            toast(tr("тяну подписку…"))
            Thread {
                runCatching { ru.uvw.byecensor.logic.Subscription.fetch(text.trim()) }
                    .onSuccess { servers ->
                        val added = store.add(servers)
                        runOnUiThread {
                            toast(if (added == 0) tr("новых серверов нет") else tr("добавлено: {}", added))
                            render()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread { toast(tr("подписка: {}", error.message)) }
                    }
            }.apply { isDaemon = true }.start()
            return
        }
        toast(tr("в буфере не ссылка и не профиль: нужна vless://…, naive+https://…, JSON mieru или адрес подписки"))
    }

    /** A setting that is also a thing to copy: the row edits it, the square beside it copies. */
    private fun valueRow(name: String, current: String, done: (String) -> Unit): View {
        val card = Ui.card(this)
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(TextView(this).apply {
            text = name
            textSize = 17f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        line.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_copy)
            contentDescription = tr("скопировать {}", name)
            isClickable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#181818"))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(name, current))
                toast(tr("скопировано: {}", name))
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        })
        card.addView(line)
        card.addView(Ui.line(this, current, mono = true))
        card.setOnClickListener { edit(name, current, done) }
        return card
    }

    /** Apply a changed port or token without waiting for the service to restart. */
    private fun restartJournal() {
        JournalServer.stop()
        runCatching { JournalServer.start(this, store.journalPort) }
    }

    private fun edit(name: String, current: String, done: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setView(input)
            .setPositiveButton(tr("Сохранить")) { _, _ -> done(input.text.toString().trim()) }
            .setNegativeButton(tr("Отмена"), null)
            .show()
    }

    /**
     * Restart the kernel, wait for both WhatsApp doors to answer, then hand WhatsApp a link that
     * fills its proxy settings in by itself.
     *
     * The restart is not politeness. WhatsApp probes the proxy while it saves the settings, so a
     * door that is not up yet — a port that was edited a minute ago, a kernel that is still being
     * replaced — turns the whole gesture into "proxy unavailable", and the person has to find and
     * undo half-filled settings by hand. Waiting for both doors is the difference between a button
     * that works and a button that looks broken.
     *
     * The media door is checked against Meta's certificate, not ours: it is a passthrough, and a
     * media port that answers with our certificate means the traffic is going somewhere else
     * entirely. That check needs the tunnel to be alive, which is exactly the state WhatsApp needs
     * too, so its failure is a real failure and worth saying out loud.
     */
    private fun configureWhatsApp(button: TextView, chat: Int, media: Int) {
        button.isEnabled = false
        button.alpha = 0.6f
        button.text = tr("перезапускаю ядро…")
        // reload replaces the kernel in place; start is for a proxy that is not running at all —
        // reload on a stopped service builds a kernel without the front ports and watchers
        if (ProxyService.State.running) ProxyService.reload(this) else ProxyService.start(this)
        Thread {
            val deadline = System.currentTimeMillis() + 25_000
            var complaint: String? = null
            var ready = false
            while (System.currentTimeMillis() < deadline) {
                val chatAnswer = Probe.whatsappPort(chat, expectOwnCertificate = true, timeoutMs = 1500)
                if (!chatAnswer.ok) {
                    complaint = tr("чат: {}", chatAnswer.text)
                    Thread.sleep(400)
                    continue
                }
                val mediaAnswer = Probe.whatsappPort(media, expectOwnCertificate = false, timeoutMs = 2000)
                if (!mediaAnswer.ok) {
                    complaint = tr("медиа: {}", mediaAnswer.text)
                    Thread.sleep(400)
                    continue
                }
                ready = true
                break
            }
            runOnUiThread {
                button.isEnabled = true
                button.alpha = 1f
                button.text = tr("Настроить WhatsApp автоматически")
                if (!ready) {
                    toast(tr("прокси не поднялся — {}", complaint ?: "двери не ответили за 25 секунд"))
                    return@runOnUiThread
                }
                val link = "https://wa.me/proxy?host=127.0.0.1&chatPort=$chat" +
                    "&mediaPort=$media&chatTLS=true"
                val opened = runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
                }
                if (opened.isFailure) {
                    // WhatsApp не установлен: пусть хотя бы останется, что вписать руками
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("WhatsApp", "127.0.0.1, $chat, $media"))
                    toast(tr("WhatsApp не открылся — адрес и порты скопированы в буфер"))
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * Restart the kernel, wait until the SOCKS door really answers, then hand Telegram a link that
     * fills its proxy settings in by itself.
     *
     * Same reasoning as the WhatsApp button: Telegram pings the proxy while it saves it, so a door
     * that is still coming up turns the gesture into "прокси недоступен" and the person has to
     * clean up half-filled settings. The link is built from the credentials this phone actually
     * uses — a link with a stale password would look like a successful setup and fail on connect.
     */
    private fun configureTelegram(button: TextView) {
        val port = store.port
        val user = store.user
        val password = store.password
        button.isEnabled = false
        button.alpha = 0.6f
        button.text = tr("перезапускаю ядро…")
        if (ProxyService.State.running) ProxyService.reload(this) else ProxyService.start(this)
        Thread {
            val deadline = System.currentTimeMillis() + 25_000
            var complaint: String? = null
            var ready = false
            while (System.currentTimeMillis() < deadline) {
                val answer = Probe.socks(port, user, password, timeoutMs = 3000)
                if (answer.ok) {
                    ready = true
                    break
                }
                complaint = answer.text
                Thread.sleep(400)
            }
            runOnUiThread {
                button.isEnabled = true
                button.alpha = 1f
                button.text = tr("Настроить Telegram автоматически")
                if (!ready) {
                    toast(tr("прокси не поднялся — {}", complaint ?: "SOCKS не ответил за 25 секунд"))
                    return@runOnUiThread
                }
                val link = "https://t.me/socks?server=127.0.0.1&port=$port" +
                    "&user=${encoded(user)}&pass=${encoded(password)}"
                val opened = runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
                }
                if (opened.isFailure) {
                    // Telegram не установлен: пусть хотя бы останется, что вписать руками
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("Telegram", "127.0.0.1, $port, $user, $password"),
                    )
                    toast(tr("Telegram не открылся — адрес, порт, логин и пароль скопированы в буфер"))
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** A value inside a t.me query: a password may contain anything the person typed. */
    private fun encoded(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun checkSubscription() {
        val url = store.subscription
        if (url.isBlank()) {
            toast(tr("сначала задайте адрес подписки"))
            return
        }
        toast(tr("проверяю подписку…"))
        Thread {
            val result = Probe.subscription(url)
            runOnUiThread { toast(result.text) }
        }.apply { isDaemon = true }.start()
    }

    private fun loadSubscription() {
        val url = store.subscription
        if (url.isBlank()) {
            toast(tr("сначала задайте адрес подписки"))
            return
        }
        toast(tr("тяну подписку…"))
        Thread {
            val answer = runCatching { ru.uvw.byecensor.logic.Subscription.fetch(url) }
            runOnUiThread {
                answer.onSuccess { servers ->
                    val added = store.add(servers)
                    toast(if (added == 0) tr("новых серверов нет") else tr("добавлено: {}", added))
                }.onFailure { toast(tr("подписка: {}", it.message)) }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun toast(text: String) =
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
