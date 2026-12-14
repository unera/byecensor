package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.system.Os
import java.io.File

/**
 * The one native piece of this app: starting the kernel with a descriptor it must inherit.
 *
 * The tun interface belongs to the app, and the kernel that reads it is a child process. Java's
 * process launcher gives a child stdio and nothing else — descriptors are close-on-exec and the
 * launcher closes them regardless (measured: the kernel answered "bad file descriptor" even after
 * the flag was cleared). So the child is forked here, the interface descriptor is put at a fixed
 * number with dup2, and the kernel is told that number through XRAY_TUN_FD.
 *
 * Sixty lines of C beat moving tun2socks into the app; if this still does not work, that move is
 * the remaining option.
 */
object FdClear {
    /** A kernel started by [spawn]: its pid, and the file it writes its output to. */
    class Spawned(val pid: Int, val log: File)

    @Volatile private var broken = false
    @Volatile private var loaded = false

    private const val TUN_FD_IN_CHILD = 3

    /**
     * Start [path] with [args], giving it [tunFd] as descriptor 3 when it is not negative.
     *
     * @returns null when the native part is missing or the child could not be started.
     */
    fun spawn(
        path: String,
        args: List<String>,
        environment: Map<String, String>,
        tunFd: Int,
        log: File,
    ): Spawned? {
        if (!load()) return null
        val argv = (listOf(path) + args).toTypedArray()
        val env = environment.map { "${it.key}=${it.value}" }.toTypedArray()
        val pid = runCatching { spawnNative(path, argv, env, tunFd, log.absolutePath) }
            .getOrElse {
                broken = true
                ProxyService.State.log(tr("нет libfdpass.so: ядро не запустить ({})", it.message))
                return null
            }
        return if (pid > 0) Spawned(pid, log) else null
    }

    /**
     * Is the process actually working — not merely a corpse we have not buried?
     *
     * `kill(pid, 0)` answers "yes" for a zombie: the process is gone, the entry stays until its
     * parent reaps it, and this app never reaps (there is no public waitpid). That lie made the
     * service believe its kernel was alive while the ports stayed shut, and the watchdog restarted
     * it again and again. `/proc/<pid>/stat` names the state, and "Z" is the one that matters.
     */
    fun alive(pid: Int): Boolean {
        if (pid <= 0) return false
        val state = runCatching {
            java.io.File("/proc/$pid/stat").readText()
                .substringAfterLast(") ")
                .substringBefore(' ')
        }.getOrNull()
        if (state != null) return state != "Z"
        return runCatching {
            Os.kill(pid, 0)
            true
        }.getOrDefault(false)
    }

    /**
     * Collect an exited child so it does not stay a zombie.
     *
     * Non-blocking: right after the kill there is usually nothing to collect yet, and the next
     * restart collects the previous corpse.
     */
    fun reap(pid: Int) {
        if (pid <= 0) return
        runCatching { reapNative(pid) }
    }

    /** Stop it the way a person would: a signal, then the caller waits for the port to go. */
    fun kill(pid: Int) {
        if (pid <= 0) return
        runCatching { Os.kill(pid, android.system.OsConstants.SIGTERM) }
    }

    /** The number the kernel is told to read the interface from. */
    val tunFdInChild: Int get() = TUN_FD_IN_CHILD

    private fun load(): Boolean {
        if (broken) return false
        if (loaded) return true
        return runCatching {
            System.loadLibrary("fdpass")
            loaded = true
            true
        }.getOrElse {
            broken = true
            ProxyService.State.log(tr("libfdpass.so не загрузилась: {}", it.message))
            false
        }
    }

    private external fun reapNative(pid: Int): Int

    private external fun spawnNative(
        path: String,
        args: Array<String>,
        environment: Array<String>,
        tunFd: Int,
        logPath: String,
    ): Int
}
