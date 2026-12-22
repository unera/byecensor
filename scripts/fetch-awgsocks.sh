#!/bin/sh
# Build the awgsocks client (AmneziaWG over a userspace TCP/IP stack, exposed as SOCKS5) and put
# it where the build expects it.
#
# AmneziaWG is a WireGuard-profile tunnel, not a proxy: the client is a device + a userspace
# TCP/IP stack (amneziawg-go/tun/netstack, gVisor) + a small SOCKS5 server. No TUN device and no
# VpnService — the app starts it like the other local clients and xray dials its loopback door.
set -eu

command -v go > /dev/null || { echo "нужен go" >&2; exit 1; }

HERE="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="$HERE/app/src/main/jniLibs/arm64-v8a"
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

mkdir -p "$TARGET"
cd "$HERE/third_party/awgsocks"
echo "building awgsocks for android-arm64"
GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC="$CC" \
  go build -trimpath -buildvcs=false -ldflags "-s -w" -o "$TARGET/libawgsocks.so" .
chmod +x "$TARGET/libawgsocks.so"
echo "ready: $TARGET/libawgsocks.so"
