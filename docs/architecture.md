# Architecture

PocketGit is a self-contained git host that runs as a single Android
application. This page is the technical map: components, storage, protocols and
the reasoning behind the non-obvious parts. Product decisions are recorded in
[Decisions](decisions.md) and exact HTTP shapes are in [API](api.md).

## System map

```mermaid
flowchart LR
  Browser["Browser / web SPA"] -->|/api/v1 + SPA| Ktor
  GitHTTP["git client (HTTP)"] -->|smart HTTP + Git LFS| Ktor
  GitSSH["git client (SSH)"] --> SSHD
  Peer["backup phone"] -->|/backup/v1| Ktor

  subgraph Phone["Android phone — PocketGitService (specialUse)"]
    Ktor["Ktor (Netty) + optional TlsProxy"]
    SSHD["Apache MINA sshd"]
    Git["GitService (JGit)"]
    LFS["LfsStore"]
    DB["Room SQLite v3"]
    Sync["SyncEngine"]
    Ktor --> Git
    Ktor --> LFS
    Ktor --> DB
    SSHD --> Git
    Sync --> DB
    Sync --> Git
    Sync --> LFS
  end

  Files["filesDir: repos/, release-assets/, lfs/"] --- Git
  Files --- LFS
```

Everything runs in one app process. `PocketGitApp` is the composition root:
it builds the database, `GitService`, `StorageManager`, `LfsStore`,
`AuthService`, `WebhookService`, `SyncEngine`, `ServerServices`, the SSH
server and `PocketGitServer`.

`PocketGitService` is a foreground service with type `specialUse`; it calls
`PocketGitServer.start()` and cancels the sync timer on stop. Start and stop
are serialised by a lifecycle mutex, so a stop that lands during a start waits
for it and then really shuts the engine down. A failed start (port taken,
unreadable certificate) tears down whatever came up, logs `Server start
failed on port N: …` and returns false; the service then stops itself instead
of showing a "running" notification with nothing behind it. `BootReceiver`
(optional, `server.auto_start`) starts the same service after
`BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`.

## Request paths

| Entry | Path | Handler |
|---|---|---|
| Web SPA | everything else | `spaRoutes` → assets `web/*`, or `web/index.html` for extensionless routes |
| REST API | `/api/v1/*` | `apiRoutes`, `repoRoutes`, `orgRoutes`, plus `/activity` |
| Git smart HTTP | `/<owner>/<repo>.git/info/refs`, `.../git-upload-pack`, `.../git-receive-pack` | `gitHttpRoutes` |
| Git LFS | `/<owner>/<repo>.git/info/lfs/objects/batch`, `.../objects/{oid}` | `lfsRoutes` |
| Backup | `/backup/v1/*` | token-authenticated snapshot, assets, LFS, demote, status, sync-request |
| SSH | configurable port (2222) | `git-upload-pack` / `git-receive-pack` commands only |

Git/LFS route patterns are exact, not tailcards: a tailcard there previously
swallowed `/assets/*.js` and broke the SPA. The SPA fallback uses
`call.request.path()` (Ktor 3's tailcard parameter is unreliable) and returns
404 for missing file-like assets instead of HTML.

### Request pipeline and git transfers

Ktor's Netty engine runs the call pipeline on its event loop. Every handler
here reads SQLite or the object database, so `PocketGitServer` moves the
pipeline to `Dispatchers.IO` at the `Setup` phase and keeps the loop free to
accept and pump other connections.

Git pack exchanges never sit in the heap: a clone's pack is streamed to the
response with `respondOutputStream` as JGit writes it, and a push is spooled
to a temporary file (1 GiB cap) before `ReceivePack` indexes it. The upload-pack
negotiation itself is read whole with a 16 MiB cap. Post-push work
(webhooks, replica notifications) runs on a background scope, so a slow or
unreachable receiver never holds a push response or an SSH channel open. The
same ref update happens behind git's back when the API merges a PR, commits an
upload, syncs a fork or creates a tag: those go through the same
`PushHandler`, so hooks and replicas hear of them too.

A `PreReceiveHook` shared by HTTP and SSH refuses to delete the branch HEAD
points at: a bare repository without its default branch has nothing to clone.

### HTTPS

Ktor 3.0.3 exposes no `ssl()` connector here. In HTTPS mode Ktor binds
`127.0.0.1:18080`; a pure-JDK `TlsProxy` terminates TLS on the configured
port with a generated PKCS12 certificate and pumps both directions
concurrently. Running the pumps sequentially deadlocked the response.

Each open connection parks two threads in blocking reads for as long as it
lasts, so the proxy has its own thread pool rather than `Dispatchers.IO`,
which also serves request handlers and streamed bodies. `stop()` closes the
listener and every tracked socket: cancelling threads alone never unblocks a
socket read. A handshake that never starts times out after 30 s.

`CertGenerator` writes the keystore atomically and names the server in a
`subjectAltName` extension (browsers match the host against it, never the CN,
so a certificate without it cannot even be clicked through), plus `localhost`
and `127.0.0.1`. At start the keystore is replaced when it is unreadable,
issued for another server name, or within 30 days of expiry.

## Storage and data

All data is inside Android's app-private `filesDir`:

```
filesDir/repos/<owner>/<repo>.git/          bare JGit repositories
filesDir/release-assets/<repoId>/<releaseId>/…  uploaded release assets
filesDir/lfs/<repoId>/<oid>                 Git LFS objects (SHA-256, hex id)
filesDir/pocketgit.db                       Room metadata (schema v3)
```

JGit needs real `java.io.File` paths, so this is the single working store.
The old SAF mirror was removed: it was best-effort, never auto-restored, and
omitted LFS. Uninstall or clear-data deletes every hosted byte. A replica and
ZIP download are the copy mechanisms. Repository deletion removes its git
directory, LFS rows/files and release-asset directory.

**Room v3** includes the original account/repository/issue/PR/release/webhook
tables, organizations/teams, stars/follows/activity, plus:
- `lfs_objects (repoId, oid, size, createdAt)` — composite primary key;
- `backup_peers.token` — raw per-device token (device-local only);
- `backup_peers.tokenHash` — SHA-256 used for validation.

`MIGRATION_1_2` added orgs/teams/forks/stars/watches/activities.
`MIGRATION_2_3` adds `lfs_objects` and the token column, backfilling legacy
tokens from the old settings key. Other migrations are explicit; destructive
migration is only a fallback for unrecoverable dev DBs.

### What a snapshot contains

`SnapshotDto` (versioned JSON with defaults and `ignoreUnknownKeys`) carries:
users, invites, PATs, SSH keys, repos, collaborators, issues/comments/labels,
pull requests/comments, releases/assets metadata, webhooks, orgs/members,
teams/members/repo access, stars, follows, activities, and **lfsObjects**.
It does **not** contain server settings, sessions, backup device rows/tokens or
webhook delivery records. Sessions are cleared on import by design because
user ids are replaced and browser sessions are device-local.

## Identities and authorization

- First-run creates one admin. Everyone else joins by single-use invite code
  (7 days). Passwords use PBKDF2-HMAC-SHA256 with per-user salt; sessions
  (30 days), PATs and invite codes are stored hashed.
- Session cookie `pocketgit_session` authenticates the web UI. REST accepts
  `Authorization: Bearer <PAT>`. Git HTTP accepts Basic with password, PAT as
  password, or Bearer PAT. SSH accepts password or a registered public key.
- Effective repo access: global admin → repo owner (or org owner) → highest
  team role → direct collaborator. Roles: READ, WRITE, ADMIN. Public repos are
  anonymously readable.
- A replica (`server.role = REPLICA`) rejects writes at the API helper level
  (`requirePrimary`), in git receive-pack, in LFS upload and in the phone UI.
- Pairing tokens (see below) are not user identities. They permit only
  snapshot/asset/LFS download and git `upload-pack` for authorized devices.

See [Security model](security.md) for threat model and limitations.

## Git transport

- **HTTP** is built directly on JGit `UploadPack`/`ReceivePack` (not a
  servlet): `info/refs?service=...`, `POST .../git-upload-pack` and
  `git-receive-pack`. The HTTP handlers set `setBiDirectionalPipe(false)`;
  401 responses carry `WWW-Authenticate: Basic`; gzip-compressed request
  bodies are inflated. Connections close after each response because
  Android's `HttpURLConnection` hung reusing keep-alive after git POSTs.
- Upload-pack allows anonymous view of public repos, a user with view access,
  or a valid backup token (read-only). Receive-pack requires a real user with
  write access on a primary. `ReceivePack.postReceiveHook` records activity
  and timestamps, runs webhooks, and (on a primary) notifies replicas.
- **SSH** uses Apache MINA sshd; only the two git commands are allowed.
  Ed25519 and RSA pushing/cloning were verified. SSH has no LFS authenticate
  command, so LFS is HTTP(S)-only.
- **Archive upload** clones to a temp directory, validates zip-slip targets,
  writes the tree, commits (default branch) and pushes. ZIP export walks the
  tree into a `ZipOutputStream`.

## Git LFS

Implemented per Git LFS 2.x **basic transfer**:

```
POST /<owner>/<repo>.git/info/lfs/objects/batch
PUT  /<owner>/<repo>.git/info/lfs/objects/<oid>
GET  /<owner>/<repo>.git/info/lfs/objects/<oid>
```

- Object ids are lowercase SHA-256. Uploads stream to a temp file while
  hashing; the file is renamed and the `lfs_objects` row written only after
  OID match and a `LFS_MAX_OBJECT_BYTES = 100 MiB` check. Mismatch → 422,
  too large → 413. Uploads are idempotent; existing objects omit actions.
- Batch requests have media type `application/vnd.git-lfs+json`. That type is
  registered with Ktor ContentNegotiation (otherwise ErrorDto becomes 406) and
  the batch is decoded explicitly with a dedicated JSON codec. Action URLs are
  absolute, built from the Host header and the HTTPS setting (so they work
  through TlsProxy).
- Upload requires primary + write; download follows repo view rules: public
  anonymous, private via user/pairing token. 401 carries
  `LFS-Authenticate: Basic realm="PocketGit"`. The server does not implement
  file locking or a verify action.
- `GET /api/v1/repos/{owner}/{repo}/lfs` feeds the **Large files** tab.
- `lfs_objects` is included in snapshots. After import, `SyncEngine` streams
  missing objects via `GET /backup/v1/lfs/{repoId}/{oid}` to
  `filesDir/lfs/<repoId>/<oid>`. A failed LFS download fails the sync: a
  pointer commit without its bytes is not a valid mirror. Repo ZIP export
  includes pointer files only (that is what git stores).

## Backup protocol

**Roles.** One primary is source of truth; replicas mirror it and reject
writes. Promotion is manual.

**Pairing.** Generating a code creates a new `backup_peers` row and a random
token; the QR is `{type:"pocketgit-pair", url, token}` (the URL uses
`https://` when HTTPS is enabled; `localIpAddress()` prefers Wi-Fi/Ethernet
over cellular). There is no expiry. Each device has its own token. Validation
is a hash lookup in `backup_peers`; revocation deletes that row and takes
effect immediately for snapshot, LFS and git upload-pack. `backup_peers` is
never in a snapshot.

**Pull.** `SyncEngine.pullFromPrimary(base, token)`:

1. `GET /backup/v1/snapshot` with `Authorization: Bearer <token>`,
   `X-PocketGit-Replica-Url` and `X-PocketGit-Device`.
2. For every repo in the snapshot (resolve owner names from snapshot, not
   local DB): smart-HTTP upload-pack via a raw socket, writing a packfile,
   force-updating refs. Empty repos create a bare repo and default-branch HEAD.
   JGit's own HTTP transport stalled on Android between info/refs and upload.
3. Import the snapshot in one Room transaction (wipe synced tables, insert
   rows preserving ids, clear sessions). Primary wins.
4. Download missing release assets via `/backup/v1/asset/{id}`.
5. Download missing LFS objects via `/backup/v1/lfs/{repoId}/{oid}` with
   streamed file IO.

**Push notification.** The first snapshot request records the replica's URL
and device name on its peer row. After each push, the primary sends
`POST /backup/v1/sync-request` to each peer URL using **that peer's own
token**. A replica also pulls every `syncIntervalMinutes` and on manual
`Sync now`. Replica read access includes private and org-owned repos; the
token is never valid for receive-pack or LFS upload.

**Promotion.** The replica calls the old primary's `/backup/v1/demote`
(best-effort), then flips its role. No automatic failover/quorum exists.

See [Backup and restore](backup-and-restore.md) for procedures and caveats.

## Web front end

- **Vue 3 + TypeScript + Vite**, one SPA bundled into `web/dist` and copied to
  the APK assets by `syncWebAssets`; served from app assets (no network
  needed from the phone).
- **Glassmorphism design system** in `web/src/style.css`: dark aurora field,
  translucent glass panels (backdrop blur, inset highlight), gradient accent,
  responsive sidebar/drawer, toast system, focus-visible outlines,
  reduced-motion support. Shared components include AppIcon, PageHeader,
  MarkdownView, EmptyState and DiffView.
- **Information architecture:** Overview, Repositories, Activity,
  Organizations, Account, Server admin; repository tabs Files, Commits,
  Branches, Issues, Pull requests, Releases, Large files, Settings. Admin
  network settings are read-only; backup device revocation is here and on the
  phone.
- **Performance:** lazy route imports and async repo tab components; marked and
  DOMPurify are loaded by MarkdownView only. The Vite build emits gzip twins in
  `dist/precompressed` with a `.gzbin` suffix because Android aapt strips
  `.gz` names. The server picks the twin when `Accept-Encoding: gzip` is
  present, adds `Content-Encoding`/`Vary` and marks hashed assets immutable
  for a year (index is no-cache). Router-view key is `route.path`, so query
  changes (repo tabs/search) are handled by watchers without remounting the
  page. Initial JS is ~134 kB raw / 51 kB gzip (was 223/76 before this round).
- **Failing fast:** every API request has a 30 s timeout (uploads 10 min), so a
  sleeping or unreachable phone produces a message instead of an endless
  spinner. Unknown paths render a 404 page. A file above the server's preview
  limit says so, and a patch the server cut short is marked as truncated.
- **Static assets:** APK asset bytes (plain and gzip) are cached in memory in
  a size-bounded LRU, so the bundle is decompressed once per process rather
  than on every page load. `Accept-Encoding` is parsed with q-values, so
  `gzip;q=0` is honoured.

## Phone console

- **Compose + Material 3 (re-themed, not default)**: off-white paper, near-black
  ink, typography-led hierarchy, hairlines, square corners, rare signal red.
  Reusable primitives live in `ui/Theme.kt`; screens in `ui/Screens.kt`.
- Four tabs: Server (status, URL, QR, SSH), Storage (usage breakdown, repo
  size list), Backup (role block, pairing QR, device revocation, replica form),
  Settings (always-on, network, sync interval, accessibility to subpages).
  Subpages: Access & invites, Logs, QR scanner. There is no repository
  management on the phone.
- `MainViewModel` observes StateFlows for server/storage/repos/peers/logs.
  Entering a tab calls `refresh()` so counts reflect admin/API changes.
- The screen content deliberately lives in the app; the web workspace is the
  editing surface.

## Android-specific transport notes

- Android lacks `javax.management` and its built-in BC provider lacks
  X25519/SHA-256/Ed25519. PocketGit ships two tiny `javax.management` stubs,
  swaps in BouncyCastle 1.79 and registers EdDSA/Ed25519 pieces for sshd.
  Fingerprints are computed from the SSH wire blob, not via sshd's util.
  Exec commands run on a dedicated thread to avoid blocking sshd's channel.
- The foreground service is `specialUse` with the required
  `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` property and
  `FOREGROUND_SERVICE_SPECIAL_USE` permission. This avoids Android 15's
  six-hour dataSync limit. `BootReceiver` is exported for system broadcasts
  and gated by `server.auto_start`.
- Raw-socket upload-pack is used for replica sync because JGit's
  HttpURLConnection-based transport stalls on Android. The mirror tells the
  primary what it already has (`have` lines followed directly by `done`, as
  git sends it), so a sync fetches a small delta pack instead of the whole
  repository; when nothing moved it skips the transfer entirely. Before each
  fetch the advertised refs are compared with the local ones, and refs only
  move once every advertised object is present locally. A flush-pkt between
  the haves and `done` made JGit answer with a bare ACK and no pack.
- The HTTPS sync channel pins the primary's certificate instead of trusting
  anything that answers: the pairing QR carries its SHA-256 (`cert`), and a
  manual pairing learns it on the first successful sync. See
  [Security](security.md#transport).

## Known bounds

- LAN/VPN only; no rate limiting, MFA, CA-issued TLS, PAT scopes, LFS locks,
  LFS over SSH, automatic failover, rename, or rich diff UI.
- Git LFS per-object limit 100 MiB; no total quota beyond disk.
- Request limits (413 above): 2 MiB blob preview, 512 KiB per patch, 256 MiB
  web upload (1 GiB expanded), 512 MiB release asset, 1 GiB per git push.
- Snapshot is a full metadata JSON plus repo/LFS fetch, not an encrypted
  backup archive.
- Webhook only delivers `push`; in-memory logs keep 200 entries.
- Full guidance: [Security](security.md) · [Operations](operations.md) ·
  [Design decisions](decisions.md).

## Verification snapshot

The code is verified with 96 JVM unit tests (95 pass, 1 env-gated skip),
including an integration test that runs the real git routes on the embedded
Netty engine with the real `git` CLI (clone, chunked push, default-branch
protection) and the replica mirror against them (full, unchanged and
incremental syncs). Earlier rounds also ran the 105-check
`scripts/e2e_api.py` suite against an API 35 emulator, Chrome
desktop/mobile screenshots, uiautomator phone checks, real git-lfs 3.8.1 and a
reboot auto-start check; those have not been repeated on the code from the
unreleased audit. See [Testing](testing.md) for the reproducible matrix
and the exact commands.

---

[← Documentation index](README.md)
