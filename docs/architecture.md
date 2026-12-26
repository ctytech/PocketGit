# Architecture

PocketGit is a self-contained git host that runs as a single Android
application. This page is the technical map: components, storage, protocols
and the reasoning behind the non-obvious parts. The reasoning behind product
choices is in [Design decisions](decisions.md); exact HTTP shapes are in
[API](api.md).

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

`PocketGitService` is a foreground service of type `specialUse`. It calls
`PocketGitServer.start()` and cancels the sync timer on stop.

- Start and stop are serialised by a lifecycle mutex: a stop that lands
  during a start waits for it, then really shuts the engine down.
- A failed start (port taken, unreadable certificate) tears down whatever
  came up, logs `Server start failed on port N: …` and returns false. The
  service then stops itself instead of showing a "running" notification with
  nothing behind it.
- `BootReceiver`, gated by `server.auto_start`, starts the same service after
  `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`.

## Request paths

| Entry | Path | Handler |
|---|---|---|
| Web SPA | everything else | `spaRoutes` → assets `web/*`, or `web/index.html` for extensionless routes |
| REST API | `/api/v1/*` | `apiRoutes`, `repoRoutes`, `orgRoutes`, plus `/activity` |
| Git smart HTTP | `/<owner>/<repo>.git/info/refs`, `.../git-upload-pack`, `.../git-receive-pack` | `gitHttpRoutes` |
| Git LFS | `/<owner>/<repo>.git/info/lfs/objects/batch`, `.../objects/{oid}` | `lfsRoutes` |
| Backup | `/backup/v1/*` | token-authenticated snapshot, assets, LFS, demote, status, sync-request |
| SSH | configurable port (2222) | `git-upload-pack` / `git-receive-pack` commands only |

Git and LFS route patterns are exact rather than tailcards: a tailcard would
also capture SPA assets such as `/assets/*.js`. The SPA fallback uses
`call.request.path()` (Ktor 3's tailcard parameter is unreliable) and answers
404 for missing file-like paths instead of HTML.

### Request pipeline and git transfers

Ktor's Netty engine runs the call pipeline on its event loop. Every handler
here reads SQLite or the object database, so `PocketGitServer` moves the
pipeline to `Dispatchers.IO` at the `Setup` phase and keeps the loop free to
accept and pump other connections.

Git pack exchanges never sit in the heap: a clone's pack is streamed to the
response with `respondOutputStream` as JGit writes it, and a push is spooled
to a temporary file (1 GiB cap) before `ReceivePack` indexes it. The
upload-pack negotiation itself is read whole with a 16 MiB cap. Post-push
work (webhooks, replica notifications) runs on a background scope, so a slow
or unreachable receiver never holds a push response or an SSH channel open.

A `PreReceiveHook` shared by HTTP and SSH refuses to delete the branch HEAD
points at: a bare repository without its default branch has nothing to clone.

### HTTPS

Ktor 3.0.3 exposes no `ssl()` connector here. In HTTPS mode Ktor binds
`127.0.0.1:18080`; a pure-JDK `TlsProxy` terminates TLS on the configured
port with a generated PKCS12 keystore and pumps both directions
concurrently — HTTP is full-duplex, so pumping one direction at a time
deadlocks an exchange.

Each open connection parks two threads in blocking reads for as long as it
lasts, so the proxy has its own thread pool rather than `Dispatchers.IO`,
which also serves request handlers and streamed bodies. `stop()` closes the
listener and every tracked socket, because cancelling threads alone never
unblocks a socket read. A handshake that never starts times out after 30 s.

`CertGenerator` writes the keystore atomically. One key pair per install
signs two certificates: a root (`PocketGit Root`, valid for ten years) and a
server certificate issued by it. The server certificate carries a
`subjectAltName` extension — browsers match the host against it, never the
CN — naming the server (`PocketGit`), `localhost`, both loopback addresses and
every IPv4 address the phone serves on (Wi-Fi, Ethernet, VPN). A client that
trusts the root can verify a connection made by any of them.

The server certificate is reissued when the keystore is unreadable, does not
name an address the phone now has, was written for another server name, or is
within 30 days of expiry; a root in its last month is replaced as well. At
start every case is checked; the sync loop then compares the address list on
each 30 s tick and rechecks the rest every 24 h — a phone often starts before
Wi-Fi has an address. The key pair stays, and so does the root until it nears
expiry: replicas that pin the key stay paired, and a client that saved the
chain keeps verifying. Only an unreadable keystore gets a new key. The proxy
picks up the new certificate on its next connection, and connections that are
already open keep their session. A certificate names at most 32 addresses,
the current ones first.

## Storage and data

All data is inside Android's app-private `filesDir`:

```
filesDir/repos/<owner>/<repo>.git/          bare JGit repositories
filesDir/release-assets/<repoId>/<releaseId>/…  uploaded release assets
filesDir/lfs/<repoId>/<oid>                 Git LFS objects (SHA-256, hex id)
filesDir/pocketgit.db                       Room metadata (schema v4)
```

JGit needs real `java.io.File` paths, so this is the single working store.
There is no shared-folder mirror: a copy outside the sandbox would be
best-effort, would not restore by itself and would omit LFS. Uninstall or
clear-data deletes every hosted byte; a replica and a ZIP download are the
copy mechanisms. Repository deletion removes its git directory, its LFS rows
and files and its release-asset directory.

**Room schema version 4** holds the account, repository, issue, pull request,
release and webhook tables; organizations and teams; stars, follows and
activity; and:

- `lfs_objects (repoId, oid, size, createdAt)` with a composite primary key;
- `backup_peers.token`, the raw per-device token, used only to notify that
  replica;
- `backup_peers.tokenHash`, the SHA-256 used to validate it;
- `webhook_deliveries.error`, why a delivery did not reach its receiver.

Migrations from schema versions 1, 2 and 3 are shipped.
`fallbackToDestructiveMigration()` is wired in as the last resort for a
database with no migration path: it discards every table, which is why a
downgrade is unsupported.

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
  bodies are inflated. Every git response carries `Connection: close`, because
  Android's `HttpURLConnection` can stall when it reuses a keep-alive
  connection for the next git POST.
- Upload-pack allows anonymous view of public repos, a user with view access,
  or a valid backup token (read-only). Receive-pack requires a real user with
  write access on a primary. After a push has landed, `PushHandler` records
  the activity, then runs webhooks and notifies replicas in the background.
- **SSH** uses Apache MINA sshd; only the two git commands are allowed. RSA
  and Ed25519 keys are accepted. SSH has no LFS authenticate command, so LFS
  is HTTP(S)-only.
- **Archive upload** spools the archive to a temporary file, reads it once,
  rejects zip-slip targets and writes a tree in git's canonical order plus a
  commit on the default branch of the bare repository. ZIP export walks the
  tree into a `ZipOutputStream` that streams to the response.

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
token; the QR is `{type:"pocketgit-pair", url, token, pin}` (the URL uses
`https://` when HTTPS is enabled; `pin` is the SHA-256 of the primary's HTTPS
public key, absent over HTTP; `localIpAddress()` prefers Wi-Fi/Ethernet over
cellular). There is
no expiry. Each device has its own token. Validation is a hash lookup in
`backup_peers`; revocation deletes that row and takes effect immediately for
snapshot, LFS and git upload-pack. `backup_peers` is never in a snapshot.

**Pull.** `SyncEngine.pullFromPrimary(base, token)`:

1. `GET /backup/v1/snapshot` with `Authorization: Bearer <token>`,
   `X-PocketGit-Replica-Url` and `X-PocketGit-Device`.
2. For every repo in the snapshot (owner names resolved from the snapshot,
   not the local database): `RepoMirror.fetch` over a raw socket. It fetches
   the ref advertisement and transfers nothing when it matches the local
   refs. Otherwise it requests a pack with `have` lines for up to 32 local
   refs followed directly by `done`, imports it, moves every advertised ref
   to its sha and deletes refs the primary no longer has — only once every
   advertised object is present locally. Empty repos become a bare repo with
   a default-branch HEAD. JGit's own HTTP transport is not used: it stalls on
   Android between `info/refs` and the upload.
3. Import the snapshot in one Room transaction (wipe synced tables, insert
   rows preserving ids, clear sessions). Primary wins.
4. Download missing release assets via `/backup/v1/asset/{id}`.
5. Download missing LFS objects via `/backup/v1/lfs/{repoId}/{oid}`, streamed
   to disk.
6. Remove repositories, assets and LFS objects the primary no longer has,
   and persist the public key learned over HTTPS.

**Timer and push notification.** The first snapshot request records the
replica's URL and device name on its peer row. After each push, the primary
sends `POST /backup/v1/sync-request` to each peer URL, authenticated with
**that peer's own token**. The replica's sync loop starts 5 s after the
server and then checks every 30 s whether `syncIntervalMinutes` have passed
since the last sync; **Sync now** pulls immediately. Replica read access
includes private and org-owned repos; the token is never valid for
receive-pack or LFS upload.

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
  network settings are read-only, and the page shows the SSH host key
  fingerprint; backup device revocation is here and on the phone.
- **Performance:** lazy route imports and async repo tab components; marked and
  DOMPurify are loaded by MarkdownView only. The Vite build emits gzip twins in
  `dist/precompressed` with a `.gzbin` suffix because Android aapt strips
  `.gz` names. The server picks the twin when `Accept-Encoding: gzip` is
  present, adds `Content-Encoding`/`Vary` and marks hashed assets immutable
  for a year (index is no-cache). Router-view key is `route.path`, so query
  changes (repo tabs/search) are handled by watchers without remounting the
  page. Initial JS is about 135 kB raw / 51 kB gzip.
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
  Settings (always-on, network with the SSH host key fingerprint, sync
  interval, access to subpages).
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
  repository; when nothing moved it skips the transfer entirely. No flush-pkt
  may separate the haves from `done`: it ends the negotiation round and JGit
  then answers with a bare ACK and no pack. Before each ref update the
  advertised objects are checked to be present locally.
- The HTTPS sync channel pins the primary's public key instead of trusting
  anything that answers: the pairing QR carries its SHA-256 (`pin`), and a
  manual pairing learns it on the first successful sync. A reissued
  certificate with the same key stays trusted. See
  [Security](security.md#transport).

## Known bounds

- LAN/VPN only; no rate limiting, MFA, CA-issued TLS, PAT scopes, LFS locks,
  LFS over SSH, automatic failover, rename, or rich diff UI.
- The HTTPS root is the phone's own and the certificate names IPv4 addresses
  only. Each client has to be given the chain once, and a replica that paired
  over HTTP learned the primary's key from the first device that answered.
- Git LFS per-object limit 100 MiB; no total quota beyond disk.
- Request limits (413 above): 2 MiB blob preview, 512 KiB per patch, 256 MiB
  web upload (1 GiB expanded), 512 MiB release asset, 1 GiB per git push.
- Snapshot is a full metadata JSON plus repo/LFS fetch, not an encrypted
  backup archive.
- Webhook only delivers `push`; deliveries are listed per hook (the latest 50
  are kept) and are not retried. In-memory logs keep 200 entries.
- Full guidance: [Security](security.md) · [Operations](operations.md) ·
  [Design decisions](decisions.md).

## Verification

The JVM suite has 106 tests: 105 pass, 1 is skipped unless its environment is
configured. An integration test runs the real git routes on the embedded
Netty engine with the real `git` CLI — clone, chunked push, default-branch
protection — and drives the replica mirror against them for a full, an
unchanged and an incremental sync. Real TLS sockets check the proxy, and the
SSH host key fingerprint is compared with what `ssh-keygen` reports.

On an API 35 emulator the 109-check API/git suite, the upgrade from database
schema 3 and the two-emulator sync over HTTPS pass; the browser pass, the
reboot check, a real Git LFS round trip and an SSH clone were not run on the
current build. [Testing](testing.md) has the commands and the status of each
layer.

---

[← Documentation index](README.md)
