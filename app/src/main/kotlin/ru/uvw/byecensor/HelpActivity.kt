package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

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
                text = tr("Помощь")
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
                text = tr("Важно")
                textSize = 16f
                setTextColor(Color.parseColor("#e08a80"))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@HelpActivity).apply {
                text = tr("Приложения, настроенные на этот прокси, без запущенного Bye, Censor! работать ") +
                    tr("не будут: они стучатся в 127.0.0.1:{}, а слушать там некому.\n\n", port) +
                    tr("Если приложение пишет «нет сети» — откройте Bye, Censor!. Прокси поднимается сам, ") +
                    tr("как только приложение открыто.\n\n") +
                    tr("С включённым режимом vpn настраивать ничего не нужно: через сервер идёт весь ") +
                    tr("телефон, и приложения без своих настроек прокси тоже. Но система видит VPN, а ") +
                    tr("банки и госуслуги такие соединения не любят — см. раздел «Режим vpn».")
                textSize = 14f
                setTextColor(Color.parseColor("#d8c9c7"))
                setPadding(0, dp(8), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, tr("Протоколы"), tr("Что можно использовать")); root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = tr("Протоколы через сервер или туннель: VLESS, VMess, Trojan, Shadowsocks ") +
                    tr("(включая 2022), mieru, NaiveProxy, Hysteria2, TUIC и AmneziaWG. ") +
                    tr("Для всех них трафик выходит с адреса сервера.\n\n") +
                    tr("Отдельно есть ByeDPI — локальный обход DPI без сервера и без смены IP ") +
                    tr("(включается в «Настройках» → «Серверы»; там же подбор параметров).")
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, tr("Приложения"), tr("Куда вписать адрес прокси. Хост, порт, логин и пароль — в «Настройках» → «Параметры подключения»"))

        article(
            root, "Telegram",
            tr("\n            Проще всего кнопкой: «Настройки» → «Параметры подключения» → «Настроить Telegram\n            автоматически». Ядро перезапустится, откроется Telegram с уже вписанными адресом,\n            портом, логином и паролем — останется включить «Использовать прокси».\n\n            Руками: Настройки → «Данные и память» → вниз «Настройка прокси» → «Добавить прокси» →\n            SOCKS5, сервер 127.0.0.1, порт {}, логин и пароль — из «Параметров подключения».\n            ", port).trimIndent(),
        )

        article(
            root, "Firefox",
            tr("\n            Проще всего расширением: «Proxy Toggle» из дополнений Firefox. Оно работает с SOCKS5\n            с логином и паролем, и режим поднимается одним переключателем.\n\n            Установка: меню → Дополнения → Proxy Toggle → Добавить. Потом откройте расширение,\n            выберите SOCKS5, сервер 127.0.0.1, порт {}, логин и пароль — из «Параметров\n            подключения» Bye, Censor!.\n\n            Ещё вариант — FoxyProxy Standard: тоже работает и тоже умеет пароль, но вёрстка у него\n            десктопная и на телефоне неудобная.\n\n            Без расширений — через about:config (только Beta и Nightly): network.proxy.type = 1,\n            network.proxy.socks = 127.0.0.1, network.proxy.socks_port = {},\n            network.proxy.socks_version = 5, network.proxy.socks_remote_dns = true.\n            Логин и пароль Firefox при этом спросить не сможет, так что без расширения наш\n            SOCKS с паролем не заработает.\n            ", port, port).trimIndent(),
        )

        article(
            root, "Chrome",
            tr("\n            Сам Chrome для Android расширений не умеет и своих настроек прокси не имеет: он берёт\n            системные, а системный прокси на Android — только HTTP, без SOCKS. Так что обычный\n            Chrome пойдёт мимо прокси.\n\n            В режиме vpn это перестаёт быть проблемой: браузер ничего не настраивает, трафик идёт\n            через туннель. Цена — системный значок VPN, см. «Режим vpn».\n\n            Если браузер через прокси нужен — есть Chromium-браузеры, которые ставят расширения\n            из Chrome Web Store: Lemur Browser и Mises Browser. В них ставится Proxy SwitchyOmega\n            (или его новая версия ZeroOmega), а он умеет SOCKS5 с логином и паролем.\n\n            Это не проверено на этом телефоне — если попробуете, скажите, что вышло.\n            ").trimIndent(),
        )

        article(
            root, "YouTube",
            tr("\n            Тоже не выйдет, и по той же причине: у приложения нет своих настроек прокси,\n            оно ходит как системное.\n\n            Через прокси YouTube пойдёт только если смотреть его в браузере, который умеет\n            SOCKS, — но см. выше: Chrome не умеет. Приложение YouTube выйдет через сервер только\n            в режиме vpn, где настройки не нужны вовсе.\n            ").trimIndent(),
        )

        article(
            root, "WhatsApp",
            tr("\n            Выйдет: у WhatsApp есть своя настройка прокси, и приложение умеет ей ответить.\n            Порты задаются в «Настройках» → «Параметры подключения»: «Порт WhatsApp (чат)» и\n            «Порт WhatsApp (медиа)», 0 — выключить. На порту чата приложение отвечает как сервер\n            WhatsApp (TLS с самоподписанным сертификатом — такой клиент принимает), на порту\n            медиа — обычный TCP.\n\n            Проще всего кнопкой: задайте оба порта — в настройках появится «Настроить WhatsApp\n            автоматически». Ядро перезапустится, откроется WhatsApp со ссылкой wa.me/proxy, где\n            адрес и порты уже вписаны, — останется нажать «Готово».\n\n            Руками: WhatsApp → Настройки → Данные и хранилище → Прокси → Настроить прокси,\n            сервер 127.0.0.1, порт чата и порт медиа — из настроек.\n\n            Звонки через прокси не работают: это ограничение WhatsApp, а не приложения.\n            ").trimIndent(),
        )

        section(root, tr("Режим vpn"), tr("Весь телефон через сервер — и системный значок VPN"))
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = tr("\n                Переключатель «режим vpn» — это предпочтение, а не кнопка. Он говорит: когда\n                большая кнопка включена, нести весь телефон, а не только приложения, настроенные\n                на прокси. Поэтому:\n\n                · большая кнопка выключена — прокси поднят и идёт напрямую, vpn выключен, даже\n                  если переключатель включён (он при этом остаётся включённым);\n                · большая кнопка включена и переключатель включён — трафик идёт через сервер и\n                  vpn поднят: приложениям не нужны никакие настройки прокси.\n\n                Цена: система показывает VPN, и приложения, которые с VPN отказываются работать\n                (банки, госуслуги, иногда доставки), откажутся и здесь. Это не поломка, а сам\n                режим. Кому нужны такие приложения — держите vpn выключенным и направляйте в\n                прокси то, что умеет.\n\n                Что видно, когда всё получилось: в статусе «Соединено · vpn», в шторке — значок\n                VPN, а приложения без настроек прокси начинают работать. Если написано\n                «· vpn не поднят» — интерфейс не удержался: либо система не дала разрешение на\n                VPN, либо ядро не удержало его после перезапуска. Причина — в журнале, там же\n                строка «tun: …» говорит, на чём именно споткнулись.\n                ").trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, tr("Профиль mieru"), tr("Второй движок, для тех же кнопок"))
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = tr("\n                Кроме ссылок vless://, vmess://, trojan:// и ss:// приложение принимает профиль\n                mieru — тот самый JSON, который выводит «mieru export config» (или его кусок: один\n                профиль). Скопируйте его в буфер и нажмите «+»: в списке появится строка\n                MIERU / TCP или MIERU / UDP.\n\n                Внутри mieru работает иначе, чем остальные: приложение поднимает своего клиента на\n                телефоне, а ядро несёт трафик в него. Для вас это значит, что списки доменов,\n                кнопка «напрямую», двери WhatsApp и счётчик трафика работают точно так же, и\n                mieru можно включить как в обычном режиме, так и в режиме vpn.\n\n                Профиль хранится целиком, со всеми полями mieru (мультиплексирование, handshake,\n                traffic pattern), — в «Изменить ссылку» вы увидите тот же JSON.\n                ").trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, "NaiveProxy", tr("Третий движок, тоже локальным клиентом"))
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = tr("\n                Ссылка для naive — без своего формата у него нет: клиенты договорились писать\n                naive+https://логин:пароль@сервер:порт#имя (naive+quic:// для QUIC; голый\n                naive:// тоже принимается и значит https).\n\n                Внутри то же устройство, что у mieru: приложение поднимает клиента на телефоне,\n                а ядро несёт трафик в его локальный SOCKS. Списки доменов, «напрямую», двери\n                WhatsApp и счётчик трафика работают как обычно.\n\n                Параметры sni, cert и extra-headers из ссылок NekoBox на этом экране не\n                поддерживаются: имя из адреса и есть SNI.\n                ").trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, tr("Журнал"), tr("Что смотреть, когда «не работает»"))
        root.addView(Ui.card(this).apply {
            addView(TextView(this@HelpActivity).apply {
                text = tr("\n                Журнал — это то, что говорят ядро xray, клиент mieru и само приложение, в одном\n                списке. Ошибки в нём красные, предупреждения жёлтые, обычный трафик серый.\n\n                Читать: «Настройки» → «Журнал ядра». Долгое нажатие на текст копирует его целиком\n                в буфер — это самый простой способ показать журнал кому-то ещё, когда сеть не\n                работает и отправить файл нечем.\n\n                Прочитать журнал с этого телефона можно и по сети, не трогая экран: в «Параметрах\n                подключения» есть раздел «Доступ к журналу» — там порт (0 закрывает дверь) и\n                токен. Дверь живёт на 127.0.0.1, то есть доступна только с самого телефона, и\n                только пока работает прокси: http://127.0.0.1:<порт>/journal?token=<токен>.\n\n                С чего начинать, если приложение не подключается: сначала журнал, потом всё\n                остальное. Строки «Reading config» и «Xray … started» означают, что ядро поднялось;\n                «failed», «FATAL», «ошибка:» — что именно не получилось. Пустой журнал при\n                неработающем прокси тоже ответ: значит служба не запускалась.\n                ").trimIndent()
                textSize = 14f
                setTextColor(Color.parseColor("#c9c9c9"))
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        section(root, tr("Как это работает"), tr("Коротко"))
        root.addView(Ui.card(this).apply {
            addView(Ui.line(this@HelpActivity,
                tr("На телефоне поднят локальный SOCKS-прокси на 127.0.0.1:{} с логином и паролем. ", port) +
                    tr("Пока режим vpn выключен, это не VPN: приложения, которые ругаются на ") +
                    tr("включённый VPN, его не видят. С включённым vpn всё наоборот — система ") +
                    tr("показывает VPN, см. раздел «Режим vpn». ") +
                    tr("Кнопка на главном экране выбирает, идти ли трафику через сервер или напрямую — ") +
                    tr("сам прокси при этом работает всегда.\n\n") +
                    tr("Над кнопкой, справа — одна кнопка тестов: сервер, прокси и скорость в её меню. ") +
                    tr("Слева — переключатель vpn, который добавляет к этому целый телефон.")))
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
