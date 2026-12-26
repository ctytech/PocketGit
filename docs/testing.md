# Testing

PocketGit is verified in four layers: JVM tests, a strict web build plus
browser checks, a 105-check API/git suite against an Android emulator, and
phone-console checks done with uiautomator and screenshots. The goal is
evidence for the behaviour described in the other guides, not just a passing
command.

## Current baseline

The JVM tests, Android lint and the web build were re-run on the code audit
that is unreleased on `main`. The other rows are results of the v1.2 pass on
the previous build: they have not been repeated on the audited code and should
be before a release.

| Layer | Command / method | Result | Last verified |
|---|---|---|---|
| JVM unit tests | `./gradlew :app:testDebugUnitTest` | **96 tests: 95 pass, 1 skipped** (env-gated) | code audit |
| Android lint (minSdk 29) | `./gradlew :app:lintDebug` | **0 errors, 27 warnings** | code audit |
| Web type-check + build | `cd web && npm run build` | **pass**; initial JS ~135 kB raw / 51 kB gzip | code audit |
| Android 10 sync | API 29 emulator, QR pairing → HTTPS replica sync | **success** | v1.2 pass |
| API/git E2E | `POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py` | **105 / 105 passed** | v1.2 pass |
| Browser | Chrome via temporary Playwright-core; 1440×1000 and 390×844 | layouts, tabs, admin, drawer; no overflow | v1.2 pass |
| Phone console | uiautomator + screenshots on API 35 emulator | Server, Storage, Backup, Settings, Access; revoke dialog | v1.2 pass |
| Reboot auto-start | toggle Resume → `adb reboot` → health check | server returned 200 without opening the app | v1.2 pass |
| Real Git LFS | git-lfs 3.8.1, track/push/clone/smudge | 262,144-byte object identical after round trip | v1.2 pass |

There is no hosted CI configuration in this repository yet; these are local
commands and suitable as a CI job matrix. Screenshots from the v1.2 pass live
in [`screenshots/`](screenshots/).

Run `./gradlew :app:lintDebug` after touching sync, JGit, crypto or any other
Java API call. It catches calls above minSdk 29 (for example
`InputStream.readAllBytes()`, which only exists from API 33). Android 10-12
devices do not have those methods even though API 35 emulator tests pass.
The API 29 sync check used QR pairing from the imagefile camera backend, with
the emulator's colliding 10.0.2.16 address DNATed to the primary's forwarded
port (see two-emulator networking below).

## 1. Unit tests (JVM, no emulator)

```sh
./gradlew :app:testDebugUnitTest
```

Covers:

- Security (PBKDF2, token generation, HMAC), SSH fingerprints vs a real
  `ssh-keygen` vector.
- `GitService`: bare repos, commits, diffs, branches/tags, fast-forward and
  merge-commit merges, cross-repo PR diff/merge, fork sync, code/commit
  search, archive upload and zip-slip rejection, **archiveZip export**.
- Snapshot JSON round-trip including **`lfsObjects`**.
- **`CertGeneratorTest`**: Android's limited `BC` provider is replaced before
  generating a working PKCS12 HTTPS certificate.
- QR scanner helpers and the pairing payload → ZXing encode → decode round-trip.
- **`LfsStoreTest`**: OID format, SHA-256 upload, mismatch rejection, size
  limit, metadata and repo deletion cleanup.
- **`AuthServiceTest`** with yielding in-memory DAOs: invites stay single-use
  and usernames unique under concurrency, a damaged password row cannot crash
  a login, PAT-first git auth, session pruning and the batched permission
  index.
- **`GitHttpIntegrationTest`**: the real git routes on the embedded Netty
  engine — anonymous/public/private/pairing-token access, replica 403,
  oversize 413, and the real `git` CLI cloning 3 MB, pushing a chunked
  >1 MiB pack, and being refused a default-branch deletion.
- **Mirror sync** through those routes: a full first sync, no transfer when
  nothing changed, a delta pack of a few hundred bytes for a new commit, and
  deleted branches disappearing.
- **`TlsProxyTest`** (real TLS sockets, both directions, `stop()` closing an
  idle connection), **`PinnedTrustManagerTest`**, **`CertGeneratorTest`**
  (keystore replaced when damaged or renamed, subjectAltName present),
  request parsing, bounded uploads and the asset cache.

`JGitHttpCloneTest` is a live clone check and is skipped unless
`POCKETGIT_TEST_URL` (and optionally `POCKETGIT_TEST_TOKEN`) is set. It is the
single intentional skip in the 96.

`GitHttpIntegrationTest` needs `git` on the `PATH` (its one CLI case is
skipped otherwise) and binds loopback ports; nothing else does.

## 2. Web build and asset checks

```sh
cd web && npm ci && npm run build
```

`vue-tsc --noEmit` type-checks the SPA; Vite emits hashed chunks plus gzip
twins under `dist/precompressed` with the `.gzbin` suffix (Android aapt strips
a `.gz` suffix — see [Architecture](architecture.md#web-front-end)). Gradle
`syncWebAssets` copies the dist into the APK; check the built APK contains
`assets/web/precompressed/...gzbin` (gzip magic bytes) when touching that
pipeline.

Header checks while the server is running:

```sh
curl -D - -o /dev/null -H 'Accept-Encoding: gzip' \
  http://127.0.0.1:28081/assets/<entry>.js
curl -D - -o /dev/null http://127.0.0.1:28081/
```

Expected for hashed assets: `Content-Encoding: gzip`,
`Cache-Control: public, max-age=31536000, immutable`, `Vary: Accept-Encoding`.
Index/SPA routes: `Cache-Control: no-cache` and `Vary: Accept-Encoding`.

License notices:

```sh
python3 scripts/generate_notices.py --check
unzip -p app/build/outputs/apk/debug/app-debug.apk assets/licenses.md | head
curl -D - -o /dev/null http://127.0.0.1:28081/licenses.md
```

`--check` regenerates `THIRD_PARTY_NOTICES.md` from the resolved dependencies
and fails when the committed file differs (it runs `:app:noticesDependencies`
and needs `web/node_modules`). The APK must carry `assets/licenses.md` plus
the libraries' own `META-INF/LICENSE*` and `META-INF/NOTICE*` files. On the
server, `/licenses.md` answers `text/plain; charset=utf-8` with
`Cache-Control: no-cache`, and `/licenses` renders it. Each built JS chunk
carries a comment pointing at `/licenses`.

Browser pass (Playwright-core driving local Chrome against the forwarded
server): log in, capture `/`, `/repos`, `/admin`, repo tabs, and 390 px mobile
with drawer; assert
`document.documentElement.scrollWidth === document.documentElement.clientWidth`,
rendered `h1`, and collect page/console errors. Expected console noise: only
the pre-login `GET /api/v1/auth/me` 401. There should be no favicon 404 and no
page errors. The baseline screenshots are in [`screenshots/`](screenshots/).

## 3. API + git end-to-end suite

Prerequisites: a booted emulator/server with HTTP port 18081 and
`adb forward tcp:28081 tcp:18081`. Then:

```sh
POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py
```

The script is additive: names get a unique suffix from the time, so it can be
run repeatedly. It creates its own users/repos and asserts exit non-zero on
first failure. `POCKETGIT_EMU_HOST` defaults to `10.0.2.2` for webhook delivery.

What the 105 checks cover:

- auth login/me/401, invite + registration, disabled user;
- repo create/validation, visibility, public/private metadata;
- HTTP clone/push, collaborator READ/WRITE permissions, rejections;
- issues/comments/labels, same-repo PR diff + merge, tags, releases/assets
  (multipart filename traversal), zip upload, search;
- **repository ZIP export**, webhook delivery + HMAC signature;
- forks, cross-repo PRs, upstream sync;
- stars, follows, and **`scope=following` activity filter**;
- orgs/members/teams/team repo access and last-owner protection;
- snapshot auth, backup-token read-only clone and rejected push;
- **Git LFS**: batch 401 + LFS-Authenticate, upload → PUT → idempotent,
  download bytes, hash mismatch 422, inventory, public anonymous download,
  pairing-token LFS read, snapshot `lfsObjects`, `/backup/v1/lfs` bytes;
- **device revocation**: device removed, its snapshot 401, its git clone
  fails, another device token stays valid; pairing token isolation;
- admin validation (ports, interval), storage facts and health fields.

It does not start a second emulator or drive the phone UI; the two-emulator
procedure is manual (below).

## 4. Emulator setup and phone-console checks

```sh
/opt/homebrew/share/android-commandlinetools/emulator/emulator \
  -avd Pixel_9_API_35 -no-window -no-audio -no-boot-anim \
  -gpu swiftshader_indirect -wipe-data -no-snapshot &
adb wait-for-device                 # then wait for sys.boot_completed=1
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.pocketgit.host/.MainActivity
```

First run: setup screen → admin account → Settings → set HTTP port 18081
(emulator occupies 8080) → Save network settings → Server → Start server →
`adb forward tcp:28081 tcp:18081`. Then `curl .../api/v1/health` returns
`{"ok":true,...}`.

UI checks via `adb shell uiautomator dump /sdcard/ui.xml` (texts and bounds):

- **Server**: RUNNING block, URL, Copy address, Show QR, SSH address.
- **Storage**: used/free bytes, git/LFS/assets breakdown, repo size list.
- **Backup**: role block, pairing QR after Generate, device list, Revoke
  confirmation. In the baseline a revoke changed 4→3 devices and removed the
  row from `GET /api/v1/admin/backup`.
- **Settings**: Resume after reboot switch, network fields, sync interval.
- **Access & invites**, **Logs**, and the QR scanner permission/empty state.

Automation tips learned the hard way: tap the EditText bounds rather than the
label text; use `input keycombination 113 29` (Ctrl+A), keyevent 67 and
`input text` to replace a field; send Back (keyevent 4) only when
`dumpsys input_method` reports `mInputShown=true` (otherwise Back leaves the
app). Password values appear as bullets/empty in UI dumps — expected.

### Reboot auto-start

1. Settings → **Resume after reboot** → switch becomes checked.
2. `adb reboot`; wait for boot; re-apply `adb forward`.
3. Without opening the app, `curl .../api/v1/health` must return 200.
4. `adb shell dumpsys activity services com.pocketgit.host` should show
   `isForeground=true` and `types=0x40000000` (specialUse).

Android manifest needs `FOREGROUND_SERVICE_SPECIAL_USE`,
`RECEIVE_BOOT_COMPLETED`, a `specialUse` service type and the
`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property; the BootReceiver listens for
BOOT_COMPLETED and MY_PACKAGE_REPLACED and is gated by `server.auto_start`.

## 5. Git LFS real-client check

```sh
git clone http://admin:password123@127.0.0.1:28081/admin/<repo>.git /tmp/lfs
cd /tmp/lfs
git lfs install --local
git lfs track '*.bin'
python3 -c "open('asset-large.bin','wb').write(bytes(range(256))*1024)"
git add .gitattributes asset-large.bin
git commit -m 'Add large binary with Git LFS'
git push origin main                # Uploading LFS objects: 100% (1/1)
git clone http://admin:password123@127.0.0.1:28081/admin/<repo>.git /tmp/lfs2
cd /tmp/lfs2 && git lfs install --local && git lfs pull
cmp /tmp/lfs/asset-large.bin asset-large.bin   # identical
```

Tested with git-lfs **3.8.1** and a 262,144-byte object. `git lfs install
--local` is needed in a fresh clone in this harness because it uses a
disposable git config; normal users install LFS once globally. LFS over SSH is
not supported; use the HTTP(S) remote.

## 6. Two-emulator pairing → sync (manual procedure)

Useful when changing sync, auth tokens, snapshot format or LFS replication.

1. Primary has admin + repos (public/private/org/empty are covered by the E2E
   run above). On a second AVD, install PocketGit and complete first-run setup.
2. Primary **Backup → Generate pairing code** (or POST
   `/api/v1/admin/backup/pairing`). Response is `{url, token, cert}`; the QR
   payload is `{type:"pocketgit-pair", url, token, cert}` (`cert` is the
   SHA-256 of the primary's HTTPS certificate, absent over HTTP).
3. Replica **Backup → Scan pairing QR code** or enter URL+token → the app
   syncs first and sets role REPLICA only once that sync has succeeded. A
   wrong address or token leaves it a primary and shows **Pairing failed**.
4. Verify on the replica: the same repo/user/issue/activity/org/team/star and
   `lfs_objects` counts; private and org repos clone; `files/lfs/<repoId>/<oid>`
   exists for each LFS object; Last sync OK; web shows the replica banner.
5. Push a primary commit. The primary uses the peer's saved URL plus **that
   peer's own token** for `POST /backup/v1/sync-request`; the new file must
   arrive via push-triggered sync (not just the timer).
6. HTTPS: phone Settings → HTTPS → Save → Stop/Start; generate a new pairing
   code; URL starts https and sync succeeds (the replica pins the certificate
   from the QR). Start the primary with another **server name** and confirm the
   replica now refuses with *the primary's HTTPS certificate changed* until it
   is re-paired. SSH clone/push and promotion can be checked at the same time.
7. Promote on the replica → old primary receives /demote → roles swap.

Emulator networking note: emulator instances have per-instance NAT; the
harness routed the primary's wlan0 URL through adb forward plus an iptables
OUTPUT DNAT on the replica to 10.0.2.2:<port>. Real phones on the same Wi-Fi
need no such routing. The app prefers wlan > swlan > eth/en > tailscale > tun
and deprioritises rmnet/ccmni/p2p.

## 7. HTTPS, SSH and API validation one-offs

- HTTPS health: `curl -k https://127.0.0.1:28081/api/v1/health`;
  `GIT_SSL_NO_VERIFY=true git clone https://admin:password123@.../repo.git`.
- SSH: add an ed25519 key via Account or POST `/api/v1/account/ssh-keys`;
  forward `2223→2222`; use
  `GIT_SSH_COMMAND='ssh -i <key> -p 2223 -o StrictHostKeyChecking=no'`.
- Admin validation: PATCH /admin/server with httpPort 0, equal HTTP/SSH
  ports or syncIntervalMinutes 0 → 400. Server status must not have
  `safFolder`; it includes `storage` facts.
- SPA deep links like /owner/repo return index.html; missing
  `/assets/...` return 404 rather than HTML.

## 8. What the baseline does not cover

- **The code audit has not been through the emulator layers.** Its E2E run
  (section 3), the two-emulator HTTPS sync (section 6, now with certificate
  pinning and the role changing only after a successful first sync), the
  browser pass (section 2), the phone-console and reboot checks (section 4),
  the git-lfs round trip (section 5) and the SSH checks (section 7) are still
  the v1.2 results. Its API-route changes (`RepoRoutes`, `OrgRoutes`,
  `LfsRoutes`) need Room/Android and have no JVM tests: they compile and lint,
  nothing more.
- No device-camera QR scan was run (unit tests cover payload round-trip; the
  two-emulator procedure used URL+token/the encoded payload).
- No full two-emulator sync was repeated during the v1.2 pass; the
  snapshot/LFS/revocation/read-access paths were covered via the E2E API suite
  and unit tests. The v1.1 full two-device flow remains the reference.
- No hosted CI, load/performance benchmarking, process-death chaos testing,
  Android OEM-specific battery/autostart checks, or recovery of forgotten
  admin credentials.
- Physical phone thermal/battery behaviour is not simulated by an emulator.

## Regression notes

- LFS batch content type: Ktor ContentNegotiation returned 406 for ErrorDto
  until `application/vnd.git-lfs+json` was registered; the batch itself is
  parsed explicitly. Upload response was changed from a heterogeneous
  `Map<String,Any>` (kotlinx.serialization rejected it) to a typed DTO.
- Android aapt both renamed/stripped `.gz` asset twins and decompressed their
  bytes; the working path is `.gzbin` under `assets/web/precompressed`.
- The repo-view async tab union made Volar reject extra props; the hub casts
  `computed<any>` and passes a typed `tabProps` plus `onChanged`.
- Watch used to say it did not filter Activity; the new Follow filter is
  asserted in the E2E suite.
- The old v1.2 draft removed items only after the owner was asked; see
  [Decisions](decisions.md#d-002--app-private-storage-only-remove-saf-mirror).

---

[← Documentation index](README.md)
