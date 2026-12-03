#!/bin/sh
# Put the mieru client where the build expects it.
#
# The binary ships as libmieru.so for the same reason the kernel ships as libxray.so: since
# Android 10 an app may not execute a file from its own data directory, and the native library
# directory is the one place it may run from. mieru publishes an Android arm64 build of its own,
# so nothing is compiled here — the archive is fetched and its checksum verified.
#
# The client is not a library: the app starts it as a process next to the kernel and points xray's
# uplink at the SOCKS door it opens on loopback.
set -eu

for tool in curl tar sha256sum; do
  command -v "$tool" > /dev/null || { echo "нужен $tool" >&2; exit 1; }
done

VERSION="${MIERU_VERSION:-3.40.0}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
TARGET="$HERE/app/src/main/jniLibs/arm64-v8a"

mkdir -p "$TARGET"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

ARCHIVE="mieru_${VERSION}_android_arm64.tar.gz"
BASE="https://github.com/enfein/mieru/releases/download/v${VERSION}"

echo "downloading mieru $VERSION for android-arm64"
curl -fsSL -o "$WORK/$ARCHIVE" "$BASE/$ARCHIVE"
# сверяем архив с опубликованной контрольной суммой: это security-инструмент, а не игрушка
curl -fsSL -o "$WORK/$ARCHIVE.sha256.txt" "$BASE/$ARCHIVE.sha256.txt"
EXPECTED="$(cut -d' ' -f1 < "$WORK/$ARCHIVE.sha256.txt" | tr -d ' \r')"
ACTUAL="$(sha256sum "$WORK/$ARCHIVE" | cut -d' ' -f1)"
[ "$EXPECTED" = "$ACTUAL" ] || { echo "контрольная сумма не совпала: $ACTUAL != $EXPECTED" >&2; exit 1; }

tar -xzf "$WORK/$ARCHIVE" -C "$WORK"
cp "$WORK/mieru" "$TARGET/libmieru.so"
chmod +x "$TARGET/libmieru.so"

echo "ready: $TARGET/libmieru.so"
