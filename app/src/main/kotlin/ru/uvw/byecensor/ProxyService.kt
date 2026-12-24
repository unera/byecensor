package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.PowerManager
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject
import ru.uvw.byecensor.logic.Config
import ru.uvw.byecensor.logic.Geo
import ru.uvw.byecensor.logic.Mieru
import ru.uvw.byecensor.logic.Probe
import ru.uvw.byecensor.logic.Server
import ru.uvw.byecensor.logic.AmneziaWg
import ru.uvw.byecensor.logic.Byedpi
import ru.uvw.byecensor.logic.SingBox
import ru.uvw.byecensor.logic.Traffic
import ru.uvw.byecensor.logic.UpdateScheduler
import ru.uvw.byecensor.store.Store
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Holds the kernel process.
 *
 * Not a VpnService by default: the kernel listens on loopback as a SOCKS proxy with a password, and
 * the apps that want it are pointed at it. That is why this app normally never shows up as a VPN,
 * and why the apps that refuse to run "with a VPN on" have nothing to refuse. The tun mode is the
 * exception, and it is a separate service on purpose (see TunService).
 *
 * The kernel binary ships as `libxray.so` in the APK's native libraries: since Android 10 an app
 * may not execute a file from its own data directory, and the native library directory is the one
 * place it may.
 *
 * A mieru profile adds a second process next to the kernel — `libmieru.so`, packaged and started
 * the same way. It speaks a protocol xray has no outbound for, so it opens a SOCKS door on loopback
 * and xray's own uplink is pointed at it: routing, domain lists and the traffic counters stay
 * exactly where they were.
 */
class ProxyService : Service() {
    @Volatile private var kernel: FdClear.Spawned? = null
    /** The mieru client, while a mieru profile is the chosen uplink. */
    private var mieru: Process? = null
    /** The naive client, while a naive server is the chosen uplink. */
    private var naive: Process? = null
    /** The sing-box client, while a Hysteria2 or TUIC server is the chosen uplink. */
    private var singBox: Process? = null
    /** The awgsocks client, while an AmneziaWG server is the chosen uplink. */
    private var awg: Process? = null
    /** The byedpi client, while ByeDPI is the chosen uplink (a local DPI-bypass proxy). */
    private var byedpi: Process? = null
    /**
     * Kept while the kernel runs.
     *
     * A foreground service keeps the process out of the freezer in theory; on phones that add
     * their own battery rules (Nothing OS among them) it is not enough, and the socket keeps
     * accepting connections that nobody serves — an app sees "connected, then no network". A
     * partial wake lock is the one thing those rules respect.
     */
    private var wakeLock: PowerManager.WakeLock? = null
    private var reader: Thread? = null
    /** Set while we are deliberately replacing the kernel, so its exit is not reported as a crash. */
    @Volatile private var replacing = false
    /** When the kernel was last rebuilt, so a burst of requests collapses into one. */
    /**
     * The last rebuild someone asked for, waiting its turn.
     *
     * Rebuilds are serialised, and a request that arrived during one used to be dropped for good —
     * which is why "добавил профиль, вышел с экрана" sometimes left the old one running with
     * nothing to show for it. Now the request is remembered and the worker does one more pass.
     */
    @Volatile private var pendingRebuild = false
    /**
     * One rebuild at a time.
     *
     * Restarts are asked for from four places at once — the tun switch, the network callback, the
     * health watchdog and the screen — and they run on different threads. Interleaved, they killed
     * each other's children: the second start's `stopMieru()` shot the client the first start had
     * just brought up, and the uplink stayed dead while the kernel looked alive. The lock is
     * reentrant, so `replaceKernel` can still call `stopKernel` and `launchKernel` inside it.
     */
    private val restartLock = Any()
    /**
     * Kernel work runs here, and never on the main thread.
     *
     * Starting the mieru client waits for its port, stopping the kernel waits for its process, and
     * both used to happen in `onStartCommand` — that is, on the thread the screen draws with. A
     * tap on a profile then froze the app for seconds and Android showed "приложение не отвечает".
     */
    private val rebuilds = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "kernel-rebuild").apply { isDaemon = true }
    }
    /** Timers for the probe chain; one thread is plenty for three probes. */
    private val scheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "probe-chain").apply { isDaemon = true }
    }
    /** Bumped on every network event: a probe that sees a stale token does nothing. */
    private val chain = java.util.concurrent.atomic.AtomicInteger(0)
    private var chainStart = 0L
    /** The user-facing ports, held open across kernel restarts. */
    private val frontPorts = mutableListOf<FrontPort>()
    /** Reads the kernel's traffic counters while it runs. */
    private var trafficThread: Thread? = null
    /** Keeps the tun interface alive from the service, not from the screen. */
    private var keepAliveThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A reload is one command, not "stop" followed by "start": two commands race, and the
        // start can land in the instance that is already dying — which is exactly what made the
        // tile report "ядро остановилось" and stay down.
        when (intent?.action) {
            ACTION_STOP -> {
                rebuilds.execute {
                    stopKernel(replacing = false)
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                startForeground(NOTIFICATION_ID, notification(tr("Перечитываю настройки…")))
                val reason = intent.getStringExtra(EXTRA_REASON) ?: tr("без причины")
                State.event(tr("перезапуск: {}", reason))
                requestRebuild()
                return START_STICKY
            }
        }
        if (kernel != null) return START_STICKY
        State.event(tr("запуск службы"))
        startForeground(NOTIFICATION_ID, notification(tr("Запускаю ядро…")))
        rebuilds.execute { startEverything() }
        return START_STICKY
    }

    /**
     * Front ports, wake lock, watchdogs and the kernel itself — a start from nothing.
     *
     * The lock is here and not at the call sites: every path that can bring the kernel up goes
     * through these two functions, and a rebuild that overlaps another is what left the mieru
     * client killed by the next restart's `stopMieru()`.
     */
    private fun startEverything(): Boolean = synchronized(restartLock) { startEverythingLocked() }

    /**
     * One rebuild at a time, and never a forgotten one.
     *
     * Reload is also how a stopped service gets asked to come up: with no kernel there is nothing
     * to replace, and a "replace" alone would never bind the front ports — so a bare start is the
     * right move there.
     */
    private fun requestRebuild() {
        pendingRebuild = true
        rebuilds.execute {
            while (pendingRebuild) {
                pendingRebuild = false
                runCatching {
                    if (kernel == null) startEverything() else replaceKernel()
                }
            }
        }
    }

    private fun startEverythingLocked(): Boolean {
        // Two start requests can arrive before the first kernel is up (a fast toggle, a service
        // restart after upgrade, the tile): the second start must not launch a second kernel with
        // its own fresh local-door credentials — the first xray would then talk to the second
        // sing-box with the wrong password ("socks5: authentication failed", "connection closed").
        if (kernel != null) return true
        // A cold start is the one moment the apps on the autostart list are meant to be opened:
        // armed here and fired when the kernel answers (see AppLaunch), so that a rebuild never
        // pulls the person out of what they are doing.
        AppLaunch.arm(this)
        // An app that was excluded from a VPN keeps the network binding that exclusion made, and
        // that binding can outlive the interface it was made for — after which the process has a
        // network without DNS: x.uvw.ru resolves from every other app and not from this one, and a
        // child process started from here inherits the same hole. Asking for the default network
        // again is free when the binding is already right, and repairs it when it is not.
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
        }
        // A tun left over from a killed instance is invisible to this process (we are excluded from
        // our own VPN, so the system does not show it to us) and would keep the whole phone
        // tunneled with the switch off. One direct question at startup, and only when the mode says
        // there should be no tunnel at all — never on a timer.
        if (!Store(this).tunMode) runCatching { TunService.verifyGone(this) }
        // a kernel left over from a killed app instance still holds the ports, and the new one
        // then binds nothing while the old one serves a config nobody remembers. This is the one
        // moment when a stray can be told apart from a restart in flight.
        killStrayKernels()
        startFrontPorts()
        runCatching { UpdateScheduler.ensure(this) }
        val started = runCatching { launchKernel() }
        started.onSuccess {
            holdWakeLock()
            watchNetwork()
            watchHealth()
            watchTraffic()
            watchKeepAlive()
            watchGeo()
            runCatching { JournalServer.start(this, Store(this).journalPort) }
        }
        started.onFailure { fail(it.message ?: tr("ядро не запустилось")) }
        return started.isSuccess
    }

    /** Replace a running kernel with one built from the current settings. */
    private fun replaceKernel() = synchronized(restartLock) { replaceKernelLocked() }

    private fun replaceKernelLocked() {
        stopKernel(replacing = true)
        // a service that was restarted by ACTION_RELOAD has no front ports yet, and without them
        // the new kernel is unreachable even though it is running
        startFrontPorts()
        val started = runCatching { launchKernel() }
        started.onSuccess { holdWakeLock() }
        started.onFailure { fail(it.message ?: tr("ядро не запустилось")) }
    }


    /**
     * Two watchdogs, for two different failures this setup actually has.
     *
     * The first follows the network: a phone that moves between Wi-Fi and mobile data keeps the
     * old tunnel open on a path that no longer exists, and every app then sees "connected, no
     * internet" until someone toggles the switch by hand. A kernel restart on change is cheap.
     *
     * The second is a heartbeat through the tunnel itself: the local socket can stay open while
     * the far side is dead, and nothing on this phone notices. Two failures in a row is enough
     * to mean "restart", because a single one is usually just a slow moment.
     */
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    /** Whether the watchdog cycle is running; it lives on the scheduler, not on a thread of its own. */
    private val healthStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The geo files watcher runs once per service start; the download is one at a time. */
    private val geoStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val geoBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Bumped when a verification is cancelled by a success; stale probes then do nothing. */
    private val healthToken = java.util.concurrent.atomic.AtomicInteger(0)
    /** When the kernel was last restarted because the network changed. */
    private var lastNetworkRestart = 0L
    /** The transport the kernel was built for; -1 until the first callback. */
    private var networkTransport = -1
    /** When the default network went away; a new one after that is a real change. */
    private var networkLostAt = 0L
    /** Contents of the last link-properties change we reacted to. */
    private var linkSignature = ""
    private var linkChangedAt = 0L

    private fun watchNetwork() {
        if (networkCallback != null) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                if (kernel == null) return
                // Our own tun interface arrives as a VPN network. Reacting to it restarted the
                // kernel the moment the tunnel came up, and the tunnel came up again — a loop the
                // journal showed as "сеть сменилась" right after "интерфейс поднят".
                val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                // an unknown network is not a reason to rebuild the kernel, and a VPN network is
                // our own tunnel arriving: neither carries traffic that needs a new config
                if (capabilities == null) return
                if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return
                // a handover between Wi-Fi and mobile data can report two changes in a row; one
                // restart is enough for both
                if (System.currentTimeMillis() - lastNetworkRestart < 3_000) return
                // A fresh kernel does not need a restart for a network it was started on: Android
                // reports the current network as "available" the moment a callback is registered,
                // and that used to rebuild the kernel once right after every start — a restart
                // nobody asked for, which looked exactly like a bug.
                if (System.currentTimeMillis() - State.startedAt < 10_000) {
                    State.log(tr("сеть доступна, но ядро только запущено — перезапуск не нужен"))
                    return
                }
                // The default network is announced again and again on a flapping mobile link —
                // each announcement used to rebuild the kernel, and the app's "время подключения"
                // never got past a few minutes. A rebuild is only right when the *kind* of link
                // changed, or when the old one actually went away: the same transport, still
                // there, carries the traffic a fresh kernel would carry.
                val transport = transportOf(capabilities)
                val lost = System.currentTimeMillis() - networkLostAt < 30_000
                if (transport == networkTransport && !lost) {
                    State.log(tr("сеть доступна, вид связи не менялся — перезапуск не нужен"))
                    return
                }
                networkTransport = transport
                lastNetworkRestart = System.currentTimeMillis()
                // Not a restart on the spot: a network event is a reason to *check*, because most
                // of them (a new cell, a repeated announcement) leave the tunnel working. The chain
                // probes through the proxy three times and rebuilds only if all three fail.
                networkEvent(tr("сменился вид связи ({})", nameOf(transport)))
            }

            override fun onLost(network: android.net.Network) {
                val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                if (capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true) return
                networkLostAt = System.currentTimeMillis()
                networkEvent(tr("сеть пропала"))
            }

            override fun onLinkPropertiesChanged(
                network: android.net.Network,
                linkProperties: android.net.LinkProperties,
            ) {
                // address or DNS change: the phone moved to another network that looks like the
                // same kind of link, which a transport comparison alone would miss
                val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
                if (capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true) return
                // On mobile data this callback fires for every small thing — a new IPv6 prefix, a
                // touched MTU — a hundred times an hour. Only a change of the actual addresses or
                // resolvers is worth a probe, and even then not more than once a minute.
                val signature = "${linkProperties.interfaceName}|${linkProperties.linkAddresses}" +
                    "|${linkProperties.dnsServers}|${linkProperties.mtu}"
                if (signature == linkSignature) return
                if (System.currentTimeMillis() - linkChangedAt < 60_000) {
                    linkSignature = signature
                    return
                }
                linkSignature = signature
                linkChangedAt = System.currentTimeMillis()
                networkEvent(tr("сменились свойства канала ({})", linkProperties.interfaceName))
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
        networkCallback = callback
    }

    private fun nameOf(transport: Int): String = when (transport) {
        1 -> "Wi-Fi"
        2 -> tr("мобильная")
        3 -> "Ethernet"
        4 -> "Bluetooth"
        else -> tr("другая")
    }

    /**
     * Verify, do not assume.
     *
     * A probe is cheap (a SOCKS request through the tunnel); a restart is expensive — it drops
     * every connection on the phone. So an event starts a chain: probes at 5, 10 and 15 seconds,
     * the first success ends it, and only three failures in a row are worth a rebuild. A new event
     * cancels the running chain and starts a fresh one.
     */
    private fun networkEvent(what: String) {
        State.event(tr("сеть: {}", what))
        if (kernel == null) return
        val token = chain.getAndIncrement()
        chainStart = System.currentTimeMillis()
        scheduleProbe(token, attempt = 0)
    }

    private fun scheduleProbe(token: Int, attempt: Int) {
        val delays = longArrayOf(5_000, 10_000, 15_000)
        if (attempt >= delays.size) {
            afterFailedChain(token)
            return
        }
        runCatching {
            scheduler.schedule({
                if (token != chain.get()) return@schedule
                if (kernel == null) return@schedule
                val store = Store(this)
                val answer = runCatching {
                    Probe.socks(store.port, store.user, store.password, timeoutMs = 3_000)
                }.getOrNull()
                if (answer?.ok == true) {
                    State.event(tr("сеть: проба прошла — туннель жив, ничего не трогаю"))
                    chain.getAndIncrement()
                } else {
                    State.event(tr("сеть: проба не прошла ({})", answer?.text ?: "нет ответа"))
                    scheduleProbe(token, attempt + 1)
                }
            }, delays[attempt], java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    private fun afterFailedChain(token: Int) {
        if (token != chain.get()) return
        chain.getAndIncrement()
        // The process keeps the network binding of the network it lost, and so do the children.
        // Leaving home Wi-Fi is exactly that case: the kernel restarts into a dead binding and
        // nothing works until the binding is dropped.
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
        }
        State.event(tr("сеть: три пробы подряд не прошли — сбрасываю привязку и пересобираю ядро"))
        rebuilds.execute { replaceKernel() }
        val confirm = chain.get()
        runCatching {
            scheduler.schedule({
                if (confirm != chain.get()) return@schedule
                val store = Store(this)
                val ok = runCatching {
                    Probe.socks(store.port, store.user, store.password, timeoutMs = 3_000)
                }.getOrNull()?.ok == true
                if (ok) {
                    State.event(tr("сеть: после пересборки туннель поднялся"))
                } else {
                    State.event(tr("сеть: после пересборки туннель молчит — жду следующего события"))
                }
            }, 5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    /** Wi-Fi, mobile data or a wire — enough to tell a real change from a repeated announcement. */
    private fun transportOf(capabilities: android.net.NetworkCapabilities): Int = when {
        capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> 1
        capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
        capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> 3
        capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH) -> 4
        else -> 0
    }

    /**
     * The backstop for a tunnel that died without any event at all.
     *
     * A single slow probe means nothing: through a long chain a request may take four seconds and
     * still succeed. So a failed probe starts a verification, not a restart — three more probes at
     * five, fifteen and twenty-five seconds, and only if all of them fail is the kernel rebuilt.
     * A successful probe anywhere in the window ends it.
     */
    private fun watchHealth() {
        if (!healthStarted.compareAndSet(false, true)) return
        scheduler.schedule({ healthCycle() }, IDLE_INTERVAL, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun healthCycle() {
        if (kernel == null) {
            healthStarted.set(false)
            return
        }
        if (probeThroughTunnel()) {
            scheduler.schedule({ healthCycle() }, IDLE_INTERVAL, java.util.concurrent.TimeUnit.SECONDS)
            return
        }
        val token = healthToken.incrementAndGet()
        val failures = java.util.concurrent.atomic.AtomicInteger(1)
        State.event(tr("ошибка: проба не прошла — проверяю ещё раз через 5, 15 и 25 секунд"))
        for (delay in VERIFY_DELAYS) {
            scheduler.schedule({
                if (token != healthToken.get() || kernel == null) return@schedule
                if (probeThroughTunnel()) {
                    // the tunnel answered after all: a slow moment, not a failure
                    healthToken.incrementAndGet()
                    State.event(tr("ошибка: проба прошла со второй попытки — туннель жив"))
                    return@schedule
                }
                failures.incrementAndGet()
            }, delay, java.util.concurrent.TimeUnit.SECONDS)
        }
        scheduler.schedule({
            if (token != healthToken.get() || kernel == null) return@schedule
            if (failures.get() < VERIFY_DELAYS.size + 1) return@schedule
            State.event(tr("ошибка: туннель не отвечает {} пробы подряд — пересобираю ядро", failures.get()))
            runCatching {
                getSystemService(ConnectivityManager::class.java)?.bindProcessToNetwork(null)
            }
            rebuilds.execute { replaceKernel() }
        }, VERIFY_TOTAL, java.util.concurrent.TimeUnit.SECONDS)
    }

    /**
     * One connection through the proxy, nothing more.
     *
     * The watchdog runs every half a minute; it does not need a page from ipify to know that the
     * tunnel carries packets, and a slow target would look exactly like a dead tunnel. A SOCKS
     * CONNECT that succeeds is the whole answer.
     */
    private fun probeThroughTunnel(): Boolean {
        val store = Store(this)
        return runCatching {
            Probe.ping(store.port, store.user, store.password, timeoutMs = PROBE_TIMEOUT_MS)
        }.getOrNull()?.ok == true
    }


    /**
     * Bind the ports the apps are pointed at, once per service lifetime.
     *
     * The kernel restarts often — on a network change, on a failed heartbeat, on a settings
     * change — and every restart used to close these ports for a moment. Now they stay open and
     * the kernel lives one step behind them.
     */
    private fun startFrontPorts() {
        val store = Store(this)
        val wanted = mutableListOf(store.port)
        if (store.httpPort > 0) wanted += store.httpPort
        for (port in wanted) {
            if (frontPorts.any { it.port() == port }) continue
            runCatching {
                FrontPort(port, FrontPort.kernelPort(port)).also {
                    it.start()
                    frontPorts += it
                }
            }.onFailure { State.log(tr("порт {} занять не удалось: {}", port, it.message)) }
        }
    }

    private fun stopFrontPorts() {
        frontPorts.forEach { it.stop() }
        frontPorts.clear()
    }

    /** Build the config from the store and start the kernel with it. */
    private fun launchKernel() {
        Probe.network = runCatching {
            getSystemService(ConnectivityManager::class.java)?.activeNetwork
        }.getOrNull()
        val store = Store(this)
        val server = store.selected()
        val viaServer = store.viaServer && server != null
        // The mieru profile is prepared once — fields fixed — because two things need the result:
        // the client (which resolves the name itself) and the routing rules that must keep the
        // server out of the tunnel that leads to it.
        val mieruProfile = if (viaServer && server != null && server.protocol == Server.MIERU) {
            runCatching { JSONObject(server.mieruProfile()) }.getOrNull()
        } else {
            null
        }
        val preparedMieru = mieruProfile?.let { profile ->
            Mieru.prepare(profile).also { prepared ->
                val (domains, literals) = Mieru.addresses(prepared)
                State.log(tr("mieru: профиль готов, домены={} адреса={}", domains, literals))
            }
        }
        // the local client comes up first: the kernel's outbound is pointed at the door it opens.
        // The door is password-protected with a fresh password per start: loopback TCP is open to
        // every app on the phone, and without it another app could use the client directly.
        val (doorUser, doorPass) = localDoorCredentials()
        var uplinkPort = when {
            preparedMieru != null -> startMieru(server!!, preparedMieru, doorUser, doorPass)
            viaServer && server != null && server.protocol == Server.NAIVE -> startNaive(server, doorUser, doorPass)
            viaServer && server != null &&
                (server.protocol == Server.HYSTERIA2 || server.protocol == Server.TUIC) ->
                startSingBox(server, doorUser, doorPass)
            viaServer && server != null && server.protocol == Server.AMNEZIAWG ->
                startAwg(server, doorUser, doorPass)
            viaServer && server != null && server.protocol == Server.BYEDPI ->
                startByedpi(doorUser, doorPass)
            else -> 0
        }
        // A client that did not open its door (usually because the name did not resolve in the
        // second the network was being rebuilt) leaves the kernel with a dead uplink and the person
        // with "connection closed". One automatic rebuild a moment later turns that into a working
        // tunnel instead of a manual toggle.
        if (uplinkPort < 0) {
            uplinkPort = -uplinkPort
            State.log(tr("аплинк не поднялся — пересоберу ядро через 3 секунды"))
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching { rebuilds.execute { replaceKernel() } }
            }, 3_000)
        }
        // the tun descriptor belongs to this process, and the kernel is started by our own C so it
        // can inherit it: Java's launcher hands a child nothing but stdio (measured)
        // a descriptor, not a preference: with a stale number the kernel reads a dead tun, and
        // without one it would be told to read a tun that is not there at all
        val tunFd = if (store.tunMode && TunService.State.fd >= 0) TunService.State.fd else -1
        // The mieru server must never travel through the tunnel that leads to it. Two sources on
        // purpose: the name comes from the profile as it was written, the literal address from the
        // prepared copy (a name that was put into ipAddress has moved to domainName by now).
        val ownDomains = (mieruProfile?.let { Mieru.addresses(it).first } ?: emptyList()) +
            localOwnAddress(server, viaServer).first
        val ownIps = (preparedMieru?.let { Mieru.addresses(it).second } ?: emptyList()) +
            localOwnAddress(server, viaServer).second
        val (certFile, keyFile) = waCertificate()
        // Geo categories the files actually contain: an unknown one would stop the kernel from
        // starting at all, so the rule is dropped and the journal says which one it was.
        val (directRoutes, proxyRoutes) = checkedRoutes(store)
        val config = Config.build(
            server, FrontPort.kernelPort(store.port), store.user, store.password,
            directRoutes, proxyRoutes, viaServer,
            if (store.httpPort > 0) FrontPort.kernelPort(store.httpPort) else 0,
            store.waChatPort, store.waMediaPort, certFile, keyFile, store.muxEnabled,
            Traffic.API_PORT, uplinkPort, tunFd >= 0, ownDomains, ownIps,
            doorUser, doorPass,
        )
        State.totalUp = store.trafficUp
        State.totalDown = store.trafficDown
        startKernel(config.toString(), tunFd)
    }

    /**
     * Start the mieru client and return the SOCKS port it serves on loopback.
     *
     * The client is a process, not a library: it ships as `libmieru.so` for the same reason the
     * kernel does, and it is happy to be a plain child of this service. Its configuration is the
     * profile the person pasted, with the two loopback ports replaced by ours — a profile that
     * came out of `mieru export config` carries doors of its own, and xray is pointed at this one.
     */
    /** A fresh username/password for the loopback SOCKS door of the local mieru/naive client. */
    private fun localDoorCredentials(): Pair<String, String> {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        val password = bytes.joinToString("") { "%02x".format(it) }
        return "byecensor" to password
    }

    private fun startMieru(server: Server, profile: JSONObject, user: String, password: String): Int {
        val binary = File(applicationInfo.nativeLibraryDir, "libmieru.so")
        require(binary.exists()) { tr("в приложении нет клиента mieru (libmieru.so)") }
        stopMieru()
        val (socksPort, rpcPort) = mieruPorts(Store(this).port)
        val cache = File(filesDir, "mieru-cache").apply { mkdirs() }
        val configFile = File(filesDir, "mieru.json")
            .apply { writeText(mieruConfig(profile, socksPort, rpcPort, user, password).toString()) }
        val builder = ProcessBuilder(binary.absolutePath, "run")
        // mieru has no default paths on Android: without HOME it cannot even open its log file,
        // and the profile has to be handed over by path, not by a subcommand
        builder.environment()["HOME"] = filesDir.absolutePath
        builder.environment()["XDG_CACHE_HOME"] = cache.absolutePath
        builder.environment()["MIERU_CONFIG_JSON_FILE"] = configFile.absolutePath
        // same reason as for the kernel: mieru logs in the zone it is given, and none is given
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        val proc = builder.start()
        mieru = proc
        // the numbers matter when the port does not answer: without them the next reader has to
        // guess which door the client was told to open
        State.log(tr("mieru: старт, socks={} rpc={}", socksPort, rpcPort))
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    State.log("mieru: $line")
                    if (line.contains("FATAL", ignoreCase = true) ||
                        line.contains("failed", ignoreCase = true)
                    ) {
                        State.error = line.trim()
                    }
                }
            }
            if (mieru === proc) mieru = null
            State.log(
                tr("mieru: клиент остановился (код {})", runCatching { proc.waitFor() }.getOrDefault(-999)),
            )
        }.apply { isDaemon = true; start() }

        // The kernel is started right after this, and a client that has not opened its door yet
        // turns the first requests into "connection closed". Waiting here costs a few hundred
        // milliseconds and removes that window completely.
        val deadline = System.currentTimeMillis() + 5_000
        var open = false
        while (!open && System.currentTimeMillis() < deadline) {
            open = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(Config.LISTEN, socksPort), 300)
                }
                true
            }.getOrDefault(false)
            if (!open) Thread.sleep(100)
        }
        if (!open) {
            State.log(
                tr("mieru: клиент не открыл порт {} за 5 секунд ", socksPort) +
                    tr("(процесс {})", if (proc.isAlive) "жив" else "умер"),
            )
        }
        return if (open) socksPort else -socksPort
    }

    /** The JSON the mieru client reads: the prepared profile, plus the doors xray and we use. */
    private fun mieruConfig(
        profile: JSONObject,
        socksPort: Int,
        rpcPort: Int,
        user: String,
        password: String,
    ): JSONObject = Mieru.clientConfig(profile, socksPort, rpcPort, user, password)

    private fun stopMieru() {
        mieru?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.waitFor() }
        }
        mieru = null
    }

    /**
     * The addresses a local-client server is reached by: the name from the link, or a literal when
     * the link carries one. Same purpose as Mieru.addresses: in tun mode the connection to the
     * naive/Hysteria2/TUIC server must not travel through the tunnel that leads to it — that is a
     * loop.
     */
    private fun localOwnAddress(server: Server?, viaServer: Boolean): Pair<List<String>, List<String>> {
        if (!viaServer || server == null) {
            return emptyList<String>() to emptyList()
        }
        if (server.protocol != Server.NAIVE &&
            server.protocol != Server.HYSTERIA2 &&
            server.protocol != Server.TUIC &&
            server.protocol != Server.AMNEZIAWG
        ) {
            return emptyList<String>() to emptyList()
        }
        val host = server.host.trim()
        if (host.isBlank()) return emptyList<String>() to emptyList()
        return if (Mieru.isIpLiteral(host)) {
            emptyList<String>() to listOf(host)
        } else {
            listOf(host) to emptyList()
        }
    }

    /**
     * Start the naive client and return the SOCKS port it serves on loopback.
     *
     * Same shape as mieru: the client is a process (libnaive.so, started from the native library
     * directory because Android 10+ refuses executables in the data directory), xray's uplink
     * points at the loopback door it opens, and the routing works unchanged.
     */
    private fun startNaive(server: Server, user: String, password: String): Int {
        val binary = File(applicationInfo.nativeLibraryDir, "libnaive.so")
        require(binary.exists()) { tr("в приложении нет клиента naive (libnaive.so)") }
        stopNaive()
        val socksPort = naiveSocksPort(Store(this).port)
        val configFile = File(filesDir, "naive.json")
            .apply { writeText(naiveConfig(server, socksPort, user, password).toString()) }
        val builder = ProcessBuilder(binary.absolutePath, configFile.absolutePath)
        // naive reads its config from the file named on the command line; HOME and TZ for the same
        // reasons as mieru: without a profile directory it cannot start, and its log would be UTC
        builder.environment()["HOME"] = filesDir.absolutePath
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        val proc = builder.start()
        naive = proc
        State.log(tr("naive: старт, socks={} {}://{}:{}", socksPort, server.transport, server.host, server.port))
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    // naive logs every connection at INFO (two lines per tunnel): fetching that
                    // into the journal buries everything else within minutes. Only bad news stays;
                    // the chatter is what you look at with a debug build, not on a working phone.
                    if (line.contains(":INFO:") || line.contains(":VERBOSE")) return@forEachLine
                    State.log("naive: $line")
                    if (line.contains("FATAL", ignoreCase = true) ||
                        line.contains("ERROR", ignoreCase = true)
                    ) {
                        State.error = line.trim()
                    }
                }
            }
            if (naive === proc) naive = null
            State.log(
                tr("naive: клиент остановился (код {})", runCatching { proc.waitFor() }.getOrDefault(-999)),
            )
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + 5_000
        var open = false
        while (!open && System.currentTimeMillis() < deadline) {
            open = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(Config.LISTEN, socksPort), 300)
                }
                true
            }.getOrDefault(false)
            if (!open) Thread.sleep(100)
        }
        if (!open) {
            State.log(
                tr("naive: клиент не открыл порт {} за 5 секунд ", socksPort) +
                    tr("(процесс {})", if (proc.isAlive) "жив" else "умер"),
            )
        }
        return if (open) socksPort else -socksPort
    }

    /** The JSON the naive client reads: its SOCKS door on loopback and the URL of the server. */
    private fun naiveConfig(server: Server, socksPort: Int, user: String, password: String): JSONObject {
        val scheme = if (server.transport == "quic") "quic" else "https"
        val auth = encodeUserInfo(server.user) + ":" + encodeUserInfo(server.secret)
        val host = if (server.host.contains(':')) "[${server.host}]" else server.host
        val listenAuth = if (user.isNotBlank() && password.isNotBlank()) {
            encodeUserInfo(user) + ":" + encodeUserInfo(password) + "@"
        } else {
            ""
        }
        return JSONObject()
            .put("listen", "socks://${listenAuth}${Config.LISTEN}:$socksPort")
            .put("proxy", "$scheme://$auth@$host:${server.port}")
            .put("log", "")
    }

    /** Percent-encode a user or password for the URL naive parses. */
    private fun encodeUserInfo(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun stopNaive() {
        naive?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.waitFor() }
        }
        naive = null
    }

    /**
     * Start the sing-box client for a Hysteria2/TUIC server and return the SOCKS port it serves on
     * loopback.
     *
     * Same arrangement as mieru and naive: the process is `libsingbox.so` from the native library
     * directory, its config is written per start, and xray dials the password-protected door it
     * opens on loopback. One binary speaks both protocols, so only the outbound type in the config
     * changes between them.
     */
    private fun startSingBox(server: Server, user: String, password: String): Int {
        val binary = File(applicationInfo.nativeLibraryDir, "libsingbox.so")
        require(binary.exists()) { tr("в приложении нет клиента sing-box (libsingbox.so)") }
        stopSingBox()
        val socksPort = singBoxSocksPort(Store(this).port)
        // Resolve through Android's network stack, not sing-box's own UDP queries: the router's
        // DNS at 192.168.1.1:53 refused the phone's UDP on Wi-Fi, and every Hysteria2/TUIC attempt
        // died with "lookup xt.uvw.ru: connection refused" before QUIC even started.
        val serverAddress = resolveForDial(server.host)
        val configFile = File(filesDir, "sing-box.json")
            .apply {
                writeText(
                    SingBox.clientConfig(
                        server, socksPort, user, password, dnsServers(), serverAddress,
                    ).toString(),
                )
            }
        val builder = ProcessBuilder(binary.absolutePath, "run", "-c", configFile.absolutePath)
        // same reason as for mieru and naive: none of these clients gets the phone's zone
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        val proc = builder.start()
        singBox = proc
        State.log(tr("{}: старт, socks={}, {}:{}", server.protocol, socksPort, server.host, server.port))
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    State.log("${server.protocol}: $line")
                    if (line.contains("\"level\":\"error\"", ignoreCase = true) ||
                        line.contains("\"level\":\"fatal\"", ignoreCase = true)
                    ) {
                        State.error = line.trim()
                    }
                }
            }
            if (singBox === proc) singBox = null
            State.log(
                tr("{}: клиент остановился (код {})", server.protocol, runCatching { proc.waitFor() }.getOrDefault(-999)),
            )
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + 5_000
        var open = false
        while (!open && System.currentTimeMillis() < deadline) {
            open = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(Config.LISTEN, socksPort), 300)
                }
                true
            }.getOrDefault(false)
            if (!open) Thread.sleep(100)
        }
        if (!open) {
            State.log(
                tr("{}: клиент не открыл порт {} за 5 секунд ", server.protocol, socksPort) +
                    tr("(процесс {})", if (proc.isAlive) "жив" else "умер"),
            )
        }
        return if (open) socksPort else -socksPort
    }

    /** The server address as a literal: prefer IPv4, fall back to the system resolver's answer. */
    private fun resolveForDial(host: String): String {
        if (Mieru.isIpLiteral(host)) return host
        return runCatching {
            val all = java.net.InetAddress.getAllByName(host)
            (all.firstOrNull { it is java.net.Inet4Address } ?: all.firstOrNull())
                ?.hostAddress ?: host
        }.getOrDefault(host)
    }

    /**
     * The DNS servers of the current network, for the sing-box config.
     *
     * A standalone sing-box on Android has no /etc/resolv.conf: its local resolver falls back to
     * 127.0.0.1:53 and every lookup fails. Android already knows the network's servers — this is
     * the same resolver the kernel asks through netd.
     */
    private fun dnsServers(): List<String> = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java)
        val network = cm?.activeNetwork
        val props = cm?.getLinkProperties(network)
        props?.dnsServers?.filterNotNull()
            ?.filterNot { it.isLinkLocalAddress }
            ?.mapNotNull { it.hostAddress }
            ?.filter { it.isNotBlank() }
            ?.distinct()
            ?: emptyList()
    }.getOrDefault(emptyList())

    private fun stopSingBox() {
        singBox?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.waitFor() }
        }
        singBox = null
    }

    /**
     * Start the awgsocks client (AmneziaWG over a userspace TCP/IP stack) and return its loopback
     * SOCKS port. Same shape as sing-box: config per start, the door is password-protected.
     */
    private fun startAwg(server: Server, user: String, password: String): Int {
        val binary = File(applicationInfo.nativeLibraryDir, "libawgsocks.so")
        require(binary.exists()) { tr("в приложении нет клиента awg (libawgsocks.so)") }
        stopAwg()
        val socksPort = awgSocksPort(Store(this).port)
        val configFile = File(filesDir, "awg.json")
            .apply { writeText(AmneziaWg.clientConfig(server, socksPort, user, password).toString()) }
        val builder = ProcessBuilder(binary.absolutePath, configFile.absolutePath)
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        val proc = builder.start()
        awg = proc
        State.log(tr("amneziawg: старт, socks={}, {}:{}", socksPort, server.host, server.port))
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    State.log("amneziawg: $line")
                    // only a startup failure of the client itself is an error of the tunnel:
                    // a failed dial of some site is ordinary traffic and must not stick as
                    // State.error (it is never cleared)
                    if (line.startsWith("uapi:") || line.startsWith("up:") ||
                        line.startsWith("listen:") || line.startsWith("netstack:") ||
                        line.startsWith("no addresses") || line.startsWith("user/password") ||
                        line.contains("panic", ignoreCase = true)
                    ) {
                        State.error = line.trim()
                    }
                }
            }
            if (awg === proc) awg = null
            State.log(
                tr("amneziawg: клиент остановился (код {})", runCatching { proc.waitFor() }.getOrDefault(-999)),
            )
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + 5_000
        var open = false
        while (!open && System.currentTimeMillis() < deadline) {
            open = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(Config.LISTEN, socksPort), 300)
                }
                true
            }.getOrDefault(false)
            if (!open) Thread.sleep(100)
        }
        if (!open) {
            State.log(
                tr("amneziawg: клиент не открыл порт {} за 5 секунд ", socksPort) +
                    tr("(процесс {})", if (proc.isAlive) "жив" else "умер"),
            )
        }
        return if (open) socksPort else -socksPort
    }

    private fun stopAwg() {
        awg?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.waitFor() }
        }
        awg = null
    }

    /**
     * Start byedpi and return the loopback SOCKS port it serves on.
     *
     * ByeDPI is not a tunnel: it is a local SOCKS proxy that desyncs packets on the way out, so
     * the DPI of the provider cannot match the domain and traffic still leaves from this phone's
     * own address. Same arrangement as the other engines: the binary is libbyedpi.so in the
     * native library directory, xray's uplink points at the door, the routing stays in xray.
     *
     * Its SOCKS has no authentication (only method 0x00 is accepted), so the door is protected by
     * the fact that it is loopback and by the app's own process being excluded from the VPN.
     */
    private fun startByedpi(user: String, password: String): Int {
        val binary = File(applicationInfo.nativeLibraryDir, "libbyedpi.so")
        require(binary.exists()) { tr("в приложении нет клиента byedpi (libbyedpi.so)") }
        stopByedpi()
        val socksPort = byedpiSocksPort(Store(this).port)
        val args = Byedpi.arguments(socksPort, Store(this).byedpiArgs)
        val builder = ProcessBuilder(listOf(binary.absolutePath) + args)
        builder.environment()["TZ"] = java.util.TimeZone.getDefault().id
        builder.redirectErrorStream(true)
        val proc = builder.start()
        byedpi = proc
        State.log(tr("byedpi: старт, socks={}, параметры: {}", socksPort, args.joinToString(" ")))
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { line ->
                    State.log("byedpi: $line")
                    if (line.contains("panic", ignoreCase = true) ||
                        line.contains("error", ignoreCase = true) ||
                        line.contains("fail", ignoreCase = true)
                    ) {
                        State.error = line.trim()
                    }
                }
            }
            if (byedpi === proc) byedpi = null
            State.log(
                tr("byedpi: клиент остановился (код {})", runCatching { proc.waitFor() }.getOrDefault(-999)),
            )
        }.apply { isDaemon = true; start() }

        val deadline = System.currentTimeMillis() + 5_000
        var open = false
        while (!open && System.currentTimeMillis() < deadline) {
            open = runCatching {
                java.net.Socket().use {
                    it.connect(java.net.InetSocketAddress(Config.LISTEN, socksPort), 300)
                }
                true
            }.getOrDefault(false)
            if (!open) Thread.sleep(100)
        }
        if (!open) {
            State.log(
                tr("byedpi: клиент не открыл порт {} за 5 секунд ", socksPort) +
                    tr("(процесс {})", if (proc.isAlive) "жив" else "умер"),
            )
        }
        return if (open) socksPort else -socksPort
    }

    private fun stopByedpi() {
        byedpi?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.waitFor() }
        }
        byedpi = null
    }

    /**
     * Routing lists ready for the kernel.
     *
     * `geoip:xx` and `geosite:xx` names a category inside the geo files; an unknown category makes
     * the kernel refuse the whole config. Each such entry is checked against the files first, and
     * one that is not there — a typo, a wrong prefix, or the geo files were never downloaded — is
     * dropped with a line in the journal, so the rest of the routing still starts.
     */
    private fun checkedRoutes(store: Store): Pair<List<String>, List<String>> {
        val dir = Geo.dir(filesDir)
        val (geoip, geosite) = if (store.geoSource.isNotBlank()) {
            Geo.categories(dir)
        } else {
            emptySet<String>() to emptySet()
        }
        fun check(values: List<String>): List<String> {
            val bad = Geo.missing(values, geoip, geosite).map { it.entry }.toSet()
            for (value in values) {
                if (value.trim() in bad) {
                    State.log(tr("маршрутизация: {} не найдено в геофайлах — правило пропущено", value.trim()))
                }
            }
            return values.filter { it.trim() !in bad }
        }
        return check(store.directDomains) to check(store.proxyDomains)
    }

    /**
     * Look at the geo files once an hour; a day after the last check download them again.
     *
     * The download runs on its own thread: it is tens of megabytes and the scheduler it is called
     * from also runs the tunnel watchdog. A download that finds the same checksum is silence; one
     * that finds a new file restarts the kernel so it reads the new categories.
     */
    private fun watchGeo() {
        if (!geoStarted.compareAndSet(false, true)) return
        scheduler.schedule({ geoCycle() }, GEO_CHECK_DELAY, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun geoCycle() {
        val store = Store(this)
        val source = Geo.source(store.geoSource)
        val due = kernel != null && source != null &&
            System.currentTimeMillis() - store.geoCheckedAt >= GEO_CHECK_INTERVAL
        if (due && geoBusy.compareAndSet(false, true)) {
            val app = applicationContext
            Thread {
                try {
                    val changed = Geo.install(Geo.dir(filesDir), source!!)
                    val now = Store(app)
                    now.geoCheckedAt = System.currentTimeMillis()
                    if (now.geoSource == source.key) now.geoFilesSource = source.key
                    if (changed && kernel != null) {
                        State.event(tr("геоданные: файл обновился — перезапускаю ядро"))
                        runCatching {
                            rebuilds.execute { if (kernel != null) replaceKernel() }
                        }
                    }
                } catch (error: Throwable) {
                    State.log(tr("геоданные: не скачалось — {}", error.message))
                } finally {
                    geoBusy.set(false)
                }
            }.apply { isDaemon = true }.start()
        }
        // keep ticking even while the kernel is being replaced: a missed tick used to stop the
        // daily check until the service was restarted
        runCatching {
            scheduler.schedule({ geoCycle() }, GEO_CYCLE_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    /**
     * Keep the interface alive from the service, not from the screen.
     *
     * A VPN that exists only while somebody is looking at the app is not a VPN: the screen's own
     * timer stops when the phone goes to the launcher, so the check lives here.
     */
    private fun watchKeepAlive() {
        if (keepAliveThread?.isAlive == true) return
        keepAliveThread = Thread {
            while (true) {
                Thread.sleep(15_000)
                runCatching { TunService.reconcile(this) }
            }
        }.apply { isDaemon = true }
        keepAliveThread?.start()
    }

    /**
     * Follow the kernel's counters for as long as it lives.
     *
     * The reading resets them, so the numbers move out of the kernel and into this app's sums in
     * one step: nothing is counted twice, and nothing is left behind in a process that is about
     * to be restarted. Ten seconds is the cost of one short-lived process per tick — far less
     * than a connection, and invisible next to the numbers it moves.
     */
    private fun watchTraffic() {
        if (trafficThread?.isAlive == true) return
        trafficThread = Thread {
            val store = Store(this)
            val binary = File(applicationInfo.nativeLibraryDir, "libxray.so")
            val assets = Geo.dir(filesDir)
            while (kernel != null) {
                Thread.sleep(TRAFFIC_TICK_MS)
                if (kernel == null) break
                collectTraffic(store, binary, assets)
            }
        }.apply { isDaemon = true }
        trafficThread?.start()
    }

    /** Read the counters, add them to both sums, and let the kernel start them from zero. */
    private fun collectTraffic(store: Store, binary: File, assets: File) {
        synchronized(trafficLock) {
            fold(store, Traffic.query(binary, assets) ?: return)
        }
    }

    override fun onDestroy() {
        geoStarted.set(false)
        runCatching { rebuilds.execute { stopKernel(replacing = false) } }
        runCatching { rebuilds.shutdown() }
        super.onDestroy()
    }


    /**
     * The self-signed certificate the WhatsApp chat port presents.
     *
     * Meta's own proxy does exactly this: the client expects TLS on the chat port and accepts a
     * self-signed certificate, because the transport is not what protects the conversation — the
     * end-to-end encryption inside it does. The pair ships in the APK's assets and is copied once
     * to the app's own directory, where the kernel can read it by path.
     */
    private fun waCertificate(): Pair<String?, String?> {
        val cert = File(filesDir, "wa-proxy.crt")
        val key = File(filesDir, "wa-proxy.key")
        runCatching {
            if (!cert.exists()) assets.open("wa-proxy.crt").use { input ->
                cert.outputStream().use { input.copyTo(it) }
            }
            if (!key.exists()) assets.open("wa-proxy.key").use { input ->
                key.outputStream().use { input.copyTo(it) }
            }
        }
        return if (cert.exists() && key.exists()) cert.absolutePath to key.absolutePath else null to null
    }

    private fun startKernel(config: String, tunFd: Int = -1): Unit {
        val binary = File(applicationInfo.nativeLibraryDir, "libxray.so")
        require(binary.exists()) { tr("в приложении нет ядра (libxray.so)") }
        // geo data lives in filesDir/geo and only when the person chose a source for it; the
        // kernel reads XRAY_LOCATION_ASSET and gets whatever is there (possibly nothing)
        val assets = Geo.dir(filesDir).apply { mkdirs() }
        val configFile = File(filesDir, "config.json").apply { writeText(config) }
        // From here on the running kernel matches the stored settings, so any "the settings
        // changed" flag is answered — including the one set while the app was not running at all.
        // Leaving it set meant opening the screen a day later rebuilt a kernel that was fine.
        runCatching { Store(this).configDirty = false }
        // the child's output goes to a file: a pipe would have to be handed back through JNI, and
        // a file also means the journal survives the screen that shows it
        val log = File(filesDir, "kernel.log")
        val from = if (log.exists()) log.length() else 0L
        val environment = System.getenv().toMutableMap().apply {
            put("XRAY_LOCATION_ASSET", assets.absolutePath)
            // without TZ a child process has no zone to log in and falls back to UTC, which made
            // the journal look like it came from another phone
            put("TZ", java.util.TimeZone.getDefault().id)
            // the interface is handed over by number, and the number is the one the native starter
            // put it at with dup2 — a number Java never chose (see FdClear)
            if (tunFd >= 0) put("XRAY_TUN_FD", FdClear.tunFdInChild.toString())
        }
        val spawned = FdClear.spawn(
            binary.absolutePath,
            listOf("run", "-c", configFile.absolutePath),
            environment, tunFd, log,
        ) ?: run {
            // an interface with nothing behind it would black-hole the phone, so it goes first
            if (TunService.State.up) runCatching { TunService.stop(this) }
            throw IllegalStateException(tr("ядро не запустилось: нет нативной части или отказ exec"))
        }
        kernel = spawned
        State.running = true
        State.startedAt = System.currentTimeMillis()
        // a session is this connection, not this service: the clock next to it starts here too,
        // and the totals on the right are what keeps what the previous connection carried
        State.sessionUp = 0
        State.sessionDown = 0
        reader = Thread {
            tailKernelLog(spawned, from)
            // A kernel that has already been replaced owns nothing: without this the old reader
            // reported "the kernel died" right after the new one started, took the tun interface
            // down with it, and the next restart brought it back — the flap in the journal.
            if (kernel !== spawned) return@Thread
            // the kernel is gone: say so, unless we are the ones who replaced it
            State.running = false
            State.ready = false
            // A tun interface whose kernel is gone is a black hole: the phone's traffic keeps
            // going into an interface nobody reads, and every app reports "no network" with
            // nothing on the screen explaining why. The interface goes down with the kernel.
            if (!replacing && TunService.State.up) {
                State.log(tr("ошибка: ядро остановилось — снимаю vpn, иначе телефон останется без сети"))
                runCatching { TunService.stop(this) }
            }
            if (!replacing) notify(tr("Ядро остановилось"))
        }.apply { isDaemon = true; start() }

        // Ready means "the kernel's own port answers", not "a line appeared in the log" and not
        // "the user-facing port answers" — FrontPort holds that one on purpose and would say yes
        // even with the kernel dead.
        val port = FrontPort.kernelPort(Store(this).port)
        Thread {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline && kernel === spawned) {
                val answered = runCatching {
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress(Config.LISTEN, port), 400) }
                    true
                }.getOrDefault(false)
                if (answered) {
                    State.ready = true
                    notify(describe())
                    AppLaunch.fireIfArmed(this)
                    return@Thread
                }
                Thread.sleep(200)
            }
            if (kernel === spawned && !State.ready) {
                State.error = tr("ядро не открыло порт {} за 15 секунд", port)
                State.log(tr("ошибка: {}", State.error))
                // same black hole, caught in time: an interface with nothing behind it is worse
                // than no tunnel at all
                if (TunService.State.up) {
                    State.log(tr("ошибка: ядро не поднялось — снимаю vpn"))
                    runCatching { TunService.stop(this) }
                }
                notify(tr("Ядро не открыло порт {}", port))
            }
        }.apply { isDaemon = true; start() }
    }

    /**
     * Kill kernel processes that are not ours.
     *
     * The kernel is a child of this app, and a child outlives its parent. After an update or after
     * Android killed the app, the old kernel keeps the kernel port and the tun descriptor, and the
     * new instance's kernel fails to bind — the screen says "connected" while nothing answers.
     * Every process of this app's uid is readable, so the strays are found by their command line.
     */
    private fun killStrayKernels() {
        val mine = kernel?.pid ?: -1
        val self = android.os.Process.myPid()
        val myUid = android.os.Process.myUid()
        runCatching {
            File("/proc").listFiles()?.forEach { entry ->
                val pid = entry.name.toIntOrNull() ?: return@forEach
                if (pid == mine || pid == self) return@forEach
                // only processes of this app's uid: another app's kernel is none of our business,
                // and the kill would fail with EPERM after we had already written "убит"
                val owner = runCatching {
                    File(entry, "status").useLines { lines ->
                        lines.firstOrNull { it.startsWith("Uid:") }
                            ?.split('\t', ' ')
                            ?.filter { it.isNotBlank() }
                            ?.getOrNull(1)
                            ?.toIntOrNull()
                    }
                }.getOrNull()
                if (owner != myUid) return@forEach
                val cmdline = runCatching {
                    File(entry, "cmdline").readText().replace('\u0000', ' ')
                }.getOrNull() ?: return@forEach
                if (!cmdline.contains("libxray.so")) return@forEach
                val killed = runCatching {
                    android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
                    true
                }.getOrDefault(false)
                if (killed) State.log(tr("убит осиротевший процесс ядра pid={}", pid))
            }
        }
    }

    /**
     * Follow the kernel's log file for as long as the process lives.
     *
     * Reading a file instead of a pipe is what lets the kernel be started by our own C: the child
     * is forked, its stdio goes here, and nothing has to be handed back through JNI.
     */
    private fun tailKernelLog(spawned: FdClear.Spawned, from: Long) {
        var offset = from
        runCatching {
            java.io.RandomAccessFile(spawned.log, "r").use { file ->
                while (kernel === spawned && FdClear.alive(spawned.pid)) {
                    val length = file.length()
                    if (length > offset) {
                        file.seek(offset)
                        val size = (length - offset).coerceAtMost(64 * 1024L).toInt()
                        val chunk = ByteArray(size)
                        val read = file.read(chunk)
                        if (read <= 0) {
                            Thread.sleep(200)
                            continue
                        }
                        offset += read
                        chunk.copyOf(read).toString(Charsets.UTF_8)
                            .lineSequence()
                            .filter { it.isNotBlank() }
                            .forEach { line ->
                                State.log(line)
                                if (line.contains("failed", ignoreCase = true) ||
                                    line.contains("error", ignoreCase = true)
                                ) {
                                    State.error = line.trim()
                                }
                            }
                    } else {
                        Thread.sleep(300)
                    }
                }
            }
        }
    }

    private fun holdWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "byecensor:kernel").apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    private fun stopKernel(replacing: Boolean) {
        this.replacing = replacing
        // the kernel dies with its counters: take the last of them before it goes
        kernel?.let {
            runCatching {
                collectTraffic(
                    Store(this),
                    File(applicationInfo.nativeLibraryDir, "libxray.so"),
                    Geo.dir(filesDir),
                )
            }
        }
        trafficThread = null
        kernel?.let { spawned ->
            // a process started by our own C has no Process object: signal it, then wait for the
            // name to stop answering in /proc, and insist only if it does not go
            FdClear.kill(spawned.pid)
            val deadline = System.currentTimeMillis() + 2_000
            while (System.currentTimeMillis() < deadline && FdClear.alive(spawned.pid)) {
                Thread.sleep(50)
            }
            if (FdClear.alive(spawned.pid)) {
                runCatching {
                    android.system.Os.kill(spawned.pid, android.system.OsConstants.SIGKILL)
                }
                val deadline2 = System.currentTimeMillis() + 1_000
                while (System.currentTimeMillis() < deadline2 && FdClear.alive(spawned.pid)) {
                    Thread.sleep(20)
                }
            }
            FdClear.reap(spawned.pid)
        }
        kernel = null
        stopMieru()
        stopNaive()
        stopSingBox()
        stopAwg()
        stopByedpi()
        reader = null
        State.running = false
        State.ready = false
        if (!replacing) {
            releaseWakeLock()
            stopFrontPorts()
        }
    }

    private fun fail(message: String) {
        State.running = false
        State.error = message
        State.log(tr("ошибка: {}", message))
        notify(message)
        stopSelf()
    }

    private fun notify(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(text))
    }

    /**
     * What the shade should say: where the traffic goes.
     *
     * The mode and the server name are the answer to "is it on and through what" — the local port
     * is not: a person reads it once while setting an app up, and after that it is four numbers in
     * the shade that nobody reads and that make the notification wider than it needs to be. The port
     * lives in the app's own settings and in the help section.
     */
    private fun describe(): String {
        val store = Store(this)
        val server = store.selected()
        val where = when {
            !store.viaServer -> tr("напрямую")
            server == null -> tr("напрямую, сервер не выбран")
            else -> tr("через {}", server.title())
        }
        // the whole phone or only the apps pointed at the port: the difference is one word, and
        // it is the one thing the shade should not leave to guesswork
        val vpn = if (TunService.State.up) " · vpn" else ""
        return tr("Соединено {}{}", where, vpn)
    }

    private fun notification(text: String, viaServer: Boolean = Store(this).viaServer): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // IMPORTANCE_LOW silences the channel and, with it, the dot on the launcher icon:
            // the whole point of this notification is "the proxy is up", so it asks for a
            // normal importance and a channel id of its own (importance cannot be raised later).
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, tr("Прокси работает"), NotificationManager.IMPORTANCE_DEFAULT,
            ))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Bye, Censor!")
            .setContentText(text)
            // the status bar carries the difference the launcher dot cannot: a shield when the
            // traffic goes through the server, an arrow when it goes out as is
            .setSmallIcon(if (viaServer) R.drawable.ic_stat_proxy else R.drawable.ic_stat_direct)
            .setColor(if (viaServer) 0xFF4F8FE0.toInt() else 0xFF7A7A7A.toInt())
            .setContentIntent(open)
            // ongoing: the proxy is a state, not an event, and the launcher marks a state with a
            // dot. only-alert-once: an update must not buzz every time the mode changes.
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    /** What the screens read: the kernel's state, and the last lines it said. */
    object State {
        @Volatile var running = false
        @Volatile var ready = false
        @Volatile var startedAt = 0L
        @Volatile var error: String? = null
        /** Traffic carried since the proxy came up: the kernel's counters, summed as they pass. */
        @Volatile var sessionUp = 0L
        @Volatile var sessionDown = 0L
        /** Traffic carried since the person last reset the counter: survives restarts. */
        @Volatile var totalUp = 0L
        @Volatile var totalDown = 0L
        val lines = CopyOnWriteArrayList<String>()

        /**
         * One journal line, stamped with the phone's own clock.
         *
         * The kernel and the mieru client bring their own timestamps, and those were in UTC: a
         * child process that is not given TZ has no idea what zone the phone is in, and /etc/localtime
         * does not exist on Android. So TZ is passed to both (see startKernel and startMieru), and
         * this app's own lines — which had no time at all — are stamped here, in local time, so that
         * one column of the journal means one thing.
         */
        /**
         * One journal line.
         *
         * Two buffers on purpose: the full one for the screen, and a second one without the
         * kernel's per-connection chatter. A tunnel carries thousands of connections an hour, so
         * the full buffer is a few seconds of traffic — and the moment something breaks, the lines
         * that explain it are already pushed out of it. The quiet buffer keeps them for whoever
         * asks the local door with `only=app`.
         */
        fun log(line: String) {
            val (text, alreadyStamped) = localise(line)
            val stamped = if (alreadyStamped || STAMPED.containsMatchIn(text)) text
            else "${now(dated = MILESTONE.containsMatchIn(text))} $text"
            lines.add(stamped)
            while (lines.size > 500) lines.removeAt(0)
            if (!TRAFFIC.containsMatchIn(stamped)) {
                own.add(stamped)
                while (own.size > 300) own.removeAt(0)
            }
        }

        /** The journal without per-connection lines: what the app, the kernel and mieru *said*. */
        val own = CopyOnWriteArrayList<String>()

        /**
         * The last 200 things that happened to the connection, and nothing else.
         *
         * The journal is a single ring and per-connection lines bury everything within minutes — a
         * question like "did the tunnel come back after we left the house?" had no answer in it.
         * These are the lines worth keeping: restarts with their reason, network events, the tun,
         * failures. They are never pushed out by traffic.
         */
        val events = CopyOnWriteArrayList<String>()

        /** Record something that happened to the connection itself: it goes to both rings. */
        fun event(line: String) {
            log(line)
            val (text, alreadyStamped) = localise(line)
            val stamped = if (alreadyStamped || STAMPED.containsMatchIn(text)) text
            else "${now(dated = true)} $text"
            events.add(stamped)
            while (events.size > 200) events.removeAt(0)
        }

        private val TRAFFIC = Regex("""\b(accepted|rejected)\s+(tcp|udp):""")

        private val STAMPED = Regex("""^\d{4}[-/]\d{2}[-/]\d{2}""")

        /**
         * Lines worth remembering for longer than a day carry the date, the rest carry the time.
         *
         * Restarts, tunnel changes and errors are the lines somebody reads tomorrow; a connection to
         * a Telegram address is not. A date on every line of a busy journal is noise, a missing date
         * on "перезапуск: ..." is a question nobody can answer later.
         */
        private val MILESTONE = Regex("^(перезапуск|restart|запуск службы|service start|started|ошибка|error|tun|сеть|network)[:\\s]")

        private fun now(dated: Boolean = false): String {
            val pattern = if (dated) "dd.MM.yyyy HH:mm:ss" else "HH:mm:ss"
            return if (dated) {
                java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern(pattern))
            } else {
                java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern(pattern))
            }
        }

        private val KERNEL_STAMP =
            Regex("""^(\d{4})/(\d{2})/(\d{2}) (\d{2}):(\d{2}):(\d{2})(?:\.\d+)?""")

        /** Lines of the kernel that matter later: its own start, config load, fatal errors. */
        private val KERNEL_MILESTONE = Regex("""(core: Xray .*(started|failed)|Reading config|PANIC|FATAL)""")

        private val MIERU_STAMP =
            Regex("""\d{4}-\d{2}-\d{2}T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?Z""")

        /**
         * Put every line on the phone's clock.
         *
         * The kernel stamps its lines in UTC (`2026/12/05 18:26:49.256`), the mieru client in ISO
         * UTC, and the app writes local time: one file, three clocks, and a person reading it has to
         * do arithmetic. The kernel line is rewritten and marked as already stamped; the client's
         * own stamp is simply dropped, because the line gets the journal's stamp anyway.
         */
        internal fun localise(line: String): Pair<String, Boolean> {
            KERNEL_STAMP.find(line)?.let { match ->
                val (year, month, day, hour, minute, second) = match.destructured
                val utc = runCatching {
                    java.time.LocalDateTime.of(
                        year.toInt(), month.toInt(), day.toInt(),
                        hour.toInt(), minute.toInt(), second.toInt(),
                    ).atOffset(java.time.ZoneOffset.UTC)
                }.getOrNull() ?: return line to false
                val local = utc.atZoneSameInstant(java.time.ZoneId.systemDefault())
                val rest = line.substring(match.value.length)
                // the kernel's own milestones (start, config read, fatal) keep the date: they are
                // what one looks for a day later
                val dated = KERNEL_MILESTONE.containsMatchIn(rest)
                val pattern = if (dated) "dd.MM.yyyy HH:mm:ss" else "HH:mm:ss"
                val stamp = java.time.format.DateTimeFormatter.ofPattern(pattern).format(local)
                // no milliseconds: the journal is read by a person, and the extra three digits
                // only make the column wider without answering a question
                return (stamp + rest) to true
            }
            MIERU_STAMP.find(line)?.let { match ->
                // "mieru: 2026-12-05T18:26:49Z INFO ..." → "mieru: INFO ..." plus our own stamp
                return line.removeRange(match.range).replace("  ", " ") to false
            }
            return line to false
        }
    }

    companion object {
        /** Watchdog: idle interval, verification offsets and their total, probe timeout. */
        private const val IDLE_INTERVAL = 30L
        /** Geo files: first look after the kernel is up, then every hour, download once a day. */
        private const val GEO_CHECK_DELAY = 20L
        private const val GEO_CYCLE_SECONDS = 3600L
        private const val GEO_CHECK_INTERVAL = 24L * 60L * 60L * 1000L
        private val VERIFY_DELAYS = longArrayOf(5, 15, 25)
        private const val VERIFY_TOTAL = 35L
        /** A long chain answers in four seconds; timing it out at three was a false alarm. */
        private const val PROBE_TIMEOUT_MS = 8_000

        /**
         * One reading is handed out once, so two readers folding at the same moment would lose
         * one of the two numbers: the lock covers both the query and the add-up.
         */
        private val trafficLock = Any()

        /** Move one reading from the kernel into the sums the screens read. */
        private fun fold(store: Store, read: Traffic.Read) {
            if (read.up == 0L && read.down == 0L) return
            val up = store.trafficUp + read.up
            val down = store.trafficDown + read.down
            store.trafficUp = up
            store.trafficDown = down
            State.sessionUp += read.up
            State.sessionDown += read.down
            State.totalUp = up
            State.totalDown = down
        }

        /**
         * Read the counters now instead of at the next tick.
         *
         * The screen calls this when something has just moved traffic — the end of a test, the way
         * back into the app — because ten seconds of a stale number read like a broken counter.
         */
        fun pollTraffic(context: Context) {
            val app = context.applicationContext
            Thread {
                synchronized(trafficLock) {
                    fold(
                        Store(app),
                        Traffic.query(
                            File(app.applicationInfo.nativeLibraryDir, "libxray.so"),
                            Geo.dir(app.filesDir),
                        ) ?: return@synchronized,
                    )
                }
            }.apply { isDaemon = true }.start()
        }

        private const val CHANNEL = "proxy-active"
        /** How often the counters are read out of the kernel. */
        private const val TRAFFIC_TICK_MS = 10_000L
        private const val NOTIFICATION_ID = 4101
        const val ACTION_STOP = "ru.uvw.byecensor.STOP"
        const val ACTION_RELOAD = "ru.uvw.byecensor.RELOAD"

        /**
         * The two loopback ports the mieru client needs, tucked next to the kernel's own.
         *
         * Both are internal: the SOCKS door is for xray only, the RPC one is one more thing mieru
         * insists on having. The shift keeps them clear of the user-facing port and of the kernel's
         * port, which sits a thousand above it, and reverses near the top of the range.
         */
        fun mieruPorts(userPort: Int): Pair<Int, Int> {
            val socks = shiftPort(userPort, 200)
            return socks to shiftPort(socks, 1)
        }

        /**
         * The loopback SOCKS door of the naive client.
         *
         * Its own shift, not the mieru one: the two clients never run together, but a port that
         * means two different things is a bug waiting for the day they do.
         */
        fun naiveSocksPort(userPort: Int): Int = shiftPort(userPort, 300)

        /** The loopback SOCKS door of the sing-box client (Hysteria2, TUIC); its own shift again. */
        fun singBoxSocksPort(userPort: Int): Int = shiftPort(userPort, 400)

        /** The loopback SOCKS door of the awgsocks client (AmneziaWG); its own shift again. */
        fun awgSocksPort(userPort: Int): Int = shiftPort(userPort, 500)

        /** The loopback SOCKS door of the byedpi client (ByeDPI); its own shift again. */
        fun byedpiSocksPort(userPort: Int): Int = shiftPort(userPort, 600)

        private fun shiftPort(base: Int, shift: Int): Int {
            val value = base + shift
            return when {
                value > 65_535 -> base - shift
                value < 1_025 -> base + 2 * shift
                else -> value
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, ProxyService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ProxyService::class.java).setAction(ACTION_STOP))
        }

        /**
         * Burn it down and start again.
         *
         * `stopService` is the only thing that works when the service believes it is running and
         * the phone disagrees: an ACTION_STOP would be delivered to an instance that has nothing
         * left to stop. After a stop the next start is a fresh instance with fresh ports.
         */
        fun restart(context: Context) {
            runCatching { context.stopService(Intent(context, ProxyService::class.java)) }
            start(context)
        }

        /**
         * Ask a running kernel to rebuild itself from the current settings.
         *
         * @param reason who asked, in one short word — it goes into the journal, because a restart
         *   nobody can explain is impossible to diagnose (and restarts were exactly that).
         */
        fun reload(context: Context, reason: String = tr("без причины")) {
            context.startForegroundService(
                Intent(context, ProxyService::class.java)
                    .setAction(ACTION_RELOAD)
                    .putExtra(EXTRA_REASON, reason),
            )
        }

        const val EXTRA_REASON = "ru.uvw.byecensor.REASON"
    }
}
