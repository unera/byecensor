package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import ru.uvw.byecensor.logic.Autostart
import ru.uvw.byecensor.logic.Updater
import ru.uvw.byecensor.store.Store

/**
 * Opening other apps from here.
 *
 * Android since 10 refuses to bring an activity up from the background, and a proxy that comes up
 * by itself is exactly the background. The single door the system leaves open is the "display over
 * other apps" permission: an app allowed to draw over the screen is also allowed to raise an
 * activity. So the settings screen asks for it and says what it is for, and a launch that Android
 * still refused ends in one notification instead of a silent nothing.
 */
object Launcher {
    data class App(val pkg: String, val label: String)

    fun overlayAllowed(context: Context): Boolean =
        runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun overlaySettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    /**
     * The system's own page for this app, where "allow restricted settings" lives.
     *
     * Android 13 refuses to grant "display over other apps" to an app that was not installed from
     * a store, and the refusal comes as a dialog with a single "close" button — no way forward
     * from there. The way forward is the ⋮ menu on this page, and this intent opens the page.
     */
    fun appSettings(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /** Every app that can be opened from a launcher, by its own name. */
    fun installed(context: Context): List<App> {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return manager.queryIntentActivities(intent, 0)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName && it.enabled }
            .map { App(it.packageName, runCatching { manager.getApplicationLabel(it).toString() }
                .getOrDefault(it.packageName)) }
            .sortedBy { it.label.lowercase() }
    }

    /** The name a person knows the package by; the package itself when it is gone. */
    fun label(context: Context, pkg: String): String? = runCatching {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()

    /** @returns true when the app was actually asked to come up. */
    fun start(context: Context, pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}

/**
 * One launch per start of the service.
 *
 * Armed when the kernel is brought up from nothing and fired when it reports ready — so a rebuild
 * (settings changed, the tile tapped, the network moved) never starts the music again and never
 * shoves the screen the person is looking at behind its own proxy.
 */
object AppLaunch {
    @Volatile private var armed = false

    /** Called on a cold start of the service, before the kernel is up. */
    fun arm(context: Context) {
        armed = Store(context).launchApps.isNotEmpty()
    }

    /** Called when the kernel answered on its port. Does nothing unless armed. */
    fun fireIfArmed(context: Context) {
        if (!armed) return
        val app = context.applicationContext
        val store = Store(app)
        // A downloaded update is offered on the main screen as soon as it opens; launching the
        // autostart apps over that dialog would hide it and leave the phone on the old version.
        // The arm stays on and the dialog's dismissal calls fireIfArmed again.
        val pendingVersion = store.pendingUpdateVersion
        if (pendingVersion != null &&
            Updater.newer(pendingVersion, Updater.currentVersion(app)) &&
            store.pendingUpdate(app) != null
        ) {
            ProxyService.State.event(tr("автозапуск приложений отложен: ждёт установки обновления {}", pendingVersion))
            return
        }
        armed = false
        val apps = store.launchApps
        if (apps.isEmpty()) return
        val delays = Autostart.delays(apps.size, store.launchFirstDelay, store.launchBetweenDelay)
        ProxyService.State.event(tr("автозапуск приложений: {} шт.", apps.size))
        Thread {
            var failed = 0
            apps.forEachIndexed { index, pkg ->
                // the pause is before every launch, the first one included: the proxy has only just
                // answered, and an app that starts into a half-up tunnel gives up on it for good
                runCatching { Thread.sleep(delays[index]) }
                val name = Launcher.label(app, pkg) ?: pkg
                if (Launcher.start(app, pkg)) {
                    ProxyService.State.event(tr("автозапуск: {}", name))
                } else {
                    failed++
                    ProxyService.State.log(tr("автозапуск: {} не открылся", name))
                }
            }
            // one notification for the whole batch: five failed launches are one problem, not five
            if (failed > 0) notifyBlocked(app, failed)
        }.apply { isDaemon = true }.start()
    }

    /**
     * Say that Android refused, with the one tap that fixes it.
     *
     * The system gives no error back — `startActivity` from the background is simply dropped — so
     * the only way a person learns about the refusal is this notification.
     */
    private fun notifyBlocked(context: Context, failed: Int) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(
            "launch", tr("Автозапуск приложений"), NotificationManager.IMPORTANCE_DEFAULT,
        ))
        val allowed = Launcher.overlayAllowed(context)
        val text = if (allowed) {
            tr("Android не открыл {} прил. из фона", failed)
        } else {
            tr("Разрешите «Поверх других приложений» — без него Android не пускает приложения из фона")
        }
        val tap = PendingIntent.getActivity(
            context, 3,
            if (allowed) Intent(context, MainActivity::class.java) else Launcher.overlaySettings(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = android.app.Notification.Builder(context, "launch")
            .setContentTitle(tr("Автозапуск приложений не сработал"))
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(4202, notification) }
    }
}
