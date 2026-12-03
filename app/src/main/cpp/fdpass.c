/*
 * Starting the proxy kernel ourselves, so a descriptor can be handed to it.
 *
 * Java cannot do this. The tun interface belongs to the app — VpnService made it — and the kernel
 * that has to read it runs as a child process. Java's process launcher gives the child stdio and
 * nothing else: descriptors are close-on-exec, and clearing that flag is not enough, because the
 * launcher closes them anyway (measured: the kernel still answered "bad file descriptor").
 *
 * So the child is started here: fork, put the interface descriptor at a known number with dup2
 * (which also drops close-on-exec), send the kernel's output to a file the app can read, and exec.
 * The kernel is told the number through XRAY_TUN_FD, as it expects on Android.
 */
#include <jni.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

/** The number the interface descriptor gets in the child. Fixed, so the kernel can be told it. */
#define TUN_FD_IN_CHILD 3

/** Free a string array built from a Java one. */
static void free_array(char **array, int count) {
    if (array == NULL) {
        return;
    }
    for (int i = 0; i < count; i++) {
        free(array[i]);
    }
    free(array);
}

/** Copy a Java string array into a NULL-terminated C array of malloc'ed strings. */
static char **to_array(JNIEnv *env, jobjectArray source, int *count) {
    *count = source == NULL ? 0 : (*env)->GetArrayLength(env, source);
    char **array = calloc((size_t) *count + 1, sizeof(char *));
    if (array == NULL) {
        return NULL;
    }
    for (int i = 0; i < *count; i++) {
        jstring item = (jstring) (*env)->GetObjectArrayElement(env, source, i);
        const char *utf = (*env)->GetStringUTFChars(env, item, NULL);
        array[i] = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, item, utf);
        (*env)->DeleteLocalRef(env, item);
    }
    return array;
}

/**
 * Start a process that inherits one extra descriptor, with its output going to a file.
 *
 * @returns the child's pid, or a negative errno (or -1) when it could not be started.
 */
JNIEXPORT jint JNICALL
Java_ru_uvw_byecensor_FdClear_spawnNative(JNIEnv *env, jobject thiz,
                                          jstring path, jobjectArray args,
                                          jobjectArray environment, jint tunFd,
                                          jstring logPath) {
    (void) thiz;
    jint result = -1;

    const char *pathUtf = (*env)->GetStringUTFChars(env, path, NULL);
    char *pathCopy = strdup(pathUtf);
    (*env)->ReleaseStringUTFChars(env, path, pathUtf);

    const char *logUtf = (*env)->GetStringUTFChars(env, logPath, NULL);
    char *logCopy = strdup(logUtf);
    (*env)->ReleaseStringUTFChars(env, logPath, logUtf);

    int argCount = 0;
    int envCount = 0;
    char **argv = to_array(env, args, &argCount);
    char **envp = to_array(env, environment, &envCount);
    if (pathCopy == NULL || logCopy == NULL || argv == NULL || envp == NULL) {
        goto done;
    }

    // opened before the fork: the child may not call malloc or stdio
    int logFd = open(logCopy, O_WRONLY | O_CREAT | O_APPEND, 0600);
    if (logFd < 0) {
        result = -2;
        goto done;
    }

    pid_t pid = fork();
    if (pid == 0) {
        // child: only async-signal-safe calls from here on
        dup2(logFd, STDOUT_FILENO);
        dup2(logFd, STDERR_FILENO);
        if (tunFd >= 0) {
            if (dup2((int) tunFd, TUN_FD_IN_CHILD) < 0) {
                _exit(126);
            }
            // dup2 already drops close-on-exec; say it anyway, this is the whole point
            fcntl(TUN_FD_IN_CHILD, F_SETFD, 0);
        }
        if (logFd > STDERR_FILENO) {
            close(logFd);
        }
        // Everything else this process has open — the SOCKS listener, the front port, the journal
        // door, the previous kernel's log — would otherwise stay bound in the child for as long as
        // it lives, and a port that is held by two processes is a port that cannot be rebound.
        for (int fd = STDERR_FILENO + 1; fd < 256; fd++) {
            if (tunFd >= 0 && fd == TUN_FD_IN_CHILD) continue;
            close(fd);
        }
        execve(pathCopy, argv, envp);
        _exit(127);
    }

    close(logFd);
    result = pid > 0 ? (jint) pid : -1;

done:
    free(pathCopy);
    free(logCopy);
    free_array(argv, argCount);
    free_array(envp, envCount);
    return result;
}

/**
 * Collect a child that has exited, so it does not stay as a zombie.
 *
 * fork() makes us the parent, and a parent that never waits leaves a corpse in the process table
 * for as long as it lives. The service waits up to two seconds for the kernel to go on its own, so
 * this is called right after the kill.
 *
 * @returns the pid that was collected, or -1 when there was nothing to collect yet.
 */
JNIEXPORT jint JNICALL
Java_ru_uvw_byecensor_FdClear_reapNative(JNIEnv *env, jobject thiz, jint pid) {
    (void) env;
    (void) thiz;
    int status = 0;
    pid_t result = waitpid((pid_t) pid, &status, WNOHANG);
    return (jint) result;
}
