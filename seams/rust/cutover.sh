#!/usr/bin/env bash
# Interactive cutover guide for PureRustGameSpace (Xiaomi 11T / agate, arm64-v8a)
# Run with Git Bash, WSL, or any POSIX bash shell:
#   bash seams/rust/cutover.sh
#
# Original reference app remains untouched at:
#   C:\Users\Administrator\Documents\Rework_Game_Space_Lite

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SEAMS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$SEAMS_DIR/.." && pwd)"
APP_CRATE_DIR="$SCRIPT_DIR/app"
APK_PATH="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"
JNI_LIB_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
ORIGINAL_REF_DIR="${ORIGINAL_REF_DIR:-/c/Users/Administrator/Documents/Rework_Game_Space_Lite}"
PKG="com.agate.gamebooster"
BACKUP_DIR="$ROOT_DIR/.cutover-backup-$(date +%Y%m%d-%H%M%S)"

pause() {
    printf "\nPress Enter to continue (or Ctrl+C to stop safely)... "
    read -r _
}

section() {
    printf "\n========================================================================\n"
    printf "  %s\n" "$1"
    printf "========================================================================\n"
}

section "PureRustGameSpace Cutover Assistant (Xiaomi 11T / agate)"
cat <<EOF
This script walks through the user-only device cutover steps one by one:
  1. Local pre-flight verification (8,929-case pure-Rust replay + APK artifacts)
  2. Connect Xiaomi 11T (agate) via ADB and back up any existing $PKG install
  3. Install PureRustGameSpace APK and verify arm64-v8a Rust native binaries
  4. Grant root in Magisk / KernelSU / APatch and run live smoke checks
  5. Final cutover / rollback guidance (Rework_Game_Space_Lite stays untouched)

Workspace : $ROOT_DIR
APK       : $APK_PATH
Reference : $ORIGINAL_REF_DIR
EOF
pause

# ---------------------------------------------------------------------------
section "Step 1/5: Local Pre-Flight Verification"
# ---------------------------------------------------------------------------
echo "Running pure-Rust 8,929-case CI replay suite in $APP_CRATE_DIR ..."
(cd "$APP_CRATE_DIR" && cargo test)

echo ""
echo "Checking built Android artifacts..."
for artifact in \
    "$APK_PATH" \
    "$JNI_LIB_DIR/libgamespace_agate.so" \
    "$JNI_LIB_DIR/libgamespace_cli.so"; do
    if [[ ! -f "$artifact" ]]; then
        echo "ERROR: Missing artifact: $artifact"
        echo "Rebuild with: .\\gradlew.bat assembleDebug --no-daemon"
        exit 1
    fi
    ls -lh "$artifact"
done

echo ""
echo "Rollback note: Nothing on your device has been modified yet."
pause

# ---------------------------------------------------------------------------
section "Step 2/5: Connect Xiaomi 11T (agate) & Backup Existing Install"
# ---------------------------------------------------------------------------
cat <<EOF
What to do:
  1. Connect your Xiaomi 11T (agate) via USB and unlock the screen.
  2. Ensure USB Debugging is enabled in Developer Options and accept the RSA prompt.
EOF
pause

if ! command -v adb >/dev/null 2>&1; then
    echo "ERROR: 'adb' not found on PATH."
    echo "Add Android platform-tools to PATH, e.g.:"
    echo "  export PATH=\"/c/Users/Administrator/AppData/Local/android-build-env/sdk/platform-tools:\$PATH\""
    exit 1
fi

adb devices -l
DEVICE_MODEL="$(adb shell getprop ro.product.device 2>/dev/null | tr -d '\r\n' || true)"
DEVICE_ABI="$(adb shell getprop ro.product.cpu.abi 2>/dev/null | tr -d '\r\n' || true)"
echo "Detected device: ${DEVICE_MODEL:-unknown} (ABI: ${DEVICE_ABI:-unknown})"

if [[ "$DEVICE_ABI" != "arm64-v8a" ]]; then
    echo "WARNING: Expected arm64-v8a device (agate), detected '${DEVICE_ABI:-unknown}'."
fi

EXISTING_APK="$(adb shell pm path "$PKG" 2>/dev/null | head -n 1 | sed 's/^package://' | tr -d '\r\n' || true)"
if [[ -n "$EXISTING_APK" ]]; then
    mkdir -p "$BACKUP_DIR"
    echo "Existing $PKG detected at: $EXISTING_APK"
    echo "Pulling rollback backup to: $BACKUP_DIR/previous-base.apk"
    adb pull "$EXISTING_APK" "$BACKUP_DIR/previous-base.apk"
    echo "Rollback command at any later step:"
    echo "  adb install -r -d \"$BACKUP_DIR/previous-base.apk\""
else
    echo "No previous $PKG installation detected on device."
fi
echo "You can also rebuild the untouched original anytime from: $ORIGINAL_REF_DIR"
pause

# ---------------------------------------------------------------------------
section "Step 3/5: Install PureRustGameSpace APK & Verify Native .so Health"
# ---------------------------------------------------------------------------
echo "Installing $APK_PATH onto connected device..."
adb install -r "$APK_PATH"

echo ""
echo "Verifying installed package and extracted arm64-v8a libraries..."
adb shell pm path "$PKG"
NATIVE_DIR="$(adb shell dumpsys package "$PKG" | grep -m 1 'legacyNativeLibraryDir=' | sed 's/.*legacyNativeLibraryDir=//' | tr -d '\r\n' || true)"
echo "Native library dir: ${NATIVE_DIR:-unknown}"
if [[ -n "$NATIVE_DIR" ]]; then
    adb shell ls -la "$NATIVE_DIR/arm64" 2>/dev/null || adb shell ls -la "$NATIVE_DIR" || true
fi

cat <<EOF

Rollback from Step 3 if installation or library extraction looks wrong:
  - Restore previous APK (if backed up): adb install -r -d "$BACKUP_DIR/previous-base.apk"
  - Or uninstall new build:              adb uninstall $PKG
EOF
pause

# ---------------------------------------------------------------------------
section "Step 4/5: Grant Root (Magisk / KernelSU / APatch) & Live Smoke Check"
# ---------------------------------------------------------------------------
cat <<EOF
What to do on your Xiaomi 11T right now:
  1. Launch "Game Space" ($PKG) on the phone.
  2. Approve the superuser (root) prompt in Magisk / KernelSU / APatch.
  3. Grant Overlay ("Display over other apps") and Usage Access permissions if prompted.
  4. Open a test game and verify:
     - Floating sidebar toggle & FPS/thermal/battery telemetry update smoothly
     - Performance profile & touch profile apply without crash
     - Exiting the game restores system settings cleanly
EOF
pause

echo "Running automated ADB health & logcat checks..."
echo "--- 1) Checking libgamespace_cli.so executable answer via su ---"
if [[ -n "$NATIVE_DIR" ]]; then
    adb shell "su -c '$NATIVE_DIR/arm64/libgamespace_cli.so --help 2>&1 || $NATIVE_DIR/libgamespace_cli.so --help 2>&1'" | head -n 20 || true
fi

echo ""
echo "--- 2) Checking logcat for UnsatisfiedLinkError or FATAL EXCEPTION in $PKG ---"
CRASH_HITS="$(adb logcat -d | grep -E "UnsatisfiedLinkError|FATAL EXCEPTION.*$PKG|AndroidRuntime.*$PKG" || true)"
if [[ -z "$CRASH_HITS" ]]; then
    echo "PASS: No JNI link errors or fatal crashes found in logcat."
else
    echo "WARNING: Potential errors detected in logcat:"
    echo "$CRASH_HITS"
fi

cat <<EOF

Rollback from Step 4 if live behavior diverges:
  1. Stop guard daemon if active:
     adb shell "su -c 'pkill -f libgamespace_cli.so || true'"
  2. Re-install backed-up original APK:
     adb install -r -d "$BACKUP_DIR/previous-base.apk"
     (or build & install directly from untouched $ORIGINAL_REF_DIR)
EOF
pause

# ---------------------------------------------------------------------------
section "Step 5/5: Cutover Complete / Reference Retention"
# ---------------------------------------------------------------------------
cat <<EOF
Cutover checklist complete!
- PureRustGameSpace is installed and verified on your device.
- The untouched Kotlin reference remains safely at:
    $ORIGINAL_REF_DIR
  Keep it as reference until you are fully confident in day-to-day gaming sessions.
- For future drift checks against the original seams:
    rust-anything app drift "$SEAMS_DIR"
- For CI verification (zero JVM required):
    (cd "$APP_CRATE_DIR" && cargo test)
EOF
