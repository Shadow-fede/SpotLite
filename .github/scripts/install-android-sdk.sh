#!/usr/bin/env bash
# Installa nel SDK preinstallato del runner la piattaforma API 37 e i build-tools.
# In caso di errore pubblica le ultime righe del log come annotazione (visibili anche senza login).
set -uo pipefail

LOG="$RUNNER_TEMP/android-sdk.log"
: > "$LOG"

fail() {
  local msg
  msg=$(tail -n 60 "$LOG" | tr -d '\r' | sed 's/%/%25/g' | sed ':a;N;$!ba;s/\n/%0A/g')
  echo "::error title=Installazione Android SDK fallita::$1%0A$msg"
  exit 1
}

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$SDK" ] || fail "ANDROID_HOME non impostato"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
[ -x "$SDKMANAGER" ] || SDKMANAGER=$(ls -d "$SDK"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | sort -V | tail -n1)
[ -x "$SDKMANAGER" ] || fail "sdkmanager non trovato in $SDK/cmdline-tools"

# sdkmanager gira sul JDK 17 preinstallato del runner (il JDK 25 serve solo a Gradle)
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"
{
  echo "SDK=$SDK"
  echo "sdkmanager=$SDKMANAGER"
  "$JAVA_HOME/bin/java" -version 2>&1
  echo "cmdline-tools: $("$SDKMANAGER" --version 2>&1)"
} >> "$LOG" 2>&1

yes 2>/dev/null | "$SDKMANAGER" --licenses >> "$LOG" 2>&1 || true

"$SDKMANAGER" --install "platform-tools" "build-tools;34.0.0" "build-tools;36.0.0" >> "$LOG" 2>&1 \
  || fail "installazione platform-tools/build-tools"

# La piattaforma API 37 compare come "android-37" o "android-37.0" a seconda del canale
if ! "$SDKMANAGER" --install "platforms;android-37" >> "$LOG" 2>&1 || [ ! -f "$SDK/platforms/android-37/android.jar" ]; then
  echo "--- piattaforme disponibili ---" >> "$LOG"
  "$SDKMANAGER" --list 2>/dev/null | grep -E "platforms;android-3[5-9]" >> "$LOG" 2>&1 || true
  "$SDKMANAGER" --install "platforms;android-37.0" >> "$LOG" 2>&1 || fail "piattaforma API 37 non installabile"
  # AGP 8.6 cerca platforms/android-37: espone la 37.0 con quel nome
  if [ ! -f "$SDK/platforms/android-37/android.jar" ] && [ -d "$SDK/platforms/android-37.0" ]; then
    ln -sfn "$SDK/platforms/android-37.0" "$SDK/platforms/android-37"
  fi
fi
[ -f "$SDK/platforms/android-37/android.jar" ] || fail "android.jar dell'API 37 mancante"

echo "sdk.dir=$SDK" > local.properties
cat "$LOG"
echo "::notice title=Android SDK::$(grep -o 'path="[^"]*"' "$SDK/platforms/android-37/package.xml" | head -n1) - $(tail -n1 <<< "$("$SDKMANAGER" --version 2>&1)")"
echo "Android SDK pronto."
