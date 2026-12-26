# Testing

PocketGit is verified in layers: JVM unit tests, a strict web build plus
browser checks, a 109-check API/git suite against an Android emulator, and
phone-console checks with uiautomator. The goal is evidence for the behaviour
described in the other guides. There is no hosted CI; every command below runs
locally.

## Status on the current build

| Layer | Command / method | Status |
|---|---|---|
| JVM unit tests | `./gradlew :app:testDebugUnitTest` | **106 tests: 105 pass, 1 skipped** (environment-gated) |
| Debug build | `./gradlew :app:assembleDebug` | **pass** |
| Android lint (minSdk 29) | `./gradlew :app:lintDebug` | **0 errors, 27 warnings** |
| Web type-check + build | `cd web && npm run build` | **pass**; initial JS ~135 kB raw / 51 kB gzip |
| Documentation links | `python3 scripts/check_docs.py` | **pass** |
| API/git E2E (section 3) | `scripts/e2e_api.py`, 109 checks | **pass** on an API 35 emulator |
| Upgrade from schema 3 (section 4) | install over the previous build's data | **pass** on two emulators |
| HTTPS certificate and git (section 7) | reissue, saved chain, pairing pin | **pass** on an API 35 emulator |
| Two-emulator sync (section 6) | pairing, HTTPS pinning, promotion | **URL + token pairing and the pin pass; QR scan and promotion not run** |
| SSH (section 7) | host key fingerprint, clone and push | **fingerprint pass; clone and push not run** |
| Browser pass (section 2) | Chrome at 1440 px and 390 px | **not run on the current build** |
| Phone console and reboot (section 4) | uiautomator, `adb reboot` | **start/stop and the Backup and Settings screens pass; reboot not run** |
| Real Git LFS (section 5) | git-lfs round trip | **not run on the current build** |

The emulator layers exercise the API routes, HTTPS and SSH, which have no JVM
tests. Run them before a release and after changes to those areas. Reference
screenshots are in [`screenshots/`](screenshots/).

Android lint matters after touching sync, JGit, crypto or any other Java API
call: it catches calls above minSdk 29 (for example
`InputStream.readAllBytes()`, which only exists from API 33). Android 10–12
devices lack those methods even though API 35 emulator tests pass.

## 1. Unit tests (JVM, no emulator)

```sh
./gradlew :app:testDebugUnitTest
```

Covers:

- Security (PBKDF2, token generation, HMAC), SSH fingerprints against a real
  `ssh-keygen` vector.
- `GitService`: bare repos, commits, diffs, branches and tags, fast-forward and
  merge-commit merges, cross-repo PR diff and merge, fork sync, code and commit
  search, archive upload with zip-slip rejection, ZIP export.
- Snapshot JSON round trip including `lfsObjects`.
- `AuthServiceTest` with yielding in-memory DAOs: invites stay single-use and
  usernames unique under concurrency, a damaged password row cannot crash a
  login, PAT-first git auth, session pruning and the batched permission index.
- QR scanner helpers and the pairing payload as a ZXing encode/decode round
  trip.
- `LfsStoreTest`: OID format, SHA-256 upload, mismatch rejection, size limit,
  metadata and repo-deletion cleanup.
- `CertGeneratorTest`: Android's limited `BC` provider is replaced before a
  working PKCS12 keystore is generated. It holds a ten-year root and a server
  certificate under one key; a damaged keystore is replaced, a new address or
  server name reissues the server certificate under the same root, key and
  addresses, and a keystore from before there was a root is upgraded under its
  key. A saved chain still validates a reissued certificate, and does not
  vouch for another install.
- `GitHttpIntegrationTest`: the real git routes on the embedded Netty engine —
  anonymous, public, private and pairing-token access, replica 403, oversize
  413, and the real `git` CLI cloning 3 MB, pushing a chunked pack above 1 MiB
  and being refused a default-branch deletion.
- Mirror sync through those routes: a full first sync, no transfer when nothing
  changed, a delta pack of a few hundred bytes for a new commit, and deleted
  branches disappearing.
- `TlsProxyTest` with real TLS sockets: traffic both ways, a client that
  saved the chain verifying by address through a reissue (and refused with
  another install's chain), and `stop()` closing an idle connection.
- `PinnedTrustManagerTest`: a reissued certificate with the pinned key is
  accepted and another key is refused.
- `SshHostKeyTest`: the host key is created once, a damaged file is replaced,
  and its fingerprint is the one `ssh-keygen` reports for the file.
- Request parsing, bounded uploads and the asset cache.

`JGitHttpCloneTest` is a live clone check and is skipped unless
`POCKETGIT_TEST_URL` (and optionally `POCKETGIT_TEST_TOKEN`) is set. It is the
single intentional skip. `GitHttpIntegrationTest` needs `git` on the `PATH`
(its one CLI case is skipped otherwise) and binds loopback ports; nothing else
does.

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
Index and SPA routes: `Cache-Control: no-cache` and `Vary: Accept-Encoding`.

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
server): log in and capture `/`, `/repos`, `/admin` and the repository tabs at
1440×1000, then 390×844 with the drawer. Assert
`document.documentElement.scrollWidth === document.documentElement.clientWidth`,
a rendered `h1`, and no page errors. Expected console noise: only the
pre-login `GET /api/v1/auth/me` 401. There should be no favicon 404.

## 3. API + git end-to-end suite

Prerequisites: a booted emulator or phone with HTTP port 18081 and
`adb forward tcp:28081 tcp:18081`. Then:

```sh
POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py
```

The script needs Python 3 with `requests`. It is additive: names get a unique
suffix from the time, so it can run repeatedly. It creates its own users and
repositories and exits non-zero on the first failure. `POCKETGIT_PASSWORD`
sets the admin password (default `password123`) and `POCKETGIT_EMU_HOST`
defaults to `10.0.2.2` for webhook delivery.

What the 109 checks cover:

- auth login, me and 401; invite and registration; disabled user;
- repo create and validation, visibility, public and private metadata;
- HTTP clone and push, collaborator READ/WRITE permissions and rejections;
- issues, comments and labels; same-repo PR diff and merge; tags;
  releases and assets (including multipart filename traversal); zip upload;
  search;
- repository ZIP export; webhook delivery, HMAC signature and the recorded
  deliveries (a success, a failure with its reason, manage access);
- forks, cross-repo PRs and upstream sync;
- stars, follows and the `scope=following` activity filter;
- orgs, members, teams, team repo access and last-owner protection;
- snapshot auth, backup-token read-only clone and rejected push;
- Git LFS: batch 401 with `LFS-Authenticate`, upload → PUT → idempotent,
  download bytes, hash mismatch 422, inventory, public anonymous download,
  pairing-token LFS read, snapshot `lfsObjects`, `/backup/v1/lfs` bytes;
- device revocation: the device is removed, its snapshot returns 401 and its
  clone fails, while another device's token stays valid;
- admin validation (ports, interval), storage facts and health fields.

It does not start a second emulator or drive the phone UI; the two-emulator
procedure is manual (section 6).

## 4. Emulator setup and phone-console checks

```sh
# from the Android SDK's emulator/ directory, with an AVD such as Pixel_9_API_35
emulator -avd <avd-name> -no-window -no-audio -no-boot-anim \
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
- **Storage**: used and free bytes, git/LFS/assets breakdown, repo size list.
- **Backup**: role block, pairing QR after Generate, device list. Revoking a
  device removes it from the list and from `GET /api/v1/admin/backup`.
- **Settings**: Resume after reboot switch, network fields, SSH host key
  fingerprint, sync interval.
- **Access & invites**, **Logs**, and the QR scanner permission and empty
  state.

### Upgrade check

1. On an emulator that still has the previous build with data, install the
   current APK over it with `adb install -r`.
2. Open the app and start the server: it shows the repositories and runs.
3. Copy the database out and confirm the schema moved from 3 to 4 with the old
   rows intact (the three files together: recent writes sit in the WAL):

   ```sh
   for f in pocketgit.db pocketgit.db-wal pocketgit.db-shm; do
     adb exec-out run-as com.pocketgit.host cat databases/$f > /tmp/$f
   done
   sqlite3 /tmp/pocketgit.db 'PRAGMA user_version; select count(*) from repos;'
   ```

Automation tips: tap the EditText bounds rather than the label text; use
`input keycombination 113 29` (Ctrl+A), keyevent 67 and `input text` to
replace a field; send Back (keyevent 4) only when `dumpsys input_method`
reports `mInputShown=true` (otherwise Back leaves the app). Password values
appear as bullets or empty in UI dumps.

### Reboot auto-start

1. Settings → **Resume after reboot** → the switch becomes checked.
2. `adb reboot`; wait for boot; re-apply `adb forward`.
3. Without opening the app, `curl .../api/v1/health` must return 200.
4. `adb shell dumpsys activity services com.pocketgit.host` should show
   `isForeground=true` and `types=0x40000000` (specialUse).

The manifest declares `FOREGROUND_SERVICE_SPECIAL_USE`,
`RECEIVE_BOOT_COMPLETED`, a `specialUse` service type and the
`PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property; the BootReceiver listens for
BOOT_COMPLETED and MY_PACKAGE_REPLACED and is gated by `server.auto_start`.

## 5. Git LFS real-client check

```sh
git clone http://admin:<password>@127.0.0.1:28081/admin/<repo>.git /tmp/lfs
cd /tmp/lfs
git lfs install --local
git lfs track '*.bin'
python3 -c "open('asset-large.bin','wb').write(bytes(range(256))*1024)"
git add .gitattributes asset-large.bin
git commit -m 'Add large binary with Git LFS'
git push origin main                # Uploading LFS objects: 100% (1/1)
git clone http://admin:<password>@127.0.0.1:28081/admin/<repo>.git /tmp/lfs2
cd /tmp/lfs2 && git lfs install --local && git lfs pull
cmp /tmp/lfs/asset-large.bin asset-large.bin   # identical
```

This creates a 262,144-byte object. `git lfs install --local` is needed in a
fresh clone of this harness because it uses a disposable git config; normal
users install LFS once per machine. LFS over SSH is not supported; use the
HTTP(S) remote.

## 6. Two-emulator pairing → sync (manual procedure)

Useful when changing sync, auth tokens, the snapshot format or LFS
replication. The API suite covers the snapshot, LFS, revocation and
read-access paths on one emulator; this procedure adds the real pairing.

1. On the first emulator, the primary has an admin account and repositories
   (public, private, org-owned and empty). Install PocketGit on a second AVD
   and complete its first-run setup.
2. On the primary, **Backup → Generate pairing code** (or
   `POST /api/v1/admin/backup/pairing`). The response is `{url, token, pin}`;
   the QR payload is `{type:"pocketgit-pair", url, token, pin}`. `pin` is
   the SHA-256 of the primary's HTTPS public key and is absent over HTTP.
3. On the replica, **Backup → Scan pairing QR code**, or enter the URL and
   token. The app syncs first and sets the role to REPLICA only once that sync
   has succeeded. A wrong address or token leaves it a primary and shows
   **Pairing failed**.
4. Verify on the replica: the same repository, user, issue, activity, org,
   team, star and `lfs_objects` counts; private and org repositories clone;
   `files/lfs/<repoId>/<oid>` exists for each LFS object; Last sync OK; the web
   UI shows the replica banner.
5. Push a commit on the primary. It uses the peer's saved URL and **that
   peer's own token** for `POST /backup/v1/sync-request`; the new commit must
   arrive through the push-triggered sync, not only on the timer.
6. HTTPS: on the primary's Settings turn on HTTPS → Save → Stop and Start,
   then generate a new pairing code. The URL starts with `https`, `pin` is
   set, and a replica paired with it pins the key and syncs. To prove
   the pin, reinstall the primary (or clear its data; on a rooted emulator
   deleting `files/server.p12` does the same), set it up again and start it:
   the key differs, so the already-paired replica refuses with *The primary's
   HTTPS key changed* until it is re-paired.
7. Promote on the replica: the old primary receives `/demote` and the roles
   swap. SSH clone and push can be checked alongside.

Emulator networking: each emulator has its own NAT, and two instances collide
on `10.0.2.16`. Route the replica's traffic for the primary's address through
the host:

```sh
# host: reach the primary
adb -s <primary-serial> forward tcp:28081 tcp:18081
# replica (an AVD image that allows root): send traffic for the primary
# to the host's loopback, which forwards it
adb -s <replica-serial> shell su root iptables -t nat -A OUTPUT \
  -d <primary-ip> -p tcp --dport <primary-port> \
  -j DNAT --to-destination 10.0.2.2:28081
```

Real phones on the same Wi-Fi need no such routing. The app prefers
`wlan` > `swlan` > `eth`/`en` > Tailscale > `tun` and deprioritises
`rmnet`, `ccmni` and peer-to-peer interfaces. For an Android 10 check, pair on
an API 29 AVD the same way and confirm the sync succeeds: that release lacks
the API 33-only `java.io` methods.

## 7. HTTPS, SSH and API validation one-offs

- HTTPS: `curl -k https://127.0.0.1:28081/api/v1/health`. Save the chain
  and clone with it as the CA, which fails unless the certificate names the
  address:

  ```sh
  openssl s_client -showcerts -connect 127.0.0.1:28081 </dev/null 2>/dev/null \
    | awk '/BEGIN CERTIFICATE/, /END CERTIFICATE/' > /tmp/pocketgit.pem
  openssl x509 -in /tmp/pocketgit.pem -text | grep -A1 'Subject Alternative Name'
  git -c http.sslCAInfo=/tmp/pocketgit.pem clone https://admin:<password>@127.0.0.1:28081/<owner>/<repo>.git
  ```

  `subjectAltName` must list `127.0.0.1`, `::1`, `localhost` and the
  emulator's own addresses (`ip -4 addr` on the device). On a rooted emulator,
  `ip addr add 10.0.2.99/24 dev eth0` changes the addresses: within one 30 s
  tick of the sync loop the log reads *HTTPS certificate issued for this
  phone's addresses*, the new address is in `subjectAltName`, and the same
  clone still verifies. `POST /api/v1/admin/backup/pairing` returns a `pin`
  equal to the SHA-256 of the key in the saved chain.
- SSH: `sshHostKeyFingerprint` in `/api/v1/health` equals
  `ssh-keygen -lf <(ssh-keyscan -p 2223 127.0.0.1 2>/dev/null)` on the
  forwarded port and what the phone shows under Settings → Network. Add an
  Ed25519 key under Account or with `POST /api/v1/account/ssh-keys`; forward
  `2223→2222`; clone with
  `GIT_SSH_COMMAND='ssh -i <key> -p 2223 -o StrictHostKeyChecking=no'`.
- Admin validation: `PATCH /admin/server` with `httpPort` 0, `httpPort` 18080,
  equal HTTP and SSH ports or `syncIntervalMinutes` 0 → 400. The status
  includes the `storage` facts.
- SPA deep links such as `/owner/repo` return `index.html`; a missing
  `/assets/...` returns 404 rather than HTML; an unknown path returns the
  not-found page.

## 8. Known gaps in coverage

- The API routes (`RepoRoutes`, `OrgRoutes`, `LfsRoutes`) and the phone
  console need Room and Android, so they have no JVM tests. The emulator
  layers are their only automated coverage.
- No device-camera QR scan is exercised automatically; unit tests cover the
  payload round trip, and the two-emulator procedure can use the URL and
  token.
- No hosted CI, load or performance testing, process-death testing, or
  OEM-specific battery and autostart checks.
- An emulator does not reproduce a physical phone's thermal or battery
  behaviour.

---

[← Documentation index](README.md)
