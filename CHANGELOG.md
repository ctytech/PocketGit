# Changelog

PocketGit is documented in milestones (v1, v1.1, v1.2). The Android
`versionName` is an independent build field; the milestone names here and in
the guides identify the feature set.

## Unreleased — code audit: correctness, efficiency, robustness

A full audit of the server, transport, sync, routes, phone console and web UI.
The JVM suite grew from 40 to 96 tests, including a new integration test that
runs real `git` against the embedded server. It does not reach everything: the
API routes and the phone console's pairing flow need Room/Android, and the
HTTPS, SSH and end-to-end replica-sync changes need a device or the emulator.
Those were built and linted but not exercised — see *Verification* at the end
of this section.

### Upgrade notes

- **HTTPS certificate is reissued on first start.** The new certificate
  carries a `subjectAltName` entry (browsers refuse one without it). Clients
  that trusted the old certificate must trust the new one; replicas that
  paired over HTTPS are unaffected because nothing was pinned before.
- **Replica sync now pins the primary's certificate** (from the pairing QR, or
  learned on the first successful sync). After a primary regenerates its
  certificate — server name change, expiry, reinstall — pair its replicas
  again. Until then the sync stops with *The primary's HTTPS certificate
  changed*.
- **Git pushes over HTTPS are limited to 1 GiB.** Larger history goes through
  Git LFS or several pushes.
- **Web uploads are limited** to 256 MiB compressed (1 GiB expanded), release
  assets to 512 MiB, blob previews to 2 MiB (413 with the reason).

### Fixed

- **Replica sync could silently corrupt the mirror.** The incremental fetch
  sent a flush-pkt between its `have` lines and `done`; JGit answered with a
  bare ACK and no packfile, yet the refs were moved anyway, so the replica
  ended up pointing at objects it never received. The request now has the
  form git itself sends, and refs only move once every advertised object is
  present locally.
- **Every sync re-downloaded the whole repository** and left another full pack
  behind. Syncs are now incremental (a small delta pack for a new commit) and
  skip the transfer entirely when nothing moved.
- **Git over HTTP held every clone and push in the heap**, which could take
  the phone's memory on a large repository. Fetches stream to the response and
  pushes are spooled to disk. Push handling no longer blocks the Netty event
  loop while webhooks and replica notifications run.
- **Anonymous clones of public repositories** and **owner names typed in
  another case** work over git HTTP (both were refused/not found in an
  earlier draft of this transport); the default branch can no longer be
  deleted over HTTP or SSH, which left a repository un-clonable.
- **Issue and PR numbers** could collide when two were opened at once; they
  are now allocated in a transaction. Repository deletion cascades in one
  transaction, including webhook deliveries and LFS metadata.
- **Missing route:** `PATCH /repos/{owner}/{repo}/pulls/{number}` (documented
  and used by the web UI) is implemented.
- **Sub-folder listings** of a repository tree returned nothing for the
  folder's own entries; tarball uploads lost executable and symlink bits;
  uploaded trees were not written in git's canonical order; a failed branch
  push was reported as success; deleted files appeared as `/dev/null` in
  diffs; deleting a tag that did not exist answered 204; a PR diff included
  commits already on the base branch; a tar.gz handle leaked on error.
- **Merges, web uploads, fork syncs and tags made through the API** never
  reached webhooks or replicas. They now go through the same path as a git
  push.
- **Server lifecycle:** a start that failed (port in use, bad certificate)
  left the engine or proxy running; a stop during a start left a zombie
  engine. Start/stop are serialised, failures are cleaned up and logged, and
  the foreground service stops itself rather than claiming to run.
- **First sync after start** waited a whole interval; a freshly paired replica
  now catches up right away, and a changed interval applies within 30 s.
- **The TLS proxy** shared `Dispatchers.IO` with request handlers (two parked
  threads per HTTPS connection) and could not stop its pumps; it has its own
  pool and `stop()` closes live connections.
- **Self-signed certificate had no `subjectAltName`**, which browsers reject
  without a "proceed" option. The keystore is written atomically and replaced
  when damaged, renamed or near expiry.
- **Pairing turned the phone into a replica before the first sync**; a wrong
  address or token left it rejecting pushes with no data. The role changes
  only after a successful sync.
- **Visible-in-logs list crashed** when two entries shared a millisecond; the
  QR code was drawn pixel by pixel on the main thread; the activity feed and
  repository lists issued several queries per row; the web SPA decompressed
  its bundle from the APK on every request and reused a cached asset only
  when `gzip` appeared anywhere in `Accept-Encoding`.
- Registration races (single-use invites, unique usernames), a malformed
  stored hash that crashed login, and unknown enum values that silently fell
  back to defaults — notably a repository becoming **public**.
- Web: unknown paths rendered a blank page, requests could wait forever, a
  too-large file showed "could not read", and an added line starting with
  `---` was coloured as a diff header.

### Added

- Certificate pinning for replica sync; pairing QR and API carry the primary's
  certificate SHA-256 (`cert`).
- `truncated` on diff files, 413 with the limit for oversized requests, strict
  validation (400 with the reason) across the API.
- Tests: auth concurrency, sync wire format, mirror sync against the real git
  routes, real `git` CLI clone/push, TLS proxy round trip, trust manager,
  certificate generator, bounded uploads, asset cache.

### Verification

- 96 JVM unit tests: 95 pass, 1 env-gated skip. Every code commit builds and
  passes them on its own; the debug build, Android lint (0 errors) and the
  web build pass.
- **Not repeated on this code:** the 105-check `scripts/e2e_api.py` suite, the
  Android 10 QR-pairing HTTPS sync, the browser and phone-console checks, the
  reboot auto-start test and the real git-lfs round trip. The v1.2 results
  below describe the previous build. Run them before a release.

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
- **Third-party notices**: `THIRD_PARTY_NOTICES.md` is generated by
  `scripts/generate_notices.py` from the resolved dependencies, shipped as
  `assets/licenses.md`, served at `/licenses.md`, rendered at `/licenses` in
  the web UI and readable from Settings on the phone. The build fails without
  it, and the LICENSE/NOTICE files libraries ship are kept in the APK.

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
- **License compliance:** the APK carried no notices for its MIT, BSD and
  Apache-2.0 dependencies (AGP's default packaging rules dropped the LICENSE
  and NOTICE files they ship), the web bundle lost marked's license header,
  and the Feather-derived icons were unattributed. The generated notices, the
  kept license files and a preserved header close these gaps.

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
