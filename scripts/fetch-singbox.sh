#!/bin/sh
# Build the sing-box client and put it where the build expects it.
#
# Hysteria2 and TUIC both ride QUIC with TLS, and the xray kernel cannot dial either of them: like
# mieru and naive they are a client process, shipped as libsingbox.so because since Android 10 an
# app may execute files only from the native library directory. The app starts it and points xray's
# uplink at the SOCKS door it opens on loopback; routing stays in xray.
#
# Built from source with the NDK clang, the same way the kernel and mieru are: cgo is what makes
# the Go resolver ask Android's netd instead of reading a resolv.conf that is not there. Only the
# `with_quic` tag is on — without it sing-box has no hysteria2/tuic outbound at all, and everything
# else it could do would just add weight to the APK.
set -eu

for tool in curl tar sha256sum go; do
  command -v "$tool" > /dev/null || { echo "нужен $tool" >&2; exit 1; }
done

VERSION="${SINGBOX_VERSION:-1.14.10}"
# sha256 of the upstream source archive for the tag above
SHA256="c7c296e8fd4dea034a05faf1e6b745bf7fb3575558fdf8c76924e9113a8b7056"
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

echo "downloading sing-box $VERSION sources"
curl -fsSL -o "$WORK/sing-box.tar.gz" \
  "https://github.com/SagerNet/sing-box/archive/refs/tags/v$VERSION.tar.gz"
ACTUAL="$(sha256sum "$WORK/sing-box.tar.gz" | cut -d' ' -f1)"
[ "$SHA256" = "$ACTUAL" ] || { echo "контрольная сумма не совпала: $ACTUAL != $SHA256" >&2; exit 1; }
tar -xzf "$WORK/sing-box.tar.gz" -C "$WORK"

echo "building sing-box $VERSION for android-arm64 (with_quic)"
cd "$WORK/sing-box-$VERSION"
GOOS=android GOARCH=arm64 CGO_ENABLED=1 CC="$CC" \
  go build -trimpath -buildvcs=false -tags "with_quic" -ldflags "-s -w" \
  -o "$TARGET/libsingbox.so" ./cmd/sing-box
chmod +x "$TARGET/libsingbox.so"

echo "ready: $TARGET/libsingbox.so"
