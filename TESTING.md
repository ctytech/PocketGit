# Testing PocketGit

No screenshot/multimodal inspection is used anywhere. Verification is
automated: unit tests, HTTP/git end-to-end suites against a running
emulator, and uiautomator hierarchy dumps for the Compose GUI.

## Results of the latest pass

- Unit tests: 33 passing, 1 env-gated test skipped
  (JGitHttpCloneTest needs POCKETGIT_TEST_URL).
- scripts/e2e_api.py: 82 checks pass against the API 35 emulator.
- Two API 35 emulators (a primary and a cloned second phone): pairing, full
  replica sync of 24 repos (public, private, org-owned and empty) plus an
  equal DB snapshot, push-triggered replica pull, HTTPS re-pair, SSH
  clone/push, HTTPS git clone and promotion were all verified.
- The web build (vue-tsc + Vite) and the APK build pass.
- Note: camera scanning is covered by unit tests for the QR payload and a
  ZXing encode -> decode round-trip; the two-emulator run entered the same
  URL/token values on the Backup screen.

## Prerequisites

- JDK 17, Android SDK with API 35 + an emulator AVD (here: Pixel_9_API_35)
- Node 22 / npm, git, adb, Python 3 with requests (for scripts/e2e_api.py)
- On Apple Silicon the emulator binary is at
  /opt/homebrew/share/android-commandlinetools/emulator/emulator here;
  use your own SDK's emulator path elsewhere.

## 1. Unit tests (JVM, no emulator)

    ./gradlew :app:testDebugUnitTest

Covers Security (PBKDF2, tokens, HMAC), SshFingerprints (against a real
ssh-keygen vector), GitService (bare repos, commits, diffs, branches/tags,
fast-forward + merge-commit merges, cross-repo PR diff/merge, fork sync,
search, archive upload, zip-slip guard), SnapshotDto JSON round-trip, and
the QR scanner helpers. New this round: pairing payload -> QR matrix ->
ZXing decode round-trip and same-repo PR diffs for a non-default branch.
The JGitHttpCloneTest live test is skipped unless POCKETGIT_TEST_URL
(and optionally POCKETGIT_TEST_TOKEN) is set.

## 2. Web build

    cd web && npm ci && npm run build

vue-tsc --noEmit type-checks the SPA and vite writes web/dist.
./gradlew :app:assembleDebug copies web/dist into APK assets via
syncWebAssets.

## 3. Emulator smoke walkthrough

    emulator -avd Pixel_9_API_35 -no-window -gpu swiftshader_indirect -no-audio &
    ./gradlew :app:assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk
    adb shell am start -n com.pocketgit.host/.MainActivity

First run shows the setup wizard: create the admin account (e.g. admin /
password123), optionally pick a SAF folder, then Start server. Port 8080 is
held by an emulator-side listener, so set the HTTP port to 18081 in the
Server tab (field, Save HTTP port, restart needed).

    adb forward tcp:28081 tcp:18081
    curl http://127.0.0.1:28081/api/v1/health
    git clone http://admin:password123@127.0.0.1:28081/admin/demo.git

SSH is verified after adding a public key via Account settings (web) or
POST /api/v1/account/ssh-keys:

    adb forward tcp:2223 tcp:2222
    GIT_SSH_COMMAND='ssh -i <key> -p 2223 -o StrictHostKeyChecking=no' \
      git clone ssh://admin@127.0.0.1:2223/admin/<repo>.git

scripts/verify.sh automates a smaller smoke pass and assumes an existing
admin account with the HTTP port already 18081.

## 4. Comprehensive API + git suite

With the emulator server running and adb forward 28081 -> 18081:

    cd scripts
    POCKETGIT_BASE=http://127.0.0.1:28081 python3 e2e_api.py

It creates uniquely-suffixed objects so it can be re-run (it is additive).
It covers: login/me/401s, invite + registration, repo create validation,
public/private visibility, git clone/push via HTTP, collaborator READ/WRITE
permissions and rejected pushes, issues/comments/labels (incl. GET labels),
PR diff + merge, tags/releases/assets (including a multipart filename
traversal attempt), zip upload, search (repos/code/commits), webhook
delivery + HMAC signature (the app calls the host as 10.0.2.2; override
POCKETGIT_EMU_HOST if needed), forks + cross-repo PR + upstream sync,
stars/watches/activity, organizations/members/teams/git access, last-owner
protection, backup snapshot auth, backup-token git read of a private repo
(and rejected push), replica URL recording, admin server validation, and
user disable/enable.

## 5. Two-emulator QR pairing -> replica sync

This is the regression that mattered. A second phone (emulator) with its
own app data gets a pairing QR / URL + token from the primary, pairs as
replica and pulls everything.

1. Create the primary data: admin account, at least one public repo, one
   private repo, one org-owned repo and one empty repo (initializeReadme
   false) - the e2e_api.py run above leaves all of these.
2. Optionally shut the emulator down and clone the AVD to a second phone,
   so it starts with the same accounts:
   cp -a ~/.android/avd/Pixel_9_API_35.avd ~/.android/avd/Pixel_9_API_35_b.avd
   and edit the copied .ini path fields. Boot both with -no-snapshot-load
   (ports 5554/5555 and 5556/5557).
3. On the primary, POST /api/v1/admin/backup/pairing (admin session) or use
   the phone Backup screen -> Generate pairing QR code. The returned URL is
   http(s)://<primary-wifi-ip>:<port> and the token is the pairing token.
4. On the second phone, Backup -> Scan pairing QR code, or type the URL and
   token in the fields (same values the QR encodes) and tap Pair as replica.
5. Wait for "Last sync: ... (ok: true)" (or check
   backup.last_sync_ok in its settings table). The sync fetches all repos,
   one at a time, then imports the snapshot and release assets.
6. Verify: repo lists and row counts (users/repos/issues/activities/orgs/
   teams/stars/watches) are equal; a private repo and an org repo return
   200; git clone of a private repo on the replica succeeds.
7. Push a commit to a primary repo. The primary's backup peer has the
   replica URL from the X-PocketGit-Replica-Url header sent with the snapshot
   request; POST /backup/v1/sync-request reaches the replica and its pull
   brings the new file in (this was broken before: peer.url stayed empty).
8. HTTPS: PATCH /api/v1/admin/server {"httpsEnabled": true}, restart the
   server from the phone GUI (Stop / Start), regenerate a pairing code:
   the URL is now https://...; pair again with that URL and token. The
   replica's sync engine accepts the primary's self-signed certificate and
   last_sync_ok stays true.
9. Promotion: on the replica Backup screen tap "Promote this device to
   primary". The old primary receives POST /backup/v1/demote and both
   /admin/server roles flip (new primary PRIMARY, old primary REPLICA).

Emulator networking note: emulator instances are behind per-instance NAT,
so in our harness we routed the primary's wlan0 pairing URL through
adb forward plus an iptables OUTPUT DNAT on the replica to
10.0.2.2:<forwarded-port>. (Two real phones on the same Wi-Fi need no
such route.) The app prefers wlan0 over eth0/cellular for the pairing URL.

## 6. HTTPS / SSH / other one-off checks

- HTTPS health: curl -k https://127.0.0.1:28081/api/v1/health and
  GIT_SSL_NO_VERIFY=true git clone https://admin:password123@.../repo.git.
  GET /admin/server must return localUrl with https:// and
  /admin/backup/pairing must return an https URL while HTTPS is enabled.
- SSH: add an ed25519 public key via POST /api/v1/account/ssh-keys, forward
  2223 -> 2222, then git clone/push with GIT_SSH_COMMAND as above.
- Admin server validation: PATCH httpPort 0, equal http/ssh ports, or
  syncIntervalMinutes 0 -> 400.
- Web: after npm run build, fetch / (index) and the script/css under
  /assets/ with 200 + correct MIME; deep links such as /owner/repo are
  served index.html. An empty repo now shows a message instead of a 404.

## GUI verification method

adb shell uiautomator dump produces the view hierarchy (texts, bounds,
classes). Screens are asserted by the presence of expected texts (for example
"1. Create the admin account", "○ Stopped", "Role: REPLICA") and navigation
is driven by adb shell input tap at dumped coordinates. The web SPA is
verified by loading it in a browser on the emulator and asserting the
PocketGit WebView title, plus the API tests above.
