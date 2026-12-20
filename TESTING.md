# Testing PocketGit

No screenshot/multimodal inspection is used anywhere. Verification is
automated: unit tests, HTTP/git smoke tests against a running emulator,
and `uiautomator` hierarchy dumps for the Compose GUI.

## Prerequisites

- JDK 17, Android SDK with API 35 + an emulator AVD (here: `Pixel_9_API_35`)
- Node 22 / npm, `git`, `adb`

## 1. Unit tests (JVM, no emulator)

```sh
./gradlew :app:testDebugUnitTest
```

Covers `Security` (PBKDF2, tokens, HMAC), `SshFingerprints` (against a
real `ssh-keygen` vector), `GitService` (bare repos, commits, diffs,
branches/tags, fast-forward + merge-commit merges, search, zip upload,
zip-slip guard), and the backup snapshot JSON round-trip.

## 2. Web build

```sh
cd web && npm ci && npm run build
```

`./gradlew :app:assembleDebug` copies `web/dist` into the APK assets via
the `syncWebAssets` task.

## 3. Emulator end-to-end

```sh
/opt/homebrew/share/android-commandlinetools/emulator/emulator -avd Pixel_9_API_35 -no-window -gpu swiftshader &
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.pocketgit.host/.MainActivity
```

First run shows the setup wizard: create the admin account, optionally
pick a SAF storage folder, then Start server. Port 8080 is held by an
emulator-side listener, so set the HTTP port to **18081** on the Server
screen first (restart required). Then:

```sh
adb forward tcp:28082 tcp:18081   # `adb reverse` did not forward reliably here
curl http://127.0.0.1:28082/api/v1/health
git clone http://admin:password123@127.0.0.1:28082/admin/<repo>.git
```

SSH is verified the same way after adding a public key in Account
settings (web) or via `POST /api/v1/account/ssh-keys`:

```sh
adb forward tcp:2223 tcp:2222
GIT_SSH_COMMAND='ssh -i <key> -p 2223 -o StrictHostKeyChecking=no' \
  git clone ssh://admin@127.0.0.1:2223/admin/<repo>.git
```

`scripts/verify.sh` automates steps 1–3 plus API/git smoke tests and a
UI-dump assertion. It assumes the admin account already exists and the
HTTP port is set to 18081.

## GUI verification method

`adb shell uiautomator dump` produces the view hierarchy (texts, bounds,
classes). Screens are asserted by the presence of expected texts (e.g.
"1. Create the admin account", "○ Stopped", "Role: PRIMARY"), and
navigation is driven with `adb shell input tap` at dumped coordinates.
The web SPA is verified by loading it in Chrome on the emulator and
asserting the `PocketGit` WebView title, plus the API tests above.
