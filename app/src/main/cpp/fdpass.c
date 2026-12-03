/*
 * One function: make a file descriptor survive exec.
 *
 * Java cannot do this. Every descriptor the Java side hands out — and every descriptor it dups —
 * comes with FD_CLOEXEC set, so the kernel closes it the moment the proxy kernel is started with
 * execve, and the kernel then says "bad file descriptor" about a number that no longer means
 * anything. VpnService's own descriptor is the same story.
 *
 * So the flag is cleared here, in C, right before the process is started. Ten lines of C are a much
 * smaller price than moving tun2socks into the app.
 */
#include <jni.h>
#include <fcntl.h>

JNIEXPORT jboolean JNICALL
Java_ru_uvw_byecensor_FdClear_clearNative(JNIEnv *env, jobject thiz, jint fd) {
    (void) env;
    (void) thiz;
    int flags = fcntl((int) fd, F_GETFD);
    if (flags < 0) {
        return JNI_FALSE;
    }
    if (fcntl((int) fd, F_SETFD, flags & ~FD_CLOEXEC) < 0) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}
