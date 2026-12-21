# Changelog

PocketGit is documented in milestones (v1, v1.1, v1.2). The Android
`versionName` is an independent build field; the milestone names here and in
the guides identify the feature set.

## v1.2 — Interface, LFS and revocable backups (current)

### Added

- **Web glassmorphism redesign** with responsive sidebar and drawer, overview
  dashboard, repositories list, reusable design components and dark aurora theme.
- **Repository tabs**: Files, Commits, Branches, Issues, Pull requests,
  Releases, Large files and Settings. Settings covers description/visibility,
  collaborators, webhooks and delete.
- **Release asset upload and download UI**, repository ZIP export, issue and PR
  close/reopen, and repo-wide LFS inventory with setup commands.
- **Git LFS 2.x basic transfer**: batch, object upload/download, SHA-256
  verification, 100 MB per-object limit, snapshot metadata and replica sync.
- **Per-device backup tokens**: one token per authorized phone, revocable from
  the phone console or web admin. Revocation cuts snapshot, LFS and read-only
  git access immediately without affecting other devices.
- **Swiss Minimalism phone host console**: Server / Storage / Backup / Settings,
  URL QR, storage dashboard, revoke dialog, reboot-resume switch.
- **Resume after reboot** via BootReceiver and a `specialUse` foreground service.
- **Follow** label for watch and a real `?scope=following` Activity filter.
- Admin storage facts from `/admin/server`; health includes name, role, ports;
  `X-PocketGit-Device` names backup peers.
- Docs restructured into this `docs/` directory with task guides, reference,
  testing and decision records; added `scripts/check_docs.py` link/anchor
  validation.

### Changed

- Web builds are route-split; repo tabs and Markdown libraries load on demand.
  Build-time gzip twins are served with `Content-Encoding: gzip`; hashed assets
  get an immutable cache. Initial JS ~134 kB raw / 51 kB gzip (was 223/76).
- Phone settings and lists refresh when entering a tab. Replica mutations are
  blocked in the UI as well as by the API.
- Backup pairing tokens no longer expire after 30 days; each one is tied to a
  single authorized device until revoked.
- App-private storage is the single storage model.

### Fixed

- Watch no longer pretends to affect activity: the new Following filter works.
- Admin server status no longer contains removed SAF fields; storage facts now
  report actual local usage.
- Copy and wording that referenced the old mirror, shared folder picker and
  phone repository management was removed.
- LFS media-type handling: 401 bodies use `application/vnd.git-lfs+json` rather
  than turning into 406; oversized/mismatched uploads are rejected safely.
- **Android 10–12 replica sync:** sync and JGit 6 used API 33-only `java.io`
  methods (`readAllBytes`/`readNBytes`), so QR pairing recorded the replica's
  IP on the primary and then reported `Replica sync failed: Snapshot request
  failed`. Replaced those calls, switched to Java 8-compatible JGit 5.13, and
  made the API 33 Ed25519 fingerprint path reflective.
- **First HTTPS start:** Android's limited built-in `BC` provider shadowed the
  bundled BouncyCastle provider, so the first certificate generation failed
  with `X.509 not found` unless the SSH server had previously replaced the
  provider. Certificate generation now installs the bundled provider first.

### Removed (owner-approved)

- The SAF shared-folder mirror (best-effort copy, never restored, no LFS).
- The web server settings form (network settings live on the phone because they
  require a phone-side restart).
- Phone repository create/delete forms (bypassed permission and replica guards).

### Verification

- 40 JVM unit tests: 39 pass, 1 env-gated skip.
- 105 checks in `scripts/e2e_api.py`.
- Android lint (minSdk 29): 0 errors; API 29 emulator: QR pairing → HTTPS
  sync mirrored repos, issues, organizations and LFS successfully.
- Chrome 1440/390 screenshots, uiautomator phone checks, real git-lfs 3.8.1
  upload/clone/smudge, and reboot auto-start.

## v1.1 — Forks, community, organizations

- Forks with fork networks, cross-repo pull requests and upstream sync.
- Stars, activity feed, organizations, org members and teams with repo access.
- QR scanner crash fixes; HTTPS pairing; read-only private/org/empty repo sync;
  replica URL header for push-triggered sync; 82-check E2E suite.

## v1.0 — Initial release

- Native Compose host GUI, embedded Ktor and sshd, JGit git engine, Room
  persistence, invite-only accounts, PATs and SSH keys.
- Repositories with file browsing, commits, diffs, branches/tags, releases,
  issues, labels, comments, same-repo pull requests, search and webhooks.
- Primary + replica backup via QR/token; manual promotion.
- Vue 3 SPA serving visitors, signed-in users and admins.
