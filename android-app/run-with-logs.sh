#!/usr/bin/env bash
# Install debug build, open the app, then stream logcat for this process.
# Stop logging with Ctrl+C (not Ctrl+Z).

set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

SDK=""
if [[ -f local.properties ]] && grep -q '^sdk.dir=' local.properties; then
  SDK="$(grep '^sdk.dir=' local.properties | cut -d= -f2-)"
fi
if [[ -z "${SDK:-}" ]]; then
  SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
fi
export PATH="$SDK/platform-tools:$PATH"

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found. Install Platform-Tools or set sdk.dir in local.properties / ANDROID_HOME."
  exit 1
fi

# macOS / Linux available space in MiB on the volume that holds the project.
free_mib() {
  df -m "$ROOT" 2>/dev/null | awk 'NR==2 {print $4}'
}

# Corrupt kotlin-dsl / jars-9 / R.jar after "No space left" leaves Gradle pointing at missing classes.
heal_gradle_script_cache() {
  echo ">>> Healing corrupt Gradle kotlin-dsl / jars / app build cache…"
  ./gradlew --stop >/dev/null 2>&1 || true
  rm -rf "$HOME/.gradle/caches/jars-9"
  rm -rf "$HOME/.gradle/caches/8.2/kotlin-dsl"
  rm -rf "$HOME/.gradle/caches/8.2/scripts"
  rm -rf "$HOME/.gradle/caches/8.2/scripts-remapped"
  rm -rf "$HOME/.gradle/caches/8.2/fileHashes"
  rm -rf "$ROOT/.gradle"
  rm -rf "$ROOT/app/build"
  rm -rf "$ROOT/build"
  find "$HOME/.gradle/caches" -name '*.lock' -delete 2>/dev/null || true
}

looks_like_corrupt_build_cache() {
  local log="$1"
  grep -qE 'Failed to load compiled script from classpath|Failed to create Jar file|kotlin-dsl/scripts|Could not read class:.*R\.jar|NoSuchFileException:.*R\.jar|KotlinFrontEndException|Internal compiler error' "$log"
}

FREE_MIB="$(free_mib || echo 0)"
if [[ "${FREE_MIB:-0}" -lt 2048 ]]; then
  echo ">>> WARNING: only ~${FREE_MIB} MiB free on disk."
  echo ">>> Android builds need ~2–4 GiB free or Gradle caches corrupt and this error repeats."
  echo ">>> Free space, then re-run. Continuing anyway…"
fi

INSTALL_LOG="$(mktemp)"
trap 'rm -f "$INSTALL_LOG"' EXIT

echo ">>> Stopping old Gradle daemons…"
./gradlew --stop >/dev/null 2>&1 || true

echo ">>> Installing…"
set +e
./gradlew installDebug 2>&1 | tee "$INSTALL_LOG"
INSTALL_RC=${PIPESTATUS[0]}
set -e

# One automatic heal+retry for corrupt caches (kotlin-dsl / missing R.jar after low disk).
if [[ "$INSTALL_RC" -ne 0 ]] && looks_like_corrupt_build_cache "$INSTALL_LOG"; then
  heal_gradle_script_cache
  echo ">>> Retrying install after cache heal…"
  set +e
  ./gradlew installDebug 2>&1 | tee "$INSTALL_LOG"
  INSTALL_RC=${PIPESTATUS[0]}
  set -e
fi

if [[ "$INSTALL_RC" -ne 0 ]]; then
  if grep -q 'INSTALL_FAILED_UPDATE_INCOMPATIBLE' "$INSTALL_LOG" &&
    adb shell pm path com.sarif.auto >/dev/null 2>&1; then
    echo ">>> Release APK on phone — debug cannot update it. Uninstalling com.sarif.auto…"
    adb uninstall com.sarif.auto
    echo ">>> Retrying install…"
    ./gradlew installDebug
  else
    echo ">>> Install failed. App was NOT uninstalled."
    if grep -q 'UNAUTHORIZED' "$INSTALL_LOG" || adb devices 2>/dev/null | grep -q 'unauthorized'; then
      echo ""
      echo ">>> Phone is connected but USB debugging is NOT authorized."
      echo ">>> On the phone:"
      echo ">>>   1. Unlock the screen"
      echo ">>>   2. Unplug USB, plug back in"
      echo ">>>   3. Tap Allow on \"Allow USB debugging?\" (check Always allow)"
      echo ">>> Then run: adb devices   (should show \"device\", not \"unauthorized\")"
      echo ">>> If no popup: Settings → Developer options → Revoke USB debugging authorizations, replug USB"
    elif looks_like_corrupt_build_cache "$INSTALL_LOG" || grep -qE 'daemon addresses registry|No space left' "$INSTALL_LOG"; then
      echo ">>> Root cause is usually full disk → corrupt ~/.gradle / app/build caches."
      echo ">>> Free at least 3–4 GiB, then run: ./gradlew --stop && ./run-with-logs.sh"
    elif grep -qE 'No online devices found|No connected devices' "$INSTALL_LOG"; then
      echo ">>> No phone or emulator connected."
      echo ">>> Physical phone: USB cable + USB debugging + tap Allow on the phone."
      echo ">>> Emulator: Android Studio → Device Manager → start an AVD, or run:"
      echo ">>>   emulator -avd Pixel_7_API &"
      echo ">>> Then: adb devices   (must show one line ending in \"device\")"
    fi
    exit "$INSTALL_RC"
  fi
fi

echo ">>> Launching app (SplashActivity)…"
adb shell am start -n com.sarif.auto/.SplashActivity

sleep 1
PID="$(adb shell pidof com.sarif.auto 2>/dev/null | tr -d '\r' || true)"
adb logcat -c

if [[ -n "$PID" ]]; then
  echo ">>> logcat for com.sarif.auto (pid $PID). Ctrl+C to stop."
  adb logcat --pid="$PID"
else
  echo ">>> Could not read pid yet; streaming logcat filtered by 'sarif'. Ctrl+C to stop."
  adb logcat | grep -i --line-buffered sarif
fi
