#!/bin/sh
# PocketGit verification (no multimodal / screenshot inspection):
#   1. unit tests+lint   ./gradlew :app:testDebugUnitTest :app:lintDebug
#   2. web build         (cd web && npm ci && npm run build)
#   3. APK build         ./gradlew :app:assembleDebug
#   4. license notices   THIRD_PARTY_NOTICES.md current and shipped in the APK
#   5. emulator install + setup wizard (admin + start server) via adb input
#   6. HTTP API smoke    via `adb forward` + curl
#   7. git clone/push    via `adb forward` + real git
#   8. GUI structure     via `adb shell uiautomator dump`
#
# Steps 5-8 assume an emulator is already booted (e.g. Pixel_9_API_35)
# and the HTTP port has been set to 18081 in the phone GUI (port 8080 is
# held by an emulator-side listener). Edit the constants below to match.
set -e
cd "$(dirname "$0")/.."

HTTP_PORT="${HTTP_PORT:-18081}"
HOST_HTTP="${HOST_HTTP:-28082}"
SSH_PORT="${SSH_PORT:-2222}"
HOST_SSH="${HOST_SSH:-2223}"
ADMIN_USER="${ADMIN_USER:-admin}"
ADMIN_PASS="${ADMIN_PASS:-password123}"
APK="app/build/outputs/apk/debug/app-debug.apk"

./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
(cd web && npm ci && npm run build)

# License notices: the generated file must match the resolved dependencies
# (needs web/node_modules from the step above), and the APK must ship it
# together with the LICENSE/NOTICE files that AGP drops by default.
python3 scripts/generate_notices.py --check
unzip -p "$APK" assets/licenses.md | grep -q "Apache License"
unzip -l "$APK" | grep -q "META-INF/NOTICE.txt"

adb install -r "$APK"
adb shell am force-stop com.pocketgit.host
adb shell am start -n com.pocketgit.host/.MainActivity
sleep 3
# Tap "Start server" on the Server screen (admin must already be created
# once via the setup wizard; see docs/testing.md).
adb shell input tap 201 1158
sleep 8

adb forward tcp:$HOST_HTTP tcp:$HTTP_PORT
adb forward tcp:$HOST_SSH tcp:$SSH_PORT

B="http://127.0.0.1:$HOST_HTTP"
curl -sf "$B/api/v1/health" | grep -q '"ok":true'

COOKIE_JAR="$(mktemp)"
curl -sf -c "$COOKIE_JAR" -X POST "$B/api/v1/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASS\"}" >/dev/null

curl -sf -b "$COOKIE_JAR" -X POST "$B/api/v1/repos" \
  -H 'Content-Type: application/json' \
  -d '{"name":"verify-demo","description":"verify","visibility":"public","initializeReadme":true}' >/dev/null || true

curl -sf "$B/api/v1/repos/$ADMIN_USER/verify-demo/tree?ref=main" | grep -q 'README.md'

TMP="$(mktemp -d)"
cd "$TMP"
git clone -q "http://$ADMIN_USER:$ADMIN_PASS@127.0.0.1:$HOST_HTTP/$ADMIN_USER/verify-demo.git" verify-demo
cd verify-demo
echo "verified $(date)" > verify.txt
git add .
git -c user.name=Verify -c user.email=verify@example.com commit -qm "verify"
git push -q "http://$ADMIN_USER:$ADMIN_PASS@127.0.0.1:$HOST_HTTP/$ADMIN_USER/verify-demo.git" main
cd "$TMP" && rm -rf verify-demo

adb shell uiautomator dump /sdcard/verify_dump.xml >/dev/null
adb shell cat /sdcard/verify_dump.xml | grep -q 'PocketGit'
echo "PocketGit verification passed"
