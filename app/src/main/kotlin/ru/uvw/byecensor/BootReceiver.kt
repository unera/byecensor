package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import ru.uvw.byecensor.logic.UpdateScheduler
import ru.uvw.byecensor.store.Store

/**
 * Starts the proxy when the phone boots or when this app is updated.
 *
 * Both are moments when the process is gone and nobody is looking at the screen. Android may
 * refuse a foreground service started from the background — since Android 14 the allowed types
 * at boot are a short list, and a local proxy is not on it. When that happens the person gets a
 * notification with a tap: a tap is user action, and after it the service starts for real.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        // the update timer starts with the app at boot, even when the proxy itself is not started
        runCatching { UpdateScheduler.ensure(context) }
        val store = Store(context)
        if (!store.autostart || store.servers.isEmpty()) return
        val started = runCatching { ProxyService.start(context) }
        // the tun interface belongs to the same decision: with autostart on and the switch set to
        // tun, the phone comes up carried, not half-carried
        if (started.isSuccess) runCatching { TunService.reconcile(context) }
        started.onFailure { error ->
            val reason = error.message ?: error.javaClass.simpleName
            ProxyService.State.log(tr("автозапуск ({}): {}", intent.action, reason))
            invite(context, reason)
        }
    }

    /** An invitation to tap, because only a tap makes the start legal again. */
    private fun invite(context: Context, reason: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(
                "autostart", tr("Автозапуск"), NotificationManager.IMPORTANCE_DEFAULT,
            ))
        }
        val open = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, "autostart")
            .setContentTitle(tr("Прокси не поднялся сам"))
            .setContentText(tr("Android не разрешил запуск из фона. Нажмите, чтобы включить"))
            .setStyle(Notification.BigTextStyle().bigText(
                tr("Android не разрешил запуск из фона: {}\nНажмите, чтобы включить прокси вручную", reason),
            ))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(4201, notification) }
    }
}
