package ru.uvw.byecensor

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
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Geo
import ru.uvw.byecensor.logic.Autostart
import ru.uvw.byecensor.logic.Probe
import ru.uvw.byecensor.logic.Routing
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.Updater
import ru.uvw.byecensor.store.Store
import java.io.File

/**
 * One settings screen, chosen by the `section` extra.
 *
 * A single activity rather than six: every section is the same shape — a back arrow, a title, a
 * few rows — and six classes would be six copies of that shape with different words.
 */
class SectionActivity : AppCompatActivity() {
    private lateinit var store: Store
    private lateinit var root: LinearLayout
    private lateinit var section: String
    /** Выбор файла с маршрутами: код запроса, по которому его узнают в onActivityResult. */
    private val REQUEST_ROUTING = 3001
    /** Состояние разрешения на установку: с ним экран понимает, что надо перерисоваться. */
    private var canInstall = false

    override fun onResume() {
        super.onResume()
        // человек уходил на системный экран и, возможно, что-то там переключил
        if (section != "update") return
        if (Updater.canInstall(this) != canInstall) render()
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
        root.removeAllViews()
        when (section) {
            "params" -> params()
            "update" -> update()
            "routing" -> routing()
            "subscription" -> subscription()
            "servers" -> servers()
            "launch" -> launch()
            "log" -> log()
            else -> finish()
        }
    }

    private fun title(): String = when (section) {
        "params" -> "Параметры подключения"
        "update" -> "Автоматическое обновление программы"
        "routing" -> "Маршрутизация"
        "subscription" -> "Подписка"
        "servers" -> "Серверы"
        "launch" -> "Автозапуск приложений"
        "log" -> "Журнал ядра"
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
        intervalCard.addView(Ui.title(this, "Проверять обновления"))
        val interval = Updater.Interval.of(store.updateInterval)
        intervalCard.addView(Ui.line(this, interval.label).apply {
            setTextColor(Color.parseColor("#7bd88f"))
        })
        val detail = Ui.line(this, updateDetail(interval))
        intervalCard.addView(detail)
        intervalCard.addView(Ui.line(this,
            "Новая версия скачивается сама, а при открытии главного экрана приложение " +
                "спросит, устанавливать ли её"))
        intervalCard.isClickable = true
        intervalCard.setOnClickListener {
            val options = Updater.Interval.entries.map { it.label }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Проверять обновления")
                .setSingleChoiceItems(options, Updater.Interval.entries.indexOf(interval)) { dialog, which ->
                    store.updateInterval = Updater.Interval.entries[which].key
                    dialog.dismiss()
                    render()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        root.addView(intervalCard)

        // Проверка руками: то же, что делает запуск, но по нажатию и с ответом на экране.
        // Скачанное сразу предлагается поставить — ждать следующего входа в главный экран,
        // когда человек уже здесь и явно попросил, было бы странно.
        lateinit var checkButton: TextView
        val state = Ui.line(this, store.pendingUpdateVersion?.let { "скачано $it, ждёт установки" } ?: "")
        checkButton = Ui.button(this, "Проверить обновления") { checkNow(checkButton, state) }
        root.addView(checkButton)
        root.addView(state.apply { setPadding(dp(28), 0, dp(28), dp(6)) })

        val pending = store.pendingUpdate(this)
        val pendingVersion = store.pendingUpdateVersion
        if (pending != null && pendingVersion != null && Updater.newer(pendingVersion, Updater.currentVersion(this))) {
            root.addView(Ui.button(this, "Установить обновление $pendingVersion") {
                UpdateUi.install(this, pending) {
                    store.pendingUpdateVersion = null
                    store.pendingUpdateFile = null
                }
            })
        }

        // Разрешение — последний шаг этой же истории: без него установка упирается в системный
        // экран, и хорошо бы, чтобы человек узнал об этом здесь, а не в момент обновления.
        canInstall = Updater.canInstall(this)
        val integration = Ui.card(this)
        integration.addView(Ui.title(this, "Интеграция с Android"))
        integration.addView(Ui.state(
            this,
            if (canInstall) "установка программ: разрешено" else "установка программ: запрещено",
            canInstall,
        ))
        integration.addView(Ui.line(this,
            "Без этого разрешения приложение не может поставить скачанное обновление. " +
                "Разрешение даётся системе, а не приложению: Android откроет свой экран"))
        // Тап по всему пункту, а не отдельная кнопка: пункт и есть одно действие, и вторая
        // кнопка внутри него только спрашивала, которую из двух нажимать.
        integration.addView(Ui.line(this, "нажмите, чтобы открыть настройки Android", mono = false).apply {
            setTextColor(Color.parseColor("#4f8fe0"))
        })
        integration.isClickable = true
        integration.setOnClickListener {
            runCatching { Updater.openInstallPermission(this) }
                .onFailure { toast("системный экран не открылся: ${it.message}") }
        }
        root.addView(integration)
    }

    /** Один запрос к GitHub по нажатию: скачать и сразу предложить установку. */
    private fun checkNow(button: TextView, state: TextView) {
        button.isEnabled = false
        button.alpha = 0.6f
        button.text = "проверяю…"
        state.text = ""
        Thread {
            val outcome = Updater.checkAndDownload(this)
            runOnUiThread {
                button.isEnabled = true
                button.alpha = 1f
                button.text = "Проверить обновления"
                val file = outcome.file
                val version = outcome.version
                if (file == null || version == null) {
                    state.text = outcome.text
                    return@runOnUiThread
                }
                store.pendingUpdateVersion = version
                store.pendingUpdateFile = file.name
                state.text = "скачано $version, ждёт установки"
                // Отказ здесь не отменяет обновление: файл остаётся, и главный экран спросит
                // сам — ровно так, как если бы версию нашла фоновая проверка.
                UpdateUi.offerInstall(
                    this, version, file,
                    onDecline = { toast("обновление $version ждёт: спрошу на главном экране") },
                    onStarted = {
                        store.pendingUpdateVersion = null
                        store.pendingUpdateFile = null
                    },
                )
            }
        }.apply { isDaemon = true }.start()
    }

    /** Когда проверяли в прошлый раз — и не ждёт ли установки скачанное. */
    private fun updateDetail(interval: Updater.Interval): String {
        if (interval == Updater.Interval.NEVER) return "проверка выключена"
        val last = store.lastUpdateCheck
        if (last == 0L) return "ещё не проверяли"
        val minutes = (System.currentTimeMillis() - last) / 60_000
        val ago = when {
            minutes < 1 -> "только что"
            minutes < 60 -> "$minutes мин назад"
            minutes < 60 * 24 -> "${minutes / 60} ч назад"
            else -> "${minutes / (60 * 24)} дн назад"
        }
        return "последняя проверка: $ago"
    }

    /** Everything an app needs to reach the proxy: the port and the credentials. */
    private fun params() {
        header(title())
        root.addView(valueRow("Порт", store.port.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || port !in 1024..65535) {
                toast("порт должен быть числом от 1024 до 65535")
            } else {
                store.port = port
                saved()
            }
        })
        root.addView(valueRow("Логин", store.user) { value ->
            if (value.isBlank()) toast("логин не может быть пустым") else {
                store.user = value
                saved()
            }
        })
        root.addView(valueRow("Пароль", store.password) { value ->
            if (value.isBlank()) toast("пароль не может быть пустым") else {
                store.password = value
                saved()
            }
        })
        root.addView(valueRow("Порт HTTP", store.httpPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast("0 — выключить, иначе порт от 1024 до 65535")
            } else {
                store.httpPort = port
                saved()
            }
        })
        root.addView(Ui.line(this,
            "HTTP-прокси нужен браузерам: они не умеют SOCKS с паролем. 0 — выключено. " +
                "Логин и пароль у него те же").apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })

        // Telegram принимает настройки прокси ссылкой t.me/socks: адрес, порт, логин и пароль
        // оно вписывает само, и человеку не надо переносить четыре значения с экрана на экран.
        // Логин и пароль берутся из текущих настроек, так что ссылка всегда описывает то, что
        // действительно слушает 127.0.0.1.
        lateinit var telegramButton: TextView
        telegramButton = Ui.button(this, "Настроить Telegram автоматически") {
            configureTelegram(telegramButton)
        }
        root.addView(telegramButton)
        root.addView(Ui.line(this,
            "Ядро перезапустится, потом откроется Telegram с уже вписанным прокси " +
                "127.0.0.1:${store.port} — останется включить «Использовать прокси»").apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })

        root.addView(valueRow("Порт WhatsApp (чат)", store.waChatPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast("0 — выключить, иначе порт от 1024 до 65535")
            } else {
                store.waChatPort = port
                saved()
            }
        })
        root.addView(valueRow("Порт WhatsApp (медиа)", store.waMediaPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast("0 — выключить, иначе порт от 1024 до 65535")
            } else {
                store.waMediaPort = port
                saved()
            }
        })
        root.addView(Ui.line(this,
            "WhatsApp умеет ходить через собственный прокси-сервер. Впиши порт чата и порт медиа " +
                "(0 — выключено), а в самом WhatsApp укажи хост 127.0.0.1 и эти порты: " +
                "Настройки → Данные и хранилище → Прокси → Настроить прокси. Звонки через прокси " +
                "не работают — это ограничение WhatsApp, а не приложения").apply {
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
            button = Ui.button(this, "Настроить WhatsApp автоматически") {
                configureWhatsApp(button, waChat, waMedia)
            }
            root.addView(button)
            root.addView(Ui.line(this,
                "Ядро перезапустится, потом откроется WhatsApp с уже вписанным адресом " +
                    "127.0.0.1 и портами $waChat и $waMedia — останется нажать «Готово»").apply {
                setPadding(dp(28), dp(2), dp(28), dp(6))
            })
        } else {
            root.addView(Ui.line(this,
                "Задай оба порта — и здесь появится кнопка, которая настроит WhatsApp сама").apply {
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
                    !possible -> "Мультиплексирование: недоступно (в ссылке flow=$flow)"
                    store.muxEnabled -> "Мультиплексирование: включено"
                    else -> "Мультиплексирование: выключено"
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
                    toast("эта конфигурация ходит с xtls-rprx-vision, mux с ней несовместим")
                    return@setOnClickListener
                }
                store.muxEnabled = !store.muxEnabled
                // no recreate here: re-creating the screen threw the person back a level,
                // and this row is readable on its own without a redraw
                store.configDirty = true
                paint()
                toast(if (store.muxEnabled) "мультиплексирование включено" else "выключено")
            }
        })
        root.addView(Ui.line(this,
            "Одно соединение на все запросы вместо нового на каждый. Меньше поводов " +
                "придраться тому, кто считает соединения, но первый запрос платит за общую " +
                "сессию. Не работает вместе с xtls-rprx-vision — там mux недоступен").apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })
        root.addView(valueRow("Адрес теста скорости", store.speedUrl) { value ->
            if (!value.startsWith("http")) {
                toast("нужен адрес вида https://…")
            } else {
                store.speedUrl = value
                saved()
            }
        })
        root.addView(Ui.line(this,
            "Кнопка «скорость» на главном экране скачивает этот адрес через туннель и показывает " +
                "скорость. По умолчанию — файл Cloudflare на двадцать мегабайт; можно указать свой").apply {
            setPadding(dp(28), dp(2), dp(28), dp(6))
        })
        root.addView(Ui.line(this, "Эти значения вводятся в приложении, которое будет ходить через прокси").apply {
            setPadding(dp(28), dp(10), dp(28), 0)
        })

        // The journal's own door: a tool on this phone asks it for the log over loopback. Off by
        // giving it port 0; without the right token the door answers "forbidden" and nothing else.
        root.addView(Ui.title(this, "Доступ к журналу").apply {
            setPadding(dp(24), dp(18), dp(24), dp(4))
        })
        root.addView(valueRow("Порт журнала", store.journalPort.toString()) { value ->
            val port = value.toIntOrNull()
            if (port == null || (port != 0 && port !in 1024..65535)) {
                toast("0 — выключить, иначе порт от 1024 до 65535")
            } else {
                store.journalPort = port
                restartJournal()
                saved()
            }
        })
        root.addView(valueRow("Токен журнала", store.journalToken) { value ->
            if (value.length < 8) {
                toast("токен короче 8 символов — такой подберут")
            } else {
                store.journalToken = value
                restartJournal()
                saved()
            }
        })
        root.addView(Ui.line(this, when {
            store.journalPort > 0 ->
                "Журнал доступен только с этого телефона: http://127.0.0.1:${store.journalPort}/" +
                    "journal?token=<токен> — и только пока работает прокси. Токен отличает " +
                    "инструмент от любого другого приложения на телефоне"
            else ->
                "Дверь закрыта: журнал можно прочитать только на экране «Журнал ядра» — " +
                    "долгое нажатие копирует его в буфер"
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
        // The lists are a file: edited on a computer, sent in a chat, pasted back. Both buttons do
        // exactly that, without a text field in between.
        root.addView(Ui.button(this, "Экспортировать маршруты") { exportRouting() })
        root.addView(Ui.button(this, "Импортировать из файла") { importRouting() })
        // Файл из телеграма не всегда доходит до выбора файла: некоторые прошивки открывают
        // «Недавние» без проводника. Буфер обмена — путь, который работает всегда.
        root.addView(Ui.button(this, "Импортировать из буфера") { importRoutingFromClipboard() })
        root.addView(Ui.line(this,
            "Файл — обычный YAML: секции direct и vpn, домены и IP-адреса вперемешку, " +
                "подсети тоже; с выбранным файлом геоданных — geoip:ru и geosite:category-ru. " +
                "Зона .ru уходит как domain:ru; без префикса запись — подстрока (keyword:), " +
                "а для регулярки есть regexp:").apply {
            setPadding(dp(28), 0, dp(28), dp(8))
        })
        val loaded = geoCodes()
        val invalid = if (loaded == null) {
            emptySet()
        } else {
            Routing.invalid(store.directDomains + store.proxyDomains, loaded.first, loaded.second)
        }
        domainSection(
            title = "Напрямую",
            hint = "Эти домены идут мимо сервера. Долгое нажатие — удалить. Красным — не сработают",
            values = store.directDomains,
            onForget = { value -> store.directDomains = store.directDomains - value; store.configDirty = true },
            onAdd = { value -> store.directDomains = store.directDomains + value; store.configDirty = true },
            invalid = invalid,
        )
        domainSection(
            title = "Всегда через прокси",
            hint = "Эти домены идут через сервер, даже если попали в список выше. Красным — не сработают",
            values = store.proxyDomains,
            onForget = { value -> store.proxyDomains = store.proxyDomains - value; store.configDirty = true },
            onAdd = { value -> store.proxyDomains = store.proxyDomains + value; store.configDirty = true },
            invalid = invalid,
        )
        if (invalid.isNotEmpty()) {
            root.addView(Ui.line(this, "Не сработают: " + invalid.joinToString(", ")).apply {
                setTextColor(Color.parseColor("#e0574f"))
                setPadding(dp(20), 0, dp(20), dp(8))
            })
        }
        // Geo files are an optional download: without a chosen source there is nothing to read,
        // and a geoip:/geosite: entry in the lists is simply dropped at start with a line in the log.
        geoSection()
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
        card.addView(Ui.title(this, "Использовать файл геоданных"))
        card.addView(Ui.line(this, current?.title ?: "не использовать"))
        card.addView(Ui.line(this,
            "geoip:… и geosite:… в списках работают, только когда файл выбран и скачан. " +
                "Файл перекачивается раз в сутки; новый файл перезапускает ядро"))
        card.setOnClickListener { pickGeoSource() }
        root.addView(card)
        val saved = Geo.source(store.geoFilesSource)
        if (current == null && saved != null && Geo.present(Geo.dir(filesDir))) {
            root.addView(Ui.line(this, "сохранённые файлы: ${saved.title} — включатся без скачивания")
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
        }
        val loaded = geoCodes()
        if (current != null && loaded == null) {
            root.addView(Ui.line(this, "считаю категории геофайлов…")
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
            return
        }
        val (geoip, geosite) = loaded ?: (emptySet<String>() to emptySet())
        if (current != null && (geoip.isNotEmpty() || geosite.isNotEmpty())) {
            root.addView(Ui.line(this, "geoip: ${geoip.size} категорий · geosite: ${geosite.size} категорий")
                .apply { setPadding(dp(20), dp(6), dp(20), 0) })
            root.addView(Ui.line(this, "Русский шаблон — нажмите, чтобы добавить в «Напрямую»")
                .apply { setPadding(dp(20), dp(8), dp(20), dp(2)) })
            val template = listOf("geoip:ru", "geosite:category-ru", "geoip:private", "geosite:private")
                .filter { item ->
                    val entry = Geo.parseEntry(item) ?: return@filter false
                    (if (entry.kind == "geoip") geoip else geosite).contains(entry.code)
                }
            if (template.isEmpty()) return
            val flow = FlowLayout(this).apply { setPadding(dp(16), 0, dp(16), dp(4)) }
            for (item in template) {
                val have = item in store.directDomains
                flow.addView(TextView(this).apply {
                    text = if (have) "✓ $item" else item
                    textSize = 15f
                    setTextColor(if (have) Color.parseColor("#7bd88f") else Color.WHITE)
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Color.parseColor("#1a1a1a"))
                    }
                    isClickable = true
                    setOnClickListener {
                        store.directDomains = if (have) store.directDomains - item else store.directDomains + item
                        store.configDirty = true
                        render()
                    }
                    layoutParams = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { setMargins(0, 0, dp(8), dp(8)) }
                })
            }
            root.addView(flow)
        }
    }

    private fun pickGeoSource() {
        val labels = listOf("не использовать") + Geo.SOURCES.map { it.title }
        AlertDialog.Builder(this)
            .setTitle("Использовать файл геоданных")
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
                        toast("используются сохранённые геофайлы")
                    } else {
                        downloadGeo(source)
                    }
                }
            }
            .show()
    }

    /** Fetch the pair for the chosen source right away, with a progress bar while it runs. */
    private fun downloadGeo(source: Geo.Source) {
        val state = Ui.line(this, "начинаю…")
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
            .setNegativeButton("Отмена") { _, _ -> cancelled = true }
            .setCancelable(false)
            .create()
        dialog.show()
        ProxyService.State.log("геоданные: скачиваю ${source.title}")
        Thread {
            val started = System.currentTimeMillis()
            val result = runCatching {
                var shown = 0L
                var shownName = ""
                Geo.install(Geo.dir(filesDir), source) { name, read, total ->
                    if (cancelled) throw java.util.concurrent.CancellationException("отменено")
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
                            state.text = "$name: ${read / 1024} из ${total / 1024} КБ"
                        } else {
                            bar.isIndeterminate = true
                            state.text = "$name: ${read / 1024} КБ"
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
                        ProxyService.State.log("геоданные: ${source.title} скачан, но выбран уже другой источник")
                        return@onSuccess
                    }
                    store.geoSource = source.key
                    store.geoFilesSource = source.key
                    store.geoCheckedAt = System.currentTimeMillis()
                    store.configDirty = true
                    ProxyService.State.log(
                        "геоданные: ${source.title} — " +
                            (if (changed) "скачано" else "без изменений") +
                            ", ${System.currentTimeMillis() - started} мс",
                    )
                    render()
                    toast(if (changed) "геофайлы скачаны" else "геофайлы уже актуальны")
                }.onFailure {
                    if (it is java.util.concurrent.CancellationException) {
                        ProxyService.State.log("геоданные: скачивание отменено")
                        return@onFailure
                    }
                    ProxyService.State.log("геоданные: не скачалось — ${it.message}")
                    toast("не скачалось: ${it.message}")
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
            toast("не удалось подготовить файл маршрутов")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/yaml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "byecensor: маршруты")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, "Отправить маршруты")) }
            .onFailure { toast("некуда отправить файл") }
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
        runCatching { startActivityForResult(Intent.createChooser(pick, "Файл маршрутов"), REQUEST_ROUTING) }
            .onFailure { toast("не удалось открыть выбор файла") }
    }

    /** The same import from the clipboard: the way that works when no file browser is reachable. */
    private fun importRoutingFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            toast("в буфере пусто")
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
            toast("файл пустой или не читается")
            return
        }
        confirmRouting(text)
    }

    /** Show what was found and replace the lists only after the person agrees. */
    private fun confirmRouting(text: String) {
        val lists = Routing.parse(text)
        if (lists.isEmpty) {
            toast("в тексте нет ни direct, ни vpn — ничего не меняю")
            return
        }
        val rejected = Routing.rejected(lists.direct + lists.vpn)
        val cleared = buildList {
            if (lists.direct.isEmpty()) add("список «Напрямую»")
            if (lists.vpn.isEmpty()) add("список «Через прокси»")
        }
        val message = buildString {
            append("Напрямую: ").append(lists.direct.size).append('\n')
            append("Через прокси: ").append(lists.vpn.size).append("\n\n")
            append("Текущие списки будут заменены")
            if (cleared.isNotEmpty()) append(", а ").append(cleared.joinToString(" и ")).append(" — очищен")
            if (rejected.isNotEmpty()) {
                append("\n\nПропущено как некорректные: ").append(rejected.joinToString(", "))
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Импортировать маршруты?")
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Импортировать") { _, _ ->
                store.directDomains = lists.direct
                store.proxyDomains = lists.vpn
                store.configDirty = true
                toast("маршруты импортированы")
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
            root.addView(Ui.line(this, "пока пусто").apply { setPadding(dp(20), 0, dp(20), dp(8)) })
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
            setHint("домен, например ru")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6f6f6f"))
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        adder.addView(input)
        root.addView(adder)
        root.addView(Ui.button(this, "Добавить в «$title»") {
            val value = input.text.toString().trim()
            if (value.isBlank()) {
                toast("введите домен")
            } else {
                onAdd(value)
                render()
            }
        })
    }

    private fun subscription() {
        header(title())
        root.addView(valueRow("Адрес подписки", store.subscription.ifBlank { "не задана" }) { value ->
            store.subscription = value
            saved()
        })
        root.addView(Ui.button(this, "Проверить подписку") { checkSubscription() })
        root.addView(Ui.button(this, "Загрузить серверы") { loadSubscription() })
    }

    private fun servers() {
        // "+" belongs here: this is the screen where servers are added
        header(title(), R.drawable.ic_plus) { addServers() }
        val servers = store.servers
        if (servers.isEmpty()) {
            root.addView(Ui.line(this, "пусто: нажмите + на главном экране и вставьте ссылку").apply {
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
                    .setTitle("Удалить конфигурацию?")
                    .setMessage("Вы уверены, что хотите удалить «${server.title()}»?")
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton("Удалить") { _, _ ->
                        store.forget(server)
                        render()
                    }
                    .show()
                true
            }
            root.addView(card)
        }
        root.addView(Ui.line(this, "нажатие — действия, долгое — забыть").apply {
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
            root.addView(Ui.line(this, "пусто: нажмите + и выберите приложения").apply {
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
                        .setTitle("Убрать из автозапуска?")
                        .setMessage("«$name» больше не будет открываться вместе с прокси")
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton("Убрать") { _, _ ->
                            store.launchApps = Autostart.remove(store.launchApps, pkg)
                            render()
                        }
                        .show()
                }
                root.addView(card)
            }
            root.addView(Ui.line(this, "нажатие — убрать; порядок в списке — порядок запуска").apply {
                setPadding(dp(28), dp(10), dp(28), 0)
            })
        }
        root.addView(intervalRow("Пауза после запуска прокси, с", store.launchFirstDelay) { value ->
            store.launchFirstDelay = value
            saved()
        })
        root.addView(intervalRow("Пауза между приложениями, с", store.launchBetweenDelay) { value ->
            store.launchBetweenDelay = value
            saved()
        })
        // Without this permission Android drops a background startActivity without a word, so the
        // screen says it before the list is used rather than after a launch that did nothing.
        if (!Launcher.overlayAllowed(this)) {
            val card = Ui.card(this)
            card.addView(Ui.title(this, "Сначала разрешите ограниченные настройки"))
            card.addView(Ui.line(this,
                "Android не открывает чужие приложения из фона — открывает только с разрешением " +
                    "«Поверх других приложений». Но приложению не из магазина система его пока " +
                    "не даёт: на странице приложения откройте меню ⋮ справа сверху и выберите " +
                    "«Разрешить ограниченные настройки». Потом вернитесь сюда"))
            card.addView(Ui.button(this, "Открыть страницу приложения") {
                runCatching { startActivity(Launcher.appSettings(this)) }
            })
            card.addView(Ui.button(this, "Поверх других приложений") {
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
            toast("все приложения уже в списке")
            return
        }
        val picked = BooleanArray(available.size)
        AlertDialog.Builder(this)
            .setTitle("Приложения")
            .setMultiChoiceItems(available.map { it.label }.toTypedArray(), picked) { _, index, value ->
                picked[index] = value
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Добавить") { _, _ ->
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
                    toast("нужно число секунд, например 2")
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
            if (!active) add("Сделать активным")
            add("Переименовать")
            add("Изменить ссылку")
            if (server.protocol == Server.MIERU) add("Скопировать ссылку mieru")
            if (server.protocol == Server.NAIVE) add("Скопировать ссылку naive")
            add("Забыть")
        }
        AlertDialog.Builder(this)
            .setTitle(server.title())
            .setItems(labels.toTypedArray()) { _, index ->
                when (labels[index]) {
                    "Сделать активным" -> {
                        store.select(server)
                        render()
                    }
                    "Переименовать" -> edit("Имя сервера", server.title()) { value ->
                        if (value.isBlank()) {
                            toast("имя не может быть пустым")
                        } else {
                            store.replace(server, server.renamed(value))
                            render()
                        }
                    }
                    "Изменить ссылку" -> LinkEditor.show(this, store, server, onSaved = { render() })
                    "Скопировать ссылку mieru" -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("mieru", server.mierusLink()))
                        toast("ссылка скопирована")
                    }
                    "Скопировать ссылку naive" -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("naive", server.naiveLink()))
                        toast("ссылка скопирована")
                    }
                    else -> forget(server)
                }
            }
            .show()
    }

    /** Deleting a configuration is not undoable, so it asks first, with its name. */
    private fun forget(server: Server) {
        AlertDialog.Builder(this)
            .setTitle("Удалить конфигурацию?")
            .setMessage("Вы уверены, что хотите удалить «${server.title()}»?")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Удалить") { _, _ ->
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
        if (lines.isEmpty()) return "пока пусто"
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
                clipboard.setPrimaryClip(ClipData.newPlainText("журнал", this.text.toString()))
                toast("журнал скопирован")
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
        root.addView(scroller)
        root.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
        )
        // start at the end: the last lines are the ones that matter
        scroller.post { scroller.fullScroll(View.FOCUS_DOWN) }
    }

    /** Links and subscriptions both arrive from the clipboard; this is where they are taken in. */
    private fun addServers() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            toast("в буфере пусто")
            return
        }
        val direct = ru.uvw.byecensor.logic.Server.parseAll(text)
        if (direct.isNotEmpty()) {
            val added = store.add(direct)
            toast(if (added == 0) "такие ссылки уже есть" else "добавлено: $added")
            render()
            return
        }
        // a mieru profile is JSON, not a link: the second engine comes in through this door
        val imported = ru.uvw.byecensor.logic.Server.parseJson(text)
        if (imported.isNotEmpty()) {
            val added = store.add(imported)
            toast(if (added == 0) "такой профиль уже есть" else "добавлено профилей: $added")
            render()
            return
        }
        if (text.startsWith("http://") || text.startsWith("https://")) {
            store.subscription = text.trim()
            toast("тяну подписку…")
            Thread {
                runCatching { ru.uvw.byecensor.logic.Subscription.fetch(text.trim()) }
                    .onSuccess { servers ->
                        val added = store.add(servers)
                        runOnUiThread {
                            toast(if (added == 0) "новых серверов нет" else "добавлено: $added")
                            render()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread { toast("подписка: ${error.message}") }
                    }
            }.apply { isDaemon = true }.start()
            return
        }
        toast("в буфере не ссылка и не профиль: нужна vless://…, naive+https://…, JSON mieru или адрес подписки")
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
            contentDescription = "скопировать $name"
            isClickable = true
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#181818"))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(name, current))
                toast("скопировано: $name")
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
            .setPositiveButton("Сохранить") { _, _ -> done(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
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
        button.text = "перезапускаю ядро…"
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
                    complaint = "чат: ${chatAnswer.text}"
                    Thread.sleep(400)
                    continue
                }
                val mediaAnswer = Probe.whatsappPort(media, expectOwnCertificate = false, timeoutMs = 2000)
                if (!mediaAnswer.ok) {
                    complaint = "медиа: ${mediaAnswer.text}"
                    Thread.sleep(400)
                    continue
                }
                ready = true
                break
            }
            runOnUiThread {
                button.isEnabled = true
                button.alpha = 1f
                button.text = "Настроить WhatsApp автоматически"
                if (!ready) {
                    toast("прокси не поднялся — ${complaint ?: "двери не ответили за 25 секунд"}")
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
                    toast("WhatsApp не открылся — адрес и порты скопированы в буфер")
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
        button.text = "перезапускаю ядро…"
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
                button.text = "Настроить Telegram автоматически"
                if (!ready) {
                    toast("прокси не поднялся — ${complaint ?: "SOCKS не ответил за 25 секунд"}")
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
                    toast("Telegram не открылся — адрес, порт, логин и пароль скопированы в буфер")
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
            toast("сначала задайте адрес подписки")
            return
        }
        toast("проверяю подписку…")
        Thread {
            val result = Probe.subscription(url)
            runOnUiThread { toast(result.text) }
        }.apply { isDaemon = true }.start()
    }

    private fun loadSubscription() {
        val url = store.subscription
        if (url.isBlank()) {
            toast("сначала задайте адрес подписки")
            return
        }
        toast("тяну подписку…")
        Thread {
            val answer = runCatching { ru.uvw.byecensor.logic.Subscription.fetch(url) }
            runOnUiThread {
                answer.onSuccess { servers ->
                    val added = store.add(servers)
                    toast(if (added == 0) "новых серверов нет" else "добавлено: $added")
                }.onFailure { toast("подписка: ${it.message}") }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun toast(text: String) =
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
