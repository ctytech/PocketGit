# PocketGit architecture

Decisions below were confirmed with the project owner before implementation.
They are not defaults chosen by the implementer.

## Confirmed decisions

| Area | Decision |
|---|---|
| Host app | Native Kotlin + Jetpack Compose, minSdk 29, targetSdk 35 |
| Git engine | JGit (hosting/auth/UI/backup logic written from scratch) |
| HTTP server | Ktor (CIO engine) embedded in a foreground `Service` |
| SSH server | Apache MINA sshd, configurable port (default 2222), SSH keys + password |
| Web GUI | Vue 3 + TypeScript + Vite, one SPA, role-based views, bundled into APK assets |
| Network | LAN + Tailscale/VPN only. HTTPS optional (self-signed, generated on setup), HTTP by default |
| Accounts | Admin + invite-only. First-run phone wizard creates the admin; invites are codes shown in the GUI (no email). Web session cookie; HTTP git via Basic password or PAT |
| Storage | SAF user-picked shared folder + Room (SQLite). See "Storage: the JGit/SAF constraint" below |
| Backup | 1 primary + replicas, syncing bare repos + DB. QR + token pairing, auto after push + 5-min timer (configurable), backup API + git fetch. Manual promotion, primary wins |
| v1 features | Repos (public/private), browsing, README, history, diffs, branches, tags, releases + assets, issues, same-repo PRs + merge, search, REST API, webhooks |
| Deferred | Forks, stars/watch/activity feed, organizations/teams (permissions are owner + direct collaborators) |
| Project | PocketGit, MIT. No GitHub remote until the owner approves open-sourcing |

## Process model

```
MainActivity (Compose GUI)
        |
PocketGitService (foreground, type: dataSync)
        |
        +-- Ktor server (HTTP + optional HTTPS)
        |      +-- SPA static files (assets/web)
        |      +-- /api/v1/*          REST JSON API (session cookie / Bearer PAT)
        |      +-- /<owner>/<repo>.git/*  smart HTTP (JGit UploadPack/ReceivePack)
        |      +-- /backup/v1/*       token-authenticated replica sync
        +-- Apache sshd (git-upload-pack / git-receive-pack only)
        +-- Sync scheduler (replica pull timer; primary push notification)
```

The service holds a `PocketGitServer` instance; the Compose GUI observes
server state through a `StateFlow`. Stopping the service stops HTTP, SSH,
and sync.

## Storage: the JGit/SAF constraint

JGit operates on real `java.io.File` paths. A SAF tree URI gives access only
through `ContentResolver`/`DocumentFile`, not raw `File` access — and on
Android 10+ an app cannot write arbitrary shared-storage paths with `File`
without `MANAGE_EXTERNAL_STORAGE`.

PocketGit therefore uses a two-tier model, documented here instead of hidden:

1. **Working store (app-private)**: `filesDir/repos/<owner>/<repo>.git` and
   the Room database. All JGit operations and all live reads/writes happen
   here. This is what makes git correct and testable.
2. **SAF folder (user-visible, shared)**: the folder picked in the setup
   wizard. After every repo creation, push, merge, and deletion, the bare
   repo directory is mirrored to the SAF folder via `DocumentFile` copies.
   DB snapshots and release assets are also written there. On startup the
   mirror is reconciled: repos present only in the SAF folder are copied
   back into the working store.

The phone GUI shows both locations and the last mirror result. If no SAF
folder is picked, the working store still works; mirroring is skipped.
This is a known limitation of combining SAF with JGit, not a claim that
git runs directly on SAF files.

## Data model (Room)

Users, invites, sessions, personal access tokens, SSH keys, repos,
collaborators, issues, issue comments, labels, issue labels, pull requests,
PR comments, releases, release assets (metadata), webhooks, webhook
deliveries, backup peers, and a key/value settings table (server port,
HTTPS flag, SSH port, sync interval, server role, backup credentials).

Passwords are PBKDF2-HMAC-SHA256 with per-user salt. PATs, invite codes,
and session tokens are stored as SHA-256 hashes. Git HTTP accepts Basic
auth with either the password or a PAT (as password or Bearer). SSH accepts
password auth and public-key auth against the SSH keys table.

## Backup sync

- Pairing: primary generates a random token, stores it in `backup_peers`,
  and displays a QR code encoding `{url, token}`. The replica stores the
  primary URL + token and sets role `REPLICA`.
- Pull (replica -> primary): after a push on the primary, the primary sends
  `POST /backup/v1/sync-request` to each replica; replicas also pull every
  `syncIntervalMinutes` (default 5). A pull fetches each repo over HTTP git
  (backup token as Basic password) and imports a DB snapshot from
  `GET /backup/v1/snapshot`.
- Primary wins: snapshot import replaces local rows by primary key in a
  transaction. Replicas reject pushes (HTTP and SSH) while they are replicas.
- Promotion: a replica's phone GUI "Promote to primary" flips its role and
  tries to notify the old primary (`POST /backup/v1/demote`), which flips
  itself to replica. Promotion is manual — no automatic failover, to avoid
  split-brain.

## Git transport

Smart HTTP is implemented directly on JGit's `UploadPack` / `ReceivePack`
(`info/refs?service=...`, `POST .../git-upload-pack`, `POST .../git-receive-pack`),
not via a servlet container. SSH runs the same pack classes over sshd
channel streams. Web upload clones the bare repo to a temp directory,
extracts the archive, commits, and pushes back.

## Android-specific transport notes (verified on the API 35 emulator)

- **sshd on Android**: Android's runtime has no `javax.management`, and its
  built-in `BC` provider lacks the X25519/SHA-256/Ed25519 services sshd
  needs, so sshd's default provider discovery fails class resolution.
  PocketGit therefore replaces Android's `BC` provider with the bundled
  BouncyCastle 1.79 provider, registers the BC and EdDSA registrars,
  registers the Ed25519 key decoder directly, and builds the server via
  `ServerBuilder` with explicit kex/signature/compression factory sets.
  Two minimal `javax.management` stub classes (`ReflectionException`,
  `MBeanException`) are shipped for resolution. SSH fingerprints are
  computed by `SshFingerprints` from the wire-format blob, not via sshd's
  `KeyUtils`. Exec commands run on a dedicated thread (blocking pack I/O
  on sshd's channel thread deadlocks its async streams).
- **Ktor HTTPS**: Ktor 3.0.3 exposes no `ssl()` connector DSL here, so when
  HTTPS is enabled the Ktor engine binds `127.0.0.1:18080` and a JDK
  `TlsProxy` terminates TLS on the public port with the generated
  self-signed PKCS12 keystore. Its two byte pumps must run concurrently —
  sequential pumps deadlock (the response direction never starts until the
  client disconnects), which made HTTPS hang before this was fixed.
- **SPA routing**: git HTTP handlers match only the exact
  `/{owner}/{repo}/info/refs` and `/{owner}/{repo}/{action}` endpoints.
  A tailcard there swallowed every >=2-segment request (including
  `/assets/*.js`) and 404'd before the SPA handler ran, leaving a
  title-only page. The SPA handler derives the path from
  `request.path()` (Ktor 3's `{...}` parameter is unreliable) and returns
  a real 404 for missing file-like assets instead of index.html.
- **Git HTTP**: `UploadPack`/`ReceivePack` default to bi-directional-pipe
  mode (advertise-refs-first, for SSH); the HTTP handlers set
  `setBiDirectionalPipe(false)`. 401 responses carry
  `WWW-Authenticate: Basic` so git clients send credentials. POST bodies
  are buffered and decompressed when `Content-Encoding: gzip` (JGit
  clients gzip; Ktor does not decompress).
- **Replica sync transport**: JGit's `HttpURLConnection`-based
  `TransportHttp` stalls on Android between the info/refs GET and the
  upload-pack POST, so `SyncEngine` fetches repos with a raw-socket
  smart-HTTP upload-pack client (GET info/refs, POST want + done, import
  the packfile with `PackParser`, force-update refs) instead.
- **Orgs/forks (schema v2, `MIGRATION_1_2`)**: org-owned repos carry
  `ownerOrgId` (user `ownerId` = 0); forks carry `forkOfId` /
  `forkNetworkId`. Effective repo access resolves admin > org owner >
  highest team access > direct collaborator (`AuthService.repoAccess`).
  Forks are local bare clones; sync fetches upstream branches into
  `refs/remotes/upstream/*` and fast-forwards non-diverged local
  branches; cross-repo PRs merge via a temp clone with a `fork` remote.
  Stars/watches/activity are plain tables in the DB snapshot, so replica
  sync carries them with the rest of the metadata.
- **Emulator note**: port 8080 is held by an emulator-side listener, so
  emulator verification uses port 18081 (changed in the phone GUI).

## Verification without multimodal

No screenshot inspection is used. Verification is: `./gradlew test` /
`assembleDebug`, emulator install, `curl` against the running server,
real `git clone`/`push` via `adb reverse`, and `uiautomator dump` hierarchy
assertions for the Compose GUI. See `TESTING.md` and `scripts/verify.sh`.
