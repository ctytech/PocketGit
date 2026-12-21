# Roadmap

## Earlier rounds — complete

- **v1**: native Compose host GUI, embedded Ktor + sshd, smart HTTP git, repos,
  file browsing, commit history, diffs, branches/tags, releases/assets, issues
  with labels, same-repo PRs, search, REST API + webhooks, invite-only accounts,
  PATs/SSH keys, primary+replica QR backup, manual promotion. 33 unit tests.
- **v1.1**: forks + cross-repo PRs + upstream sync; stars, activity and
  organizations/teams; QR scan crash fix; HTTPS pairing, replica URL header,
  per-peer read access for private/org/empty repos; a 82-check E2E suite.
- **v1.2 — this round**: design + clarity + Git LFS.

## v1.2 — Glass web, Swiss phone, Git LFS, revocable backups

### Web GUI redesign + performance

- [x] Glassmorphism design system: aurora field, translucent panels with backdrop
  blur, gradient accent, geometric icon set, responsive sidebar, mobile drawer,
  toasts, reduced-motion and focus states.
- [x] New information architecture: Overview dashboard, Repositories list,
  Activity with All/Following, Organizations, Account, Server admin; global
  search; repository tabs Files / Commits / Branches / Issues / Pull requests /
  Releases / Large files / Settings.
- [x] Missing feature UI added: repository settings/collaborators/webhooks/delete,
  release asset upload + download, LFS inventory/help, repo ZIP export,
  issue and PR close/reopen, admin backup-device revocation, invite deletion.
- [x] Performance: lazy routes and async repo tabs; marked/DOMPurify lazy-loaded;
  gzip precompressed assets served with Content-Encoding (plus immutable cache
  for hashed assets); initial JS ~134 kB raw / 51 kB gzip (was 223/76 kB).
- [x] Removed (owner-approved) the web server-settings form; server facts are
  read-only there now. Network settings are device-local on the phone.

### Phone app: Swiss Minimalism + host console

- [x] Off-white/black Swiss typography, hairline rules, square corners, signal
  red only for danger, numbered sections. Four tabs: Server / Storage /
  Backup / Settings.
- [x] Server: live URL, copy, URL QR dialog, SSH URL, at-a-glance counts.
- [x] Storage dashboard: total bytes, free space, git/LFS/assets split, per-repo
  size/LFS count, web link, uninstall warning. Phone repo create/delete and
  SAF picker/mirror removed (owner-approved) — the phone is a host console.
- [x] Backup: per-device pairing QR; device list with last sync, device name;
  revoke with confirmation; replica sync/promotion flow.
- [x] Settings: resume-after-reboot switch; network/HTTPS fields; sync interval.
- [x] Refresh lists/storage when entering a tab; no stale counts after web/admin
  changes.
- [x] Always-on: foreground service switched from dataSync to specialUse
  (avoids Android 15 dataSync 6-hour limit) + BootReceiver auto-restart tested
  by rebooting the emulator.
- [x] Removed the contradictory Watch marker; owner chose to keep and fix it:
  UI says Follow; Activity ?scope=following filters to followed repos.

### Git LFS

- [x] Room v3 lfs_objects table + migration; per-repo content-addressed object
  store at files/lfs/<repoId>/<oid>, 100 MB limit, SHA-256 verification.
- [x] Standard LFS basic transfer: batch (upload/download, object-level errors),
  PUT/GET object endpoints, LFS-Authenticate challenges and vnd.git-lfs+json
  content negotiation.
- [x] Auth reuses git credentials and pairing token read access; uploads need
  primary + write. Revoking a device also cuts its LFS access.
- [x] Web **Large files** repo tab with inventory + setup commands.
- [x] Snapshot includes lfsObjects; replica sync downloads missing objects via
  /backup/v1/lfs/{repoId}/{oid} using streamed file IO.
- [x] Tests: LFS store unit tests (hash, mismatch, size limit, delete), 105-check
  E2E additions, real git-lfs 3.8.1 upload/clone/smudge test.

### Backup token safety, always-on usability and other practical additions

- [x] Per-device backup tokens replace one global token. Generate adds an
  authorized device; revoke (phone/phone & web admin) invalidates its snapshot,
  LFS and read-only git access immediately. Other devices unaffected. No 30-day
  expiry; the UI says "valid until you revoke".
- [x] Device name from X-PocketGit-Device; replica URL from
  X-PocketGit-Replica-Url; push notify uses each peer's own token.
- [x] Repository ZIP export; server-side /health includes name/role/ports;
  admin shows storage facts; diagnostics logs.
- [x] Link/story warnings: private app storage is deleted on uninstall — pair
  a backup phone.

### Verification

- [x] 39 unit tests: 38 pass, 1 env-gated skip.
- [x] scripts/e2e_api.py: 105 checks pass (LFS batch/hash/mismatch/idempotence,
  public anonymous LFS downloads, revoked token cut-off, token isolation,
  snapshot LFS metadata + backup object download, zip export, Following filter,
  storage status).
- [x] Chrome screenshots (desktop 1440 + mobile 390) verified glass layout,
  no horizontal overflow, gzip/cache headers. Phone screens checked with
  uiautomator + screenshots; real device revoke UI; reboot auto-start.

## Deliberately deferred

- Automatic failover / split-brain handling
- Public-internet hardening (rate limiting, domain/TLS CA support)
- Git LFS file locking API
- Repo renaming (would change clone URLs and backup paths)

## Deliberately removed (owner-approved in this round)

- SAF shared-folder mirror (stale, never restored, omitted LFS)
- Web server settings form (phone-local restart semantics); API validation stays
- Phone repo create/delete forms (bypassed API permission/replica guards)
- Watch marker-only semantics (replaced with Follow + real Activity filter)
