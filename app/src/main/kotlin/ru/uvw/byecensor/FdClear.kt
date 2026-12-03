package ru.uvw.byecensor

/**
 * The one native call in this app: clear close-on-exec on a descriptor.
 *
 * The tun interface belongs to the app, and the kernel that has to read it runs as a child process.
 * Java sets FD_CLOEXEC on every descriptor it hands out, so without this the child is told "use
 * descriptor 173" and finds nothing there — which is exactly the `bad file descriptor` the kernel
 * printed. Ten lines of C beat moving tun2socks into the app; if the descriptor still does not
 * survive the start, that move becomes the remaining option.
 */
object FdClear {
    @Volatile private var broken = false

    /**
     * @returns true when the descriptor is known to survive the next exec. False means the caller
     *   should not pretend the tunnel works — the kernel will fail to open it.
     */
    fun clear(fd: Int): Boolean {
        if (broken) return false
        return runCatching {
            if (!loaded) {
                System.loadLibrary("fdpass")
                loaded = true
            }
            clearNative(fd)
        }.getOrElse {
            broken = true
            ProxyService.State.log("нет libfdpass.so: дескриптор tun не переживёт запуск ядра (${it.message})")
            false
        }
    }

    @Volatile private var loaded = false

    private external fun clearNative(fd: Int): Boolean
}
