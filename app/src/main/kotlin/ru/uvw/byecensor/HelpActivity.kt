package ru.uvw.byecensor

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * How to point an app at this proxy, per app — and what changes when the tun switch is on.
 *
 * A proxy nobody can configure is a proxy nobody uses, and every app hides its proxy settings
 * somewhere else. The screen is a list of what is known — and what is not: Chrome and YouTube take
 * no proxy of their own, and saying "turn it on there" would be a lie that costs an hour. The tun
 * mode is the answer to exactly that gap, and it has a price of its own, so it is spelled out
 * rather than sold.
 */
class HelpActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // the port is a setting, not a constant: the help must say what this phone actually uses
        val port = ru.uvw.byecensor.store.Store(this).port
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b0b0b"))
            setPadding(0, dp(24), 0, dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0b0b0b"))
            addView(root)
        })

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(20), dp(8), dp(20), dp(14))
            setOnClickListener { finish() }
            addView(TextView(this@HelpActivity).apply {
                text = "←"
                textSize = 22f
                setTextColor(Color.parseColor("#d0d0d0"))
                setPadding(0, 0, dp(14), 0)
            })
            addView(TextView(this@HelpActivity).apply {
                text = "Помощь"
                textSize = 20f
                setTextColor(Color.WHITE)
            })
        })

        // первое, на что натыкаются: приложение настроено, Bye, Censor! не запущен, и в приложении
        // «нет сети» — выглядит как поломка, а это просто выключенный прокси
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#2a1614"))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(dp(12), 0, dp(12), dp(10)) }
            addView(TextView(this@HelpActivity).apply {
                text = "Важно"
                textSize = 16f
                setTextColor(Color.parseColor("#e08a80"))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@HelpActivity).apply {
                text = "Приложения, настроенные на этот прокси, без запущенного Bye, Censor! работать " +
                    "не будут: они стучатся в 127.0.0.1:$port, а слушать там некому.\n\n" +
                    "Если приложение пишет «нет сети» — откройте Bye, Censor!. Прокси поднимается сам, " +
                    "как только приложение открыто.\n\n" +
                    "С включённым режимом vpn настраивать ничего не нужно: через сервер идёт весь " +
                    "телефон, и приложения без своих настроек прокси тоже. Но система видит VPN, а " +
                    "банки и госуслуги такие соединения не любят — см. раздел «Режим vpn»."
                textSize = 14f
                setTextColor(Color.parseColor("#d8c9c7"))
                setPadding(0, dp(8), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "Приложения", "Куда вписать адрес прокси. Хост, порт, логин и пароль — в «Настройках» → «Параметры подключения»")

        article(
            root, "Telegram",
            """
            Проще всего кнопкой: «Настройки» → «Параметры подключения» → «Настроить Telegram
            автоматически». Ядро перезапустится, откроется Telegram с уже вписанными адресом,
            портом, логином и паролем — останется включить «Использовать прокси».

            Руками: Настройки → «Данные и память» → вниз «Настройка прокси» → «Добавить прокси» →
            SOCKS5, сервер 127.0.0.1, порт $port, логин и пароль — из «Параметров подключения».
            """.trimIndent(),
        )

        article(
            root, "Firefox",
            """
            Проще всего расширением: «Proxy Toggle» из дополнений Firefox. Оно работает с SOCKS5
            с логином и паролем, и режим поднимается одним переключателем.

            Установка: меню → Дополнения → Proxy Toggle → Добавить. Потом откройте расширение,
            выберите SOCKS5, сервер 127.0.0.1, порт $port, логин и пароль — из «Параметров
            подключения» Bye, Censor!.

            Ещё вариант — FoxyProxy Standard: тоже работает и тоже умеет пароль, но вёрстка у него
            десктопная и на телефоне неудобная.

            Без расширений — через about:config (только Beta и Nightly): network.proxy.type = 1,
            network.proxy.socks = 127.0.0.1, network.proxy.socks_port = $port,
            network.proxy.socks_version = 5, network.proxy.socks_remote_dns = true.
            Логин и пароль Firefox при этом спросить не сможет, так что без расширения наш
            SOCKS с паролем не заработает.
            """.trimIndent(),
        )

        article(
            root, "Chrome",
            """
            Сам Chrome для Android расширений не умеет и своих настроек прокси не имеет: он берёт
            системные, а системный прокси на Android — только HTTP, без SOCKS. Так что обычный
            Chrome пойдёт мимо прокси.

            В режиме vpn это перестаёт быть проблемой: браузер ничего не настраивает, трафик идёт
            через туннель. Цена — системный значок VPN, см. «Режим vpn».

            Если браузер через прокси нужен — есть Chromium-браузеры, которые ставят расширения
            из Chrome Web Store: Lemur Browser и Mises Browser. В них ставится Proxy SwitchyOmega
            (или его новая версия ZeroOmega), а он умеет SOCKS5 с логином и паролем.

            Это не проверено на этом телефоне — если попробуете, скажите, что вышло.
            """.trimIndent(),
        )

        article(
            root, "YouTube",
            """
            Тоже не выйдет, и по той же причине: у приложения нет своих настроек прокси,
            оно ходит как системное.

            Через прокси YouTube пойдёт только если смотреть его в браузере, который умеет
            SOCKS, — но см. выше: Chrome не умеет. Приложение YouTube выйдет через сервер только
            в режиме vpn, где настройки не нужны вовсе.
            """.trimIndent(),
        )

        article(
            root, "WhatsApp",
            """
            Выйдет: у WhatsApp есть своя настройка прокси, и приложение умеет ей ответить.
            Порты задаются в «Настройках» → «Параметры подключения»: «Порт WhatsApp (чат)» и
            «Порт WhatsApp (медиа)», 0 — выключить. На порту чата приложение отвечает как сервер
            WhatsApp (TLS с самоподписанным сертификатом — такой клиент принимает), на порту
            медиа — обычный TCP.

            Проще всего кнопкой: задайте оба порта — в настройках появится «Настроить WhatsApp
            автоматически». Ядро перезапустится, откроется WhatsApp со ссылкой wa.me/proxy, где
            адрес и порты уже вписаны, — останется нажать «Готово».

            Руками: WhatsApp → Настройки → Данные и хранилище → Прокси → Настроить прокси,
            сервер 127.0.0.1, порт чата и порт медиа — из настроек.

            Звонки через прокси не работают: это ограничение WhatsApp, а не приложения.
            """.trimIndent(),
        )

        section(root, "Режим vpn", "Весь телефон через сервер — и системный значок VPN")
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = """
                Переключатель «режим vpn» — это предпочтение, а не кнопка. Он говорит: когда
                большая кнопка включена, нести весь телефон, а не только приложения, настроенные
                на прокси. Поэтому:

                · большая кнопка выключена — прокси поднят и идёт напрямую, vpn выключен, даже
                  если переключатель включён (он при этом остаётся включённым);
                · большая кнопка включена и переключатель включён — трафик идёт через сервер и
                  vpn поднят: приложениям не нужны никакие настройки прокси.

                Цена: система показывает VPN, и приложения, которые с VPN отказываются работать
                (банки, госуслуги, иногда доставки), откажутся и здесь. Это не поломка, а сам
                режим. Кому нужны такие приложения — держите vpn выключенным и направляйте в
                прокси то, что умеет.

                Что видно, когда всё получилось: в статусе «Соединено · vpn», в шторке — значок
                VPN, а приложения без настроек прокси начинают работать. Если написано
                «· vpn не поднят» — интерфейс не удержался: либо система не дала разрешение на
                VPN, либо ядро не удержало его после перезапуска. Причина — в журнале, там же
                строка «tun: …» говорит, на чём именно споткнулись.
                """.trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "Профиль mieru", "Второй движок, для тех же кнопок")
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = """
                Кроме ссылок vless://, vmess://, trojan:// и ss:// приложение принимает профиль
                mieru — тот самый JSON, который выводит «mieru export config» (или его кусок: один
                профиль). Скопируйте его в буфер и нажмите «+»: в списке появится строка
                MIERU / TCP или MIERU / UDP.

                Внутри mieru работает иначе, чем остальные: приложение поднимает своего клиента на
                телефоне, а ядро несёт трафик в него. Для вас это значит, что списки доменов,
                кнопка «напрямую», двери WhatsApp и счётчик трафика работают точно так же, и
                mieru можно включить как в обычном режиме, так и в режиме vpn.

                Профиль хранится целиком, со всеми полями mieru (мультиплексирование, handshake,
                traffic pattern), — в «Изменить ссылку» вы увидите тот же JSON.
                """.trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "NaiveProxy", "Третий движок, тоже локальным клиентом")
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = """
                Ссылка для naive — без своего формата у него нет: клиенты договорились писать
                naive+https://логин:пароль@сервер:порт#имя (naive+quic:// для QUIC; голый
                naive:// тоже принимается и значит https).

                Внутри то же устройство, что у mieru: приложение поднимает клиента на телефоне,
                а ядро несёт трафик в его локальный SOCKS. Списки доменов, «напрямую», двери
                WhatsApp и счётчик трафика работают как обычно.

                Параметры sni, cert и extra-headers из ссылок NekoBox на этом экране не
                поддерживаются: имя из адреса и есть SNI.
                """.trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "Журнал", "Что смотреть, когда «не работает»")
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = """
                Журнал — это то, что говорят ядро xray, клиент mieru и само приложение, в одном
                списке. Ошибки в нём красные, предупреждения жёлтые, обычный трафик серый.

                Читать: «Настройки» → «Журнал ядра». Долгое нажатие на текст копирует его целиком
                в буфер — это самый простой способ показать журнал кому-то ещё, когда сеть не
                работает и отправить файл нечем.

                Прочитать журнал с этого телефона можно и по сети, не трогая экран: в «Параметрах
                подключения» есть раздел «Доступ к журналу» — там порт (0 закрывает дверь) и
                токен. Дверь живёт на 127.0.0.1, то есть доступна только с самого телефона, и
                только пока работает прокси: http://127.0.0.1:<порт>/journal?token=<токен>.

                С чего начинать, если приложение не подключается: сначала журнал, потом всё
                остальное. Строки «Reading config» и «Xray … started» означают, что ядро поднялось;
                «failed», «FATAL», «ошибка:» — что именно не получилось. Пустой журнал при
                неработающем прокси тоже ответ: значит служба не запускалась.
                """.trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "Как это работает", "Коротко")
        root.addView(Ui.card(this).apply {
            addView(Ui.line(this@HelpActivity,
                "На телефоне поднят локальный SOCKS-прокси на 127.0.0.1:$port с логином и паролем. " +
                    "Пока режим vpn выключен, это не VPN: приложения, которые ругаются на " +
                    "включённый VPN, его не видят. С включённым vpn всё наоборот — система " +
                    "показывает VPN, см. раздел «Режим vpn». " +
                    "Кнопка на главном экране выбирает, идти ли трафику через сервер или напрямую — " +
                    "сам прокси при этом работает всегда.\n\n" +
                    "Над кнопкой, справа — одна кнопка тестов: сервер, прокси и скорость в её меню. " +
                    "Слева — переключатель vpn, который добавляет к этому целый телефон."))
        })
    }

    private fun section(root: LinearLayout, title: String, subtitle: String) {
        root.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(dp(24), dp(18), dp(24), dp(2))
        })
        root.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            setTextColor(Color.parseColor("#8b8b8b"))
            setPadding(dp(24), 0, dp(24), dp(8))
        })
    }

    private fun article(root: LinearLayout, title: String, body: String) {
        root.addView(Ui.card(this).apply {
            addView(Ui.title(this@HelpActivity, title))
            addView(TextView(this@HelpActivity).apply {
                text = body
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
