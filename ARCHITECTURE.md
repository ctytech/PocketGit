# PocketGit architecture

This is the current product contract after the v1.2 redesign. It supersedes
the older v1/v1.1 notes where the phone was also a repository editor and the
SAF mirror was offered as a second storage tier.

## Confirmed product decisions

| Area | Decision |
|---|---|
| Host app | Native Kotlin + Jetpack Compose, minSdk 29, targetSdk 35, Swiss Minimalism, black/white host console |
| Git engine | JGit; hosting/auth/UI/backup logic written from scratch |
| HTTP server | Ktor embedded in a foreground Service declared as `specialUse` |
| SSH server | Apache MINA sshd, configurable port (default 2222) |
| Web GUI | Vue 3 + TypeScript + Vite, glassmorphism, one SPA, server-admin view, bundled into APK assets |
| Network | LAN + Tailscale/VPN only. HTTPS optional (self-signed), HTTP by default |
| Accounts | Admin + invite-only; phone setup creates admin. Web session cookie; HTTP git Basic password/PAT; SSH keys+password |
| Storage | **App-private files only** — repos, release assets and Git LFS objects. Room (SQLite) for metadata. No SAF mirror. |
| Backup | One primary + replicas; **per-device revocable tokens**; snapshot + repos + LFS; automatic after push + timer; manual promotion, primary wins |
| Always-on | Foreground `specialUse` service; opt-in BootReceiver restarts it after reboot |
| UI split | Phone = host console (Server, Storage, Backup, Settings). Web = repository workspace + site admin |
| Git LFS | LFS 2.x basic transfer: batch + object upload/download; 100 MB per object; no locks |
| Test status | 39 unit tests (38 pass, 1 env-gated skip), 105 E2E checks, Chrome screenshots, uiautomator checks |
| Project | PocketGit, MIT. No GitHub remote until the owner approves open-sourcing |

### Removed after owner approval (v1.2)

- **SAF shared-folder mirror.** It only copied best-effort, never auto-restored,
  did not delete old copies, and omitted LFS — false confidence. The working
  store is now the single, honest storage location; replicas and ZIP exports
  are the supported copies. Onboarding no longer asks for a folder.
- **Web server settings form.** Ports/HTTPS are device-local and only apply
  after a phone-side restart; the web UI now shows server facts read-only and
  points to the phone Settings tab. The PATCH API remains available for
  automation and validation.
- **Phone repository create/delete forms.** They bypassed the API permission
  and replica-read-only checks and duplicated the web workspace. The phone's
  old Repos tab is now **Storage** (usage, per-repo sizes, LFS counts, repo
  list, link to the web GUI). Repository changes go through the web/API only.
- **Watch as a meaningless marker.** Owner asked to keep and fix it instead:
  it is labelled **Follow**; `GET /api/v1/activity?scope=following` genuinely
  filters to followed repos and the Activity page has All / Following tabs.

## Process model

```
MainActivity (Swiss Minimalism host console)
        |
PocketGitService (foreground, type: specialUse)
        |
        +-- Ktor server (HTTP + optional HTTPS via TlsProxy)
        |      +-- SPA static files (assets/web, precompressed/gzip)
        |      +-- /api/v1/*          REST JSON API (session cookie / Bearer PAT)
        |      +-- /<owner>/<repo>.git/*  smart HTTP
        |      +-- /<owner>/<repo>.git/info/lfs/*  Git LFS batch + objects
        |      +-- /backup/v1/*       per-device-token replica sync
        +-- Apache sshd (git-upload-pack / git-receive-pack only)
        +-- Sync scheduler (replica pull timer; primary push notify)
        +-- BootReceiver (optional: restarts service after BOOT_COMPLETED)
```

The service holds a `PocketGitServer`; Compose observes server state through
StateFlows. Switching tabs triggers `MainViewModel.refresh()` so list/count
state reflects web/admin changes. Stopping the service stops HTTP, SSH and
the sync timer.

## Storage (app-private only)

All hosted bytes are in the app sandbox under `filesDir`:

```
filesDir/repos/<owner>/<repo>.git/    bare git repositories (JGit File paths)
filesDir/release-assets/<repoId>/<releaseId>/...  uploaded release assets
filesDir/lfs/<repoId>/<oid>          Git LFS objects, content addressed
filesDir/pocketgit.db                Room database
```

Repo deletion removes its git directory, LFS rows/files, release rows and
release-asset directory. Uninstalling the app or clearing app data deletes
every hosted byte — the phone GUI and docs say this explicitly. Copies are:
a paired backup phone (replica) and the web repository ZIP download.

Schema is Room v3 (`MIGRATION_2_3` adds `lfs_objects` and
`backup_peers.token`; the v2→v3 token backfill copies the legacy global token
to existing peers so old pairs keep working).

## Accounts and auth

- Passwords use PBKDF2-HMAC-SHA256 with per-user salt. Sessions, PATs and
  invite codes stay hashed. Sessions are device-local and cleared on snapshot
  import (user IDs are replaced).
- Git HTTP accepts Basic password, Basic PAT-as-password, or Bearer PAT.
  Public repos allow unauthenticated clone; push requires write access and a
  primary. SSH accepts password or a registered public key.
- A primary's backup token is accepted as a read-only git HTTP credential
  (Bearer or Basic with the token as password) and for LFS download batches.
  It never authenticates as a user and never permits receive-pack or LFS upload.

### Per-device backup tokens

`backup_peers` is the authorization list:

| Column | Use |
|---|---|
| label | friendly device name (set from `X-PocketGit-Device` on first contact, else "Backup device N") |
| url | replica base URL, learned from `X-PocketGit-Replica-Url` |
| tokenHash | SHA-256 of the device's token (validation) |
| token | raw token, device-local only (needed to POST that replica's sync-request) |
| pairedAt / lastSyncAt / lastSyncOk | status for phone and web admin |

- `POST /api/v1/admin/backup/pairing` creates a **new peer row with its own
  random token**. There is no global token and no 30-day expiry; tokens last
  until that device is revoked. The QR encodes `{type:"pocketgit-pair",url,token}`.
- `isValidPairingToken(token)` is true iff the device is PRIMARY and some
  `backup_peers` row has that hash. `DELETE /api/v1/admin/backup/peers/{id}`
  deletes the row → snapshot, LFS backup access, LFS batch download and
  read-only git HTTP all fail immediately for that device; other devices
  are unaffected. Phone and web admin can both revoke.
- `PushHandler` notifies each peer with that peer's own raw token. Replicas
  authenticate to the primary with the token they saved at pairing time.
- `X-PocketGit-Device` supplies the Android model name for a nicer label.
- Legacy `server.backup_pairing*` settings are read only by the v2→v3 migration.

## Git LFS

Git LFS 2.x **basic** transfer is implemented beside smart HTTP:

```
POST /<owner>/<repo>.git/info/lfs/objects/batch
PUT  /<owner>/<repo>.git/info/lfs/objects/<oid>
GET  /<owner>/<repo>.git/info/lfs/objects/<oid>
```

- OID = lowercase SHA-256. Upload streams to a temp file, hashes while
  writing, verifies the OID and enforces `LFS_MAX_OBJECT_BYTES = 100 MiB`
  before an atomic rename and DB row. Hash mismatch is 422; too large 413.
- Batch requests are manually decoded with a dedicated JSON codec because
  Git LFS uses `application/vnd.git-lfs+json` (not Ktor's application/json).
  Content negotiation registers that media type too so error bodies don't
  turn into 406. Responses use absolute object URLs built from the Host
  header plus the server's HTTPS setting (works through TlsProxy).
- Upload requires primary + write access. Downloads follow repo view rules:
  public anonymous, private via user/pairing token. 401 responses carry
  `LFS-Authenticate: Basic realm="PocketGit"` (plus WWW-Authenticate).
- Batch is idempotent: an existing object gets no upload action; missing
  download objects return an object-level 404 error. Uploads are 200 and
  downloads are served as `application/octet-stream`. File locking API is out
  of scope (documented on the web LFS tab and in API.md).
- A repo's LFS inventory is `GET /api/v1/repos/{owner}/{repo}/lfs`
  (`objects[]`, `totalBytes`, `limitBytes`), shown on the web **Large files** tab.
- Backup: `SnapshotDto.lfsObjects` lists metadata; after snapshot import,
  `SyncEngine` streams missing objects from `GET /backup/v1/lfs/{repoId}/{oid}`
  (pairing-token auth) into `filesDir/lfs/<repoId>/<oid>`. A failed LFS
  download fails the sync (a pointer without bytes is not a valid mirror).
  Release assets can also be downloaded through the streaming helper.
- The repo ZIP export includes LFS pointer files only (the pointers are what
  git tracks); large-file bytes live in the LFS object store.

## Backup sync

- **Pairing.** Primary generates a random token via the phone Backup screen
  or web admin; creates a peer row with label "Backup device N". QR payload:
  `{type:"pocketgit-pair",url,token}`; URL uses https when HTTPS enabled and
  `localIpAddress()` prefers Wi-Fi/Ethernet over cellular, falls back to VPN.
  Replica stores URL + token and becomes REPLICA.
- **Pull order** (`SyncEngine.pullFromPrimary`): fetch DB snapshot JSON,
  fetch every bare repo over HTTP (raw-socket upload-pack; JGit's
  HttpURLConnection transport stalls on Android), import snapshot in one
  transaction (primary wins), fetch missing release assets, then LFS objects.
  Empty (no-commit) repos still create a bare repo and set default-branch
  HEAD. Replica read access includes private and org-owned repos via the
  pairing token; git receive-pack still requires a real writer.
- **Push notification.** Snapshot requests carry `X-PocketGit-Replica-Url`
  (and `X-PocketGit-Device`). `recordReplicaContact` stores the URL and last
  sync on the matching peer; after every push the primary POSTs
  `/backup/v1/sync-request` to each peer with that peer's token. Replicas
  also pull on a timer (default 5 min, 1–1440 allowed).
- **Replica is read-only.** HTTP/SSH push, LFS upload and REST mutations
  reject on a replica. Web shows a global read-only banner via /health;
  phone hides/blocks mutations. Snapshots clear device-local sessions.
- **Promotion.** A replica's phone "Promote to primary" calls the old primary
  `/backup/v1/demote` then flips its own role. Manual only (avoid
  split-brain). Extra local admin changes require the role guard.
- **Revocation** is per peer, never global.

## Android transport notes (verified on API 35)

- **sshd on Android**: Android lacks `javax.management`, and its BC provider
  lacks X25519/SHA-256/Ed25519. PocketGit replaces the BC provider with
  bundled BC 1.79, registers EdDSA/Ed25519 pieces, and ships two tiny
  `javax.management` stubs. SSH fingerprints are computed from the wire blob.
  Exec runs on a dedicated thread to avoid sshd channel-thread deadlocks.
- **Ktor HTTPS**: Ktor 3.0.3 exposes no ssl() DSL here; HTTPS mode binds Ktor
  to 127.0.0.1:18080 behind a JDK `TlsProxy` with a generated PKCS12 cert.
  Both pump directions run concurrently (sequential pumps hung).
- **SPA routing**: git/LFS routes match exact path shapes; the SPA tailcard
  derives the path from `request.path()` and returns a real 404 for missing
  file-like assets. A route-param change reloads because the router-view key
  is `route.path`; query changes (repo tabs/search) are handled by watchers so
  tabs don't remount the whole page.
- **Git HTTP**: UploadPack/ReceivePack use `setBiDirectionalPipe(false)`
  for HTTP; 401 carries WWW-Authenticate Basic; gzip request bodies are
  inflated (JGit clients gzip).
- **Replica transport**: raw-socket upload-pack, force-update refs, TLS
  trust for the primary's self-signed cert (token still required). Large
  LFS/assets use streamed file downloads.
- **Foreground service**: declared `specialUse` with the required
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property and
  `FOREGROUND_SERVICE_SPECIAL_USE` permission. This avoids the Android 15
  6-hour dataSync cap. `BootReceiver` handles BOOT_COMPLETED and
  MY_PACKAGE_REPLACED; it starts the service only when `server.auto_start`
  is true. Tested by rebooting the emulator and curling health.

## Web front end

- **Design:** dark aurora background, glass panels (backdrop blur, translucent
  gradient, inset highlight), gradient accents, geometric SVG icons, responsive
  sidebar/topbar, mobile drawer, reduced-motion support, focus outlines.
- **Information architecture:** sidebar Overview / Repositories / Activity /
  Organizations / Account / Server admin; top global search; new repo CTA;
  repo tabs Files / Commits / Branches / Issues / Pull requests / Releases /
  Large files / Settings; admin page has device revocation and read-only
  server facts (no network settings form).
- **Performance:** routes are lazily imported; repo tabs are async components;
  marked + DOMPurify are imported only by MarkdownView; Vite makes
  content-hashed chunks; the build emits `.gzbin` twins under
  `dist/precompressed` (aapt strips/renames .gz, hence .gzbin) and the server
  serves them with `Content-Encoding: gzip` + `Vary: Accept-Encoding`.
  Assets get a one-year immutable cache, index gets no-cache. Initial JS is
  ~134 kB raw / ~51 kB gzip vs 223 kB / 76 kB before this round. `api.ts`
  avoids JSON headers for GETs, and lists/tab queries are fetched in parallel.
- **Feature completeness:** repo settings (description/visibility,
  collaborators, webhooks, delete with confirm), release asset upload/download,
  LFS inventory + setup help, ZIP export, issue close/reopen, PR close/reopen,
  following filter, admin device revoke, invite deletion.

## Phone host console

- Four bottom sections with numeric index typography: **Server**, **Storage**,
  **Backup**, **Settings**. Subpages: Access & invites, Server logs, QR scanner.
- Server: RUNNING/STOPPED block, start/stop, live web URL + copy, QR dialog,
  SSH URL; at-a-glance counts. Storage: used bytes, device free, breakdown
  git/LFS/assets, repo-size list, web GUI link, uninstall warning. Backup:
  PRIMARY/REPLICA block, pairing QR (URL+token, no expiry), per-device list
  with revoke confirmation, replica sync/promotion, pairing form. Settings:
  resume-after-reboot switch, app settings, ports/HTTPS, sync interval,
  access/logs links, version/storage path.
- No repo create/delete, SAF picker or SAF copy paths. All screens use the
  shared Theme.kt tokens and square/typographic primitives.

## Verification summary

39 unit tests: 38 pass, 1 env-gated skip (JGitHttpCloneTest needs
POCKETGIT_TEST_URL). `scripts/e2e_api.py`: **105 checks pass** against the
API 35 emulator (adds Git LFS batch/upload/download/hash-mismatch, repo ZIP,
Following filter, per-device revoke snapshot/git/LFS cut-off and token
isolation, snapshot LFS metadata+bytes, storage stats). Chrome via Playwright
checked desktop and 390px layouts with no horizontal overflow; phone screens
were checked with uiautomator + screenshots; reboot auto-start was tested
end-to-end; real git-lfs 3.8.1 uploaded and re-downloaded a 256 KB object.
