package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import ru.uvw.byecensor.store.Store

/**
 * The tun mode: a real VpnService, and the reason this app can replace a full tunnel client.
 *
 * This is the one place where the app stops being invisible. A tun device on Android can only be
 * made by a VpnService, and a VpnService is exactly what apps look at when they refuse to work
 * "with a VPN on" — so the switch that turns this on is a trade, not an upgrade: in tun mode
 * everything on the phone goes through the kernel, and the system reports a VPN.
 *
 * The descriptor is handed to the kernel, which does the routing itself: xray has a `tun` inbound
 * that takes a file descriptor on Android, so no tun2socks library is needed. The app itself is
 * excluded from the interface — the kernel's own uplink must leave through the physical network,
 * or every packet would come back into the tunnel it just left.
 */
/** What the interface needs, given what the person asked and what the system has. */
enum class TunAct { START, STOP, NONE }

class TunService : VpnService() {
    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shut()
            stopSelf()
            return START_NOT_STICKY
        }
        if (tun != null) return START_STICKY
        val descriptor = runCatching { establish() }.getOrNull()
        if (descriptor == null) {
            // no consent, or the system refused: the switch goes back and the app says why
            State.fd = -1
            ProxyService.State.error = tr("нет разрешения на VPN: туннель не поднялся")
            ProxyService.State.log(tr("ошибка: разрешение на VPN не выдано — tun не поднялся"))
            stopSelf()
            return START_NOT_STICKY
        }
        tun = descriptor
        State.fd = descriptor.fd
        ProxyService.State.log(tr("tun: интерфейс поднят, дескриптор {}", descriptor.fd))
        // the kernel takes the descriptor at startup, so it has to be restarted to pick it up
        runCatching { ProxyService.reload(this, tr("tun поднят")) }
        return START_STICKY
    }

    private fun establish(): ParcelFileDescriptor? = Builder()
        .setSession("Bye, Censor!")
        .setMtu(TUN_MTU)
        .addAddress(TUN_ADDRESS, 32)
        .addAddress(TUN_ADDRESS_V6, 128)
        .addRoute("0.0.0.0", 0)
        .addRoute("::", 0)
        .addDnsServer("1.1.1.1")
        .addDnsServer("8.8.8.8")
        .apply {
            // our own sockets stay outside: the tunnel's uplink is one of them
            runCatching { addDisallowedApplication(packageName) }
                .onFailure { ProxyService.State.log(tr("tun: себя из туннеля исключить не вышло: {}", it.message)) }
        }
        .establish()

    /** The system took the interface away (another VPN came up, or the person revoked it). */
    override fun onRevoke() {
        ProxyService.State.log(tr("tun: система отобрала интерфейс"))
        shut()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        shut()
        super.onDestroy()
    }

    private fun shut() {
        runCatching { tun?.close() }
        // the exclusion from the VPN is undone with the interface: leaving the process bound to a
        // network that no longer exists is how the app ends up without DNS after tun is switched off
        runCatching {
            getSystemService(android.net.ConnectivityManager::class.java)?.bindProcessToNetwork(null)
        }
        tun = null
        val was = State.fd
        State.fd = -1
        // Closing our descriptor does not close the interface: the kernel was given a duplicate and
        // keeps the tun alive on its own. That is exactly how the switch came to read "off" while
        // the whole phone was still tunneled. So the kernel is rebuilt without the tun — its copy
        // dies with the process — and the system is asked afterwards whether the interface is gone.
        if (was >= 0) {
            ProxyService.State.log(tr("tun: интерфейс закрыт"))
            runCatching { ProxyService.reload(this, tr("tun снят")) }
        }
    }

    object State {
        /** The descriptor the kernel is told to use, or -1 when the tunnel is not up. */
        @Volatile var fd = -1
        val up: Boolean get() = fd >= 0
    }

    companion object {
        const val TUN_MTU = 1500
        private const val TUN_ADDRESS = "10.8.0.2"
        private const val TUN_ADDRESS_V6 = "fd00::2"
        const val ACTION_START = "ru.uvw.byecensor.TUN_START"
        const val ACTION_STOP = "ru.uvw.byecensor.TUN_STOP"

        /**
         * Keep the interface in step with the two switches that decide it.
         *
         * The tun switch is a preference, not a command: it says "when the big button is on, carry
         * the whole phone". The interface itself only exists while both are true, because a VPN
         * that is up while the app is "direct" shows a system VPN badge and carries nothing —
         * which is a lie told in the status bar. Every place that flips either switch calls this.
         */
        fun reconcile(context: Context) {
            val store = Store(context)
            val consent = runCatching { VpnService.prepare(context) }.getOrNull()
            val wanted = store.viaServer && store.tunMode && consent == null
            when (decide(wanted, isUp())) {
                TunAct.START -> runCatching { start(context) }
                TunAct.STOP -> runCatching { stop(context) }
                TunAct.NONE -> Unit
            }
        }

        /**
         * What to do with the interface: a pure decision, so the four cases can be tested without
         * the framework. Getting this wrong is how the interface and the switch drift apart.
         */
        fun decide(wanted: Boolean, up: Boolean): TunAct = when {
            wanted && !up -> TunAct.START
            !wanted && up -> TunAct.STOP
            else -> TunAct.NONE
        }



        /**
         * Is the interface really there?
         *
         * Our own record is the answer, and it is honest because [shut] rebuilds the kernel — the
         * interface dies with the process that held a duplicate of the descriptor.
         *
         * The system is not asked here: a network callback does not deliver our own VPN network to
         * us (we are excluded from it, since the app carries the uplink), so it looked "down" over
         * a working tunnel. A direct query would see it, but it costs a binder round trip and this
         * is called on the screen's tick. Asking once is [verifyGone]'s job.
         */
        fun isUp(): Boolean = State.up

        /**
         * Ask the system once — not on a timer — whether an interface of ours is still there.
         *
         * Used after a teardown: the kernel may keep a duplicate of the descriptor for a moment,
         * and that is the one case where our own record can be wrong.
         */
        fun verifyGone(context: Context) {
            // the tunnel may have been asked for again between the teardown and this check
            if (State.up || Store(context).tunMode) return
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
            // getAllNetworks() is not filtered by uid, and a VPN's owner is shown its own network,
            // so our leftover interface is visible here even though a callback would not see it
            val still = runCatching {
                manager.allNetworks.any { network ->
                    val capabilities = manager.getNetworkCapabilities(network) ?: return@any false
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                        capabilities.ownerUid == android.os.Process.myUid()
                }
            }.getOrDefault(false)
            if (!still) return
            ProxyService.State.log(tr("tun: интерфейс всё ещё поднят — снимаю ещё раз"))
            stop(context)
        }

        fun start(context: Context) {
            context.startService(
                Intent(context, TunService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, TunService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
