#!/bin/sh
# Build the byedpi client (DPI-bypass local SOCKS proxy) and put it where the build expects it.
#
# ByeDPI is not a tunnel: it takes the traffic xray hands it through a loopback SOCKS door and
# desyncs the first packets of TLS/HTTP handshakes, so the provider's DPI does not recognise the
# domain. The exit stays this phone's own address — no server is involved. Shipped as
# libbyedpi.so for the same reason as the other clients: since Android 10 an app may execute files
# only from the native library directory.
set -eu

for tool in curl tar sha256sum; do
  command -v "$tool" > /dev/null || { echo "нужен $tool" >&2; exit 1; }
done

# pinned commit 97bdf6b4735ae0d004bed76aee4af0372cd55ab7 (byedpi 17.3), upstream has no release tags
COMMIT="97bdf6b4735ae0d004bed76aee4af0372cd55ab7"
SHA256="7dae0cdeb2425ed51f66493446478d1c131c80e77c831f21a57f0c078ee7c1e4"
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
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "downloading byedpi $COMMIT sources"
curl -fsSL -o "$WORK/byedpi.tar.gz" \
  "https://github.com/hufrea/byedpi/archive/$COMMIT.tar.gz"
ACTUAL="$(sha256sum "$WORK/byedpi.tar.gz" | cut -d' ' -f1)"
[ "$SHA256" = "$ACTUAL" ] || { echo "контрольная сумма не совпала: $ACTUAL != $SHA256" >&2; exit 1; }
tar -xzf "$WORK/byedpi.tar.gz" -C "$WORK"

echo "building byedpi for android-arm64"
cd "$WORK/byedpi-$COMMIT"
"$CC" -std=c99 -O2 -D_DEFAULT_SOURCE -I. \
  -o "$TARGET/libbyedpi.so" \
  main.c conev.c desync.c extend.c mpool.c packets.c proxy.c \
  "$HERE/app/src/main/cpp/byedpi_daemon.c"
chmod +x "$TARGET/libbyedpi.so"

echo "ready: $TARGET/libbyedpi.so"
