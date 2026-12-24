package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import ru.uvw.byecensor.logic.Updater
import java.io.File

/**
 * The two dialogs every update path shares: «установить?» and «Android не разрешает».
 *
 * Two screens offer the same update — the main one when a download is already waiting, and the
 * update screen right after a download it made itself. They must say the same words and take the
 * same permission way round, or the same file behaves differently depending on where it is
 * installed from.
 */
object UpdateUi {
    /**
     * Ask whether to install a downloaded update.
     *
     * @param onDecline - what to do with «Позже». The main screen keeps the download waiting and
     * asks again on the next visit; the update screen leaves it to the main screen.
     */
    fun offerInstall(
        activity: AppCompatActivity,
        version: String,
        file: File,
        onDecline: () -> Unit = {},
        onStarted: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ) {
        val dialog = AlertDialog.Builder(activity)
            .setTitle(tr("Обновление {} уже скачано", version))
            .setMessage(tr("Установить сейчас?"))
            .setPositiveButton(tr("Установить")) { _, _ -> install(activity, file, onStarted, onDismiss) }
            .setNegativeButton(tr("Позже")) { _, _ -> onDecline() }
            .create()
        dialog.setOnDismissListener { onDismiss() }
        dialog.show()
    }

    /**
     * Hand the file to the system installer — or explain what Android wants first.
     *
     * Since Android 8 installing an APK is a permission of its own, granted on a system screen
     * that this app cannot open by itself. Saying that in words beats a button that silently
     * does nothing.
     */
    fun install(activity: AppCompatActivity, file: File, onStarted: () -> Unit = {}, onDismiss: () -> Unit = {}) {
        if (!Updater.canInstall(activity)) {
            val dialog = AlertDialog.Builder(activity)
                .setTitle(tr("Нужно разрешение на установку"))
                .setMessage(
                    tr("Android не разрешает приложениям ставить APK без согласия. Откроется ") +
                        tr("системный экран — включите там «Разрешить установку из этого источника», ") +
                        tr("и вернитесь сюда: обновление уже скачано."),
                )
                .setPositiveButton(tr("Открыть настройки")) { _, _ ->
                    runCatching { Updater.openInstallPermission(activity) }
                        .onFailure {
                            toast(activity, tr("системный экран не открылся: {}", it.message))
                        }
                }
                .setNegativeButton(tr("Отмена"), null)
                .create()
            dialog.setOnDismissListener { onDismiss() }
            dialog.show()
            return
        }
        runCatching { Updater.install(activity, file) }
            .onSuccess { onStarted() }
            .onFailure { toast(activity, tr("установщик не открылся: {}", it.message ?: it.javaClass.simpleName)) }
    }

    private fun toast(activity: AppCompatActivity, text: String) =
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
