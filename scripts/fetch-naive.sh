#!/bin/sh
# Put the naive client where the build expects it.
#
# The binary ships as libnaive.so for the same reason the kernel and mieru do: since Android 10
# an app may not execute a file from its own data directory, and the native library directory is
# the one place it may run from. Upstream publishes the Android client as a plugin APK for the
# clients that embed it (naiveproxy-plugin-<version>-arm64-v8a.apk), with the binary inside at
# lib/arm64-v8a/libnaive.so — so the archive is fetched, its checksum verified, and the file
# taken out of it. Nothing is compiled here.
#
# The client is not a library: the app starts it as a process next to the kernel and points xray's
# uplink at the SOCKS door it opens on loopback.
set -eu

for tool in curl unzip sha256sum; do
  command -v "$tool" > /dev/null || { echo "нужен $tool" >&2; exit 1; }
done

VERSION="${NAIVE_VERSION:-v154.0.8037.49-5}"
# sha256 of the plugin APK, as GitHub publishes it on the release asset
SHA256="3a532e6894d87c1fca5c527d3598892627829c76cb5b75ed831555f384841bd0"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="$HERE/app/src/main/jniLibs/arm64-v8a"
ASSET="naiveproxy-plugin-${VERSION#v}-arm64-v8a.apk"

mkdir -p "$TARGET"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "downloading naive $VERSION for android-arm64"
curl -fsSL -o "$WORK/$ASSET" \
  "https://github.com/klzgrad/naiveproxy/releases/download/$VERSION/$ASSET"
# сверяем по опубликованному хешу: это security-инструмент, а не игрушка
ACTUAL="$(sha256sum "$WORK/$ASSET" | cut -d' ' -f1)"
[ "$SHA256" = "$ACTUAL" ] || { echo "контрольная сумма не совпала: $ACTUAL != $SHA256" >&2; exit 1; }

unzip -q -o "$WORK/$ASSET" lib/arm64-v8a/libnaive.so -d "$WORK"
cp "$WORK/lib/arm64-v8a/libnaive.so" "$TARGET/libnaive.so"
chmod +x "$TARGET/libnaive.so"

echo "ready: $TARGET/libnaive.so"
