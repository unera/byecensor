#!/bin/sh
# Build the one native piece the app has: a function that clears FD_CLOEXEC.
#
# Why it exists: the tun descriptor belongs to the app, but the kernel runs as a child process, and
# Java marks every descriptor it hands out close-on-exec. Without this the kernel is started with a
# number that points at nothing and fails with "bad file descriptor".
#
# Built outside Gradle on purpose: the project already puts the kernel and the mieru client into
# jniLibs as plain files, and pulling the SDK's CMake into the build for ten lines of C would be a
# dependency for nothing. The NDK alone is enough.
set -eu

HERE="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] && [ -n "$SDK" ]; then
  NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)"
fi
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "нужен Android NDK (ANDROID_NDK_HOME или \$ANDROID_HOME/ndk)" >&2; exit 1; }

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
[ -d "$TOOLCHAIN" ] || TOOLCHAIN="$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -1)"
CC="$TOOLCHAIN/bin/aarch64-linux-android33-clang"
[ -x "$CC" ] || { echo "нет компилятора: $CC" >&2; exit 1; }

TARGET="$HERE/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$TARGET"

"$CC" -shared -fPIC -O2 -Wl,-soname,libfdpass.so \
  -o "$TARGET/libfdpass.so" "$HERE/app/src/main/cpp/fdpass.c"

echo "ready: $TARGET/libfdpass.so"
