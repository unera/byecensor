#!/bin/sh
# Проверка готового APK перед публикацией.
#
# Зачем: 0.8.4 уехала в релиз без ядра. Ядро (libxray.so) в репозитории не лежит, его
# ставит scripts/fetch-core.sh, и сборка, запущенная без него, проходила молча — APK
# выходил 6,3 МБ вместо 22, а приложение на телефоне отвечало «нет ядра». Gradle теперь
# такую сборку не делает, но приложенный к релизу файл никто не проверял — этот скрипт
# и есть та проверка.
#
#   scripts/check-apk.sh [путь к apk]
#
# По умолчанию берёт release-сборку. Выходит с кодом 1, если в APK нет ядра,
# клиентов (mieru, naive, sing-box, fdpass) или подписи.
set -eu

APK=${1:-app/build/outputs/apk/release/app-release.apk}
[ -f "$APK" ] || { echo "нет файла: $APK" >&2; exit 1; }

fail() { echo "ОШИБКА: $*" >&2; exit 1; }

SIZE=$(wc -c < "$APK")
echo "файл:       $APK"
echo "размер:     $SIZE байт"

# 1. Ядро. Без него приложение не работает вовсе — это главная проверка.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libxray.so' \
  || fail "в APK нет lib/arm64-v8a/libxray.so — собрано без scripts/fetch-core.sh"

# 1б. Клиент mieru. Без него работают все профили, кроме mieru, и молча — поэтому проверяем
#     файл так же строго: релиз без второго движка не должен уехать незамеченным.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libmieru.so' \
  || fail "в APK нет lib/arm64-v8a/libmieru.so — собрано без scripts/fetch-mieru.sh"

# 1в. Мелочь в 5 КБ, без которой tun-режим не работает: снятие close-on-exec с дескриптора.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libfdpass.so' \
  || fail "в APK нет lib/arm64-v8a/libfdpass.so — собрано без scripts/build-fdpass.sh"

# 1г. Клиент naive. Так же обязателен, как mieru: без него профиль naive молча не работает.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libnaive.so' \
  || fail "в APK нет lib/arm64-v8a/libnaive.so — собрано без scripts/fetch-naive.sh или make naive"

# 1д. Клиент sing-box: Hysteria2 и TUIC через QUIC, той же схемой, что mieru и naive — свой
#     процесс на телефоне, ядро несёт трафик в его SOCKS.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libsingbox.so' \
  || fail "в APK нет lib/arm64-v8a/libsingbox.so — собрано без scripts/fetch-singbox.sh"

# 1е. Клиент awgsocks: AmneziaWG (userspace netstack) через SOCKS5.
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libawgsocks.so' \
  || fail "в APK нет lib/arm64-v8a/libawgsocks.so — собрано без scripts/fetch-awgsocks.sh"

# 1ж. Клиент byedpi: локальный обход DPI (SOCKS на loopback, без сервера).
unzip -l "$APK" 2>/dev/null | grep -q 'lib/arm64-v8a/libbyedpi.so' \
  || fail "в APK нет lib/arm64-v8a/libbyedpi.so — собрано без scripts/fetch-byedpi.sh"

# 3. Объём: с ядром и клиентом mieru APK весит около 38 МБ, без ядра — около 6. Ловим и
#    случай, когда бинарь есть, но пустой (оборванная закачка).
[ "$SIZE" -gt 25000000 ] || fail "APK подозрительно мал: $SIZE байт (с двумя движками ожидается ~31 МБ)"

# 4. Подпись и название — через build-tools, если они есть.
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
TOOLS=$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)
if [ -n "$TOOLS" ] && [ -x "$TOOLS/aapt2" ]; then
  LABEL=$("$TOOLS/aapt2" dump badging "$APK" 2>/dev/null | sed -n "s/^application-label:'\(.*\)'/\1/p" | head -1)
  VERSION=$("$TOOLS/aapt2" dump badging "$APK" 2>/dev/null | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)
  echo "название:   ${LABEL:-?}"
  echo "версия:     ${VERSION:-?}"
  if [ -x "$TOOLS/apksigner" ]; then
    "$TOOLS/apksigner" verify "$APK" 2>/dev/null \
      || fail "APK не подписан (или подпись битая) — ставить его нельзя"
    echo "подпись:    проверена"
  fi
else
  echo "название:   (нет aapt2 — пропускаю)"
fi

echo "ок: ядро и клиенты на месте"
