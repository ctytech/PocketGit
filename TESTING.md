# Testing PocketGit

This guide reflects the v1.2 round (glass web, Swiss phone, Git LFS,
per-device backup tokens, auto-start). Verification combines JVM unit tests,
a 105-check HTTP/git/LFS suite against the running Android server, Chrome
screenshots for the web layouts, uiautomator hierarchy checks/dumps for the
Compose console, and a real-git-lfs round trip. Screenshot inspection **is**
used for the visual redesign; function checks still assert real API/DOM state.

## Latest results

- `./gradlew :app:testDebugUnitTest`: **39 tests, 38 pass, 1 skipped**
  (`JGitHttpCloneTest` is env-gated on `POCKETGIT_TEST_URL`).
- `scripts/e2e_api.py`: **105 checks pass** against the API 35 emulator.
- `cd web && npm run build`: vue-tsc + Vite pass. Initial JS is now ~134 kB
  raw / ~51 kB gzip (before: 223 kB / 76 kB); views use lazy chunks, markdown
  is loaded only when needed, and assets are served gzip with immutable cache.
- Playwright (Chrome) at 1440×1000 and 390×844: login, overview dashboard,
  repositories list, repository Files/Commits/Branches/Issues/Pull requests/
  Releases/Large files/Settings tabs, admin, activity, mobile drawer. No
  horizontal overflow; no page errors beyond expected pre-login 401 (favicon
  fixed). `Content-Encoding: gzip` and `Cache-Control: public, max-age=
  31536000, immutable` confirmed via response headers.
- Phone console checked via uiautomator + screenshots: Setup, Server (URL,
  QR, copy, SSH), Storage (bytes, counts, repo size list), Backup (pair QR,
  device list, revoke confirmation), Settings (always-on switch), Access.
  Revoking "Backup device 5" in the dialog changed 4→3 devices and removed
  it from `GET /admin/backup`.
- Auto-start: toggled Resume after reboot, ran `adb reboot`, waited for
  boot, re-created the adb forward; `/api/v1/health` returned 200 and
  `dumpsys activity services` showed `PocketGitService isForeground=true`,
  `types=0x40000000` (specialUse).
- Real git-lfs 3.8.1: tracked a `*.bin`, pushed a 262,144-byte object, cloned
  fresh, ran `git lfs install --local && git lfs pull`, and `cmp` confirmed
  identical bytes. A 256 KiB object round-tripped through the real client and
  server endpoints.
- Two-emulator pair/sync/promotion/HTTPS/SSH were verified in the previous
  v1.1 round; the v1.2 changes keep the same replica transport and the E2E
  suite covers per-token snapshot/git/LFS downloads, revocation and isolation.

## Prerequisites

- JDK 17; Android SDK API 35 + an emulator AVD (here `Pixel_9_API_35`).
  On this Apple Silicon host the SDK is
  `/opt/homebrew/share/android-commandlinetools`.
- Node 22 / npm; git; adb; Python 3 with `requests`.
- Optional for the real LFS check: `brew install git-lfs` (3.8.1 tested).

## 1. Unit tests (JVM, no emulator)

```sh
./gradlew :app:testDebugUnitTest
```

Covers Security (PBKDF2, tokens, HMAC), SSH fingerprints against a real
ssh-keygen vector, GitService (bare repos, commits, diffs, branches/tags,
merges, cross-repo PR diff/merge, fork sync, search, archive upload/zip-slip,
**archiveZip ZIP export**), SnapshotDto JSON round-trip including
**lfsObjects**, QR scanner helpers, and the new **LfsStoreTest**: OID format,
SHA-256 upload, mismatch rejection, size limit and repo deletion cleanup.
The live JGitHttpCloneTest is skipped unless `POCKETGIT_TEST_URL` is set.

## 2. Web build and performance checks

```sh
cd web && npm ci && npm run build
```

vue-tsc type-checks the SPA; Vite writes web/dist with hashed chunks plus
`dist/precompressed/**` gzip twins. (Android aapt strips .gz file names, so
the twin extension is `.gzbin`.) Gradle `syncWebAssets` copies this into
the APK. The server serves the twin when `Accept-Encoding: gzip` is present.
Expected headers for hashed assets:

```
Vary: Accept-Encoding
Content-Encoding: gzip
Cache-Control: public, max-age=31536000, immutable
```

and `Cache-Control: no-cache` plus `Vary: Accept-Encoding` for index/SPA
routes. Use `curl -D - -H 'Accept-Encoding: gzip' -o /dev/null .../assets/<chunk>.js`.

The design check: run Chrome via Playwright against the forwarded server,
log in as admin, screenshot `/`, `/repos`, `/admin`, a repository Files tab
and each new tab, plus 390×844 mobile with the drawer open. Assert
`document.documentElement.scrollWidth === clientWidth`, `h1` correctly
rendered, and check `pageerror`/console events.

## 3. Emulator smoke walkthrough

```sh
/opt/homebrew/share/android-commandlinetools/emulator/emulator \
  -avd Pixel_9_API_35 -no-window -no-audio -no-boot-anim \
  -gpu swiftshader_indirect -wipe-data -no-snapshot &
adb wait-for-device   # wait until sys.boot_completed=1
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.pocketgit.host/.MainActivity
```

First run (Swiss setup): create admin (e.g. admin / password123) → the host
console opens. There is no SAF folder picker any more. Port 8080 is held by an
emulator-side listener, so open Settings → change HTTP port to 18081 → Save
network settings → Server → Start server.

```sh
adb forward tcp:28081 tcp:18081
curl http://127.0.0.1:28081/api/v1/health
git clone http://admin:password123@127.0.0.1:28081/admin/demo.git
```

UI automation: `adb shell uiautomator dump /sdcard/ui.xml` + `cat` shows
texts/bounds. `adb shell input tap x y` drives UI. Keyboard-aware trick:
only send `keyevent 4` to hide the IME when `dumpsys input_method` says
`mInputShown=true`, otherwise Back navigates away. For form fields, tap the
EditText bounds (not the label text) and use
`input keycombination 113 29` (Ctrl+A), `keyevent 67`, then `input text`.

Screens in the new console: **Server** (RUNNING block, URL, Copy address,
Show QR, SSH, at-a-glance), **Storage** (total/free, git/LFS/assets, list),
**Backup** (role, pairing QR, authorized devices, revoke dialog), **Settings**
(always-on/network/sync), Access & invites, Logs, QR scanner. A tab change
calls `MainViewModel.refresh()`, so lists/counts pick up changes made from
the web/API.

## 4. Comprehensive API + git suite

```sh
POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py
```

It is additive (unique suffix per run). The 105 checks cover auth/invites,
visibility, git HTTP clone/push, collaborator read/write, issues+labels, PR
diff/merge, tags/releases/assets (filename traversal attempt), zip upload,
**repository ZIP export**, search, webhook HMAC (host alias 10.0.2.2 via
`POCKETGIT_EMU_HOST`), forks/cross-PR/sync, stars, follow filter, activity,
organizations/teams, last-owner protection, snapshot auth, read-only backup
token git clone and rejected push, replica URL recording, **Git LFS**: batch
401 + LFS-Authenticate, upload action → PUT → idempotence, download
round-trip, hash mismatch 422, inventory, public anon download, pairing token
LFS read, snapshot lfsObjects + /backup/v1/lfs download, **revocation**:
device removed, its snapshot 401, its git clone fails, another device token
still valid, invalid server settings, storage status fields and user disable.

## 5. Git LFS real client check

```sh
git clone http://admin:password123@127.0.0.1:28081/admin/<repo>.git /tmp/lfs
cd /tmp/lfs
git lfs install --local
git lfs track '*.bin'
python3 -c "open('asset-large.bin','wb').write(bytes(range(256))*1024)"
git add .gitattributes asset-large.bin
git commit -m 'Add large binary with Git LFS'
git push origin main              # "Uploading LFS objects: 100% (1/1)"
git clone http://admin:password123@127.0.0.1:28081/admin/<repo>.git /tmp/lfs2
cd /tmp/lfs2 && git lfs install --local && git lfs pull
cmp /tmp/lfs/asset-large.bin asset-large.bin   # identical
```

Note: `git lfs install --local` is needed in the fresh clone for this test
because the host used a disposable git config; normal users run
`git lfs install` once. Verified on git-lfs 3.8.1 with a 262,144-byte object.

## 6. Backup revocation and always-on reboot checks

API-level revocation is in e2e (above). Phone UI check:
Backup → Authorized backup devices → Revoke → dialog "Revoke Backup device N?"
→ Revoke. The list goes N→N−1 and `GET /admin/backup` no longer has it.
Generating a new code shows exactly one QR plus URL/token; the UI no longer
claims a 30-day expiry ("valid until you revoke").

Always-on check:

1. Settings → Resume after reboot → switch becomes checked.
2. `adb reboot`; wait for adb and `sys.boot_completed=1`; re-run
   `adb forward tcp:28081 tcp:18081`.
3. `curl http://127.0.0.1:28081/api/v1/health` returns 200; app was not
   opened — the BootReceiver started `PocketGitService`.
4. `adb shell dumpsys activity services com.pocketgit.host` shows
   `isForeground=true` and `types=0x40000000` (specialUse).
The manifest declares `FOREGROUND_SERVICE_SPECIAL_USE` +
`RECEIVE_BOOT_COMPLETED`, the `specialUse` service type, and the
`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property. This avoids the Android 15
dataSync six-hour limit.

## 7. Previous two-emulator QR pairing → replica sync procedure

Still the reference flow for a second physical phone:

1. On the primary (admin account + repos exist) use Backup → Generate pairing
   code (or POST /api/v1/admin/backup/pairing). The response is `{url, token}`.
   QR payload encodes the same values as `{type:"pocketgit-pair",url,token}`.
2. On the replica phone use Backup → Scan pairing QR code (or enter URL+token
   manually) → pair → it syncs immediately.
3. Verify repositories, users/repos/issues/activities/orgs/teams/stars and
   (new) lfs_objects counts are equal; private and org repos clone; LFS
   objects exist at files/lfs/<repoId>/<oid>.
4. Push to primary → primary uses peer.url and **that peer's own token** to
   POST /backup/v1/sync-request to the replica.
5. HTTPS: enable in phone Settings → restart → new pairing URL starts https;
   replica trusts the self-signed cert on the sync channel.
6. Promote from replica phone Backup → old primary receives /demote.

Emulator networking note from v1.1: instances are behind per-instance NAT; the
harness routed the primary wlan IP via adb forward plus an iptables OUTPUT
DNAT on the replica to 10.0.2.2:<forwarded-port>. Two real phones on the same
Wi-Fi need no such route. The app prefers wlan > swlan > eth/en > tailscale
> tun interfaces for the pairing URL.

## 8. HTTPS / SSH / misc one-offs

- HTTPS health: `curl -k https://127.0.0.1:28081/api/v1/health`,
  `GIT_SSL_NO_VERIFY=true git clone https://admin:password123@...`.
- SSH: add ed25519 key via Account page or POST /api/v1/account/ssh-keys,
  forward 2223→2222, use
  `GIT_SSH_COMMAND='ssh -i <key> -p 2223 -o StrictHostKeyChecking=no'`.
- Admin API validation: httpPort 0, equal http/ssh ports, interval 0 → 400.
- SPA deep links e.g. /owner/repo, missing assets 404 (not index.html).

## What went wrong and the regression tests added

- LFS batch JSON has a custom media type; Ktor ContentNegotiation returned 406
  for ErrorDto until `application/vnd.git-lfs+json` was registered. Batch
  parsing is explicit. Upload's heterogeneous map response was replaced by
  a typed DTO (kotlinx.serialization can't serialize Map<String,Any>).
- Android aapt both drops .gz suffixes and strips gzipped asset twins; they
  now use `.gzbin` under `assets/web/precompressed` and are verified in the
  built APK via `unzip -l` plus `file` (gzip magic).
- web RepoView's async tab component union made Volar reject extra props;
  the hub casts `computed<any>` and passes a typed `tabProps` plus onChanged.
- The old watch description was contradictory. `scope=following` and a UI
  label "Follow" (plus deletion of self-link Account button, stale mirror
  wording) close that gap.
