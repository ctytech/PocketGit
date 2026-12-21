# Decisions

Short decision records for choices that shape PocketGit. "Accepted" means the
behaviour is in the current milestone. This is where product-level changes
and deliberately removed features are recorded so future work does not
re-invent them.

## D-001 — Phone as host console; web as workspace

**Status:** Accepted (v1.2 refocus).
**Context:** On a phone, repo editing is cramped; duplicate admin flows had
inconsistent permission checks.
**Decision:** The native app owns server lifecycle, connection details,
storage health, backups, network settings, accounts and logs. Repository
creation/editing/issue/PR/release UI lives only in the web workspace.
**Consequence:** No phone repo create/delete buttons (removed with owner
approval); phone screens are simpler and respect the same API rules.

## D-002 — App-private storage only; remove SAF mirror

**Status:** Accepted (v1.2, owner-approved removal of the old mirror).
**Context:** JGit needs real files, so hosting uses `filesDir`. The old
"SAF folder mirror" was best-effort, never restored automatically, did not
clean stale copies and omitted LFS.
**Decision:** Files live only in app-private storage:
`filesDir/repos`, `filesDir/release-assets`, `filesDir/lfs`, plus Room.
No shared folder picker.
**Consequence:** Uninstall deletes data — the app warns and backup/ZIP is the
copy mechanism. Storage is one coherent source of truth.

## D-003 — One revocable token per backup device

**Status:** Accepted (v1.2).
**Context:** A single global pairing token (with 30-day expiry) could not be
revoked for one phone, and notifications could not use a per-peer secret.
**Decision:** `POST /admin/backup/pairing` creates a new `backup_peers` row
with its own random token. Token = credential until that row is deleted.
`DELETE /admin/backup/peers/{id}` is the revoke action. Hash for validation;
raw token device-local for outgoing notifications. No expiry.
**Consequence:** Lost phones can be cut off immediately without breaking other
replicas. Legacy shared-token pairs keep working after migration but need a
re-pair to gain individual revocation. Backup lists and QR/token must be
treated as secrets.

## D-004 — Git LFS basic transfer, HTTP(S) only

**Status:** Accepted.
**Context:** Personal projects contain large media; Git LFS is the standard
client protocol.
**Decision:** Implement Git LFS 2.x basic transfer (`batch`, `upload`,
`download`) in the embedded server and in backup sync. Store objects by
SHA-256 under `files/lfs/<repoId>/<oid>`; 100 MiB per-object cap; no locks;
HTTPS and HTTP both supported; successful upload is idempotent.
**Consequence:** LFS over SSH remotes is not implemented (ordinary git over SSH
still is). Large assets beyond the limit go to Releases. Snapshot includes
LFS metadata; a missing object fails the replica sync.

## D-005 — Manual promotion, primary wins

**Status:** Accepted (kept from v1).
**Context:** Automatic failover requires quorum/lease logic and invites
split-brain on a phone network.
**Decision:** Replicas are read-only; promotion is a manual confirmation on the
replica, which also asks the old primary to demote. Snapshot import replaces
rows and never merges conflicts.
**Consequence:** No automatic failover. Two primaries must be avoided
operationally; the docs give a failover playbook.

## D-006 — Always-on uses specialUse and opt-in boot resume

**Status:** Accepted (v1.2).
**Context:** Android 15 limits `dataSync` foreground services to about six
hours; an old phone needs to run for days.
**Decision:** Declare `specialUse` with the policy property, add
`FOREGROUND_SERVICE_SPECIAL_USE` and a BootReceiver for BOOT_COMPLETED and
MY_PACKAGE_REPLACED, gated by `server.auto_start`.
**Consequence:** No 6-hour cap. Users still should charge the phone and exempt
the app from battery optimisation. Setting is off by default.
**Verified:** emulator reboot restarted the service and `/health` returned 200.

## D-007 — "Watch" is Follow, with a real filter

**Status:** Accepted (v1.2).
**Context:** The old Watch description admitted it did not filter Activity and
duplicated Star; the owner asked to keep and fix rather than remove.
**Decision:** UI name is **Follow**; `/watch` endpoints stay for API
compatibility; `GET /activity?scope=following` actually filters.
**Consequence:** Star remains a bookmark counter; Follow drives activity.
Activity has All/Following.

## D-008 — Web server settings are read-only

**Status:** Accepted (v1.2, owner-approved removal of the form).
**Context:** Changing ports/HTTPS requires a phone-side server restart and is
device-local configuration.
**Decision:** Display server facts on the web admin page; edits happen in the
phone Settings tab. The PATCH endpoint stays for automation/validation.
**Consequence:** One authoritative place for network settings, no misleading
"Save" that does nothing.

## D-009 — Auth and permission model

**Status:** Accepted (existing).
**Context:** Invite-only personal host, simple roles.
**Decision:** PBKDF2 passwords; HTTP Basic password/PAT; session cookie for
web; invite-only registration; repo permission = admin > owner > org owner >
team > collaborator; PATs are unscoped; backup token is read-only git/LFS/
snapshot only.
**Consequence:** No public signup, no email reset, no fine-grained tokens.
See [Security model](security.md).

## D-010 — Two visual languages for two contexts

**Status:** Accepted (v1.2).
**Context:** Desktop web and a phone console have different jobs and bodies.
**Decision:** Web is dark glassmorphism (aurora, translucent glass, gradient
accents, deep app shell). Phone is Swiss Minimalism (off-white paper, black
ink, strict type, hairline rules, square corners, rare red accent).
**Consequence:** Shared information hierarchy but distinct components. User
text stays English. No generic Material purple; reduced-motion and focus
states are required.

## D-011 — Docs are task-first with a separate reference layer

**Status:** Accepted (this restructure).
**Context:** Release-era docs were a handful of long root files that mixed
tutorials, reference and history; newcomers had no path.
**Decision:** README is a front door; `docs/` is a hub with task guides
(getting started, phone, web, git, backup, operations, troubleshooting) and a
reference layer (architecture, API, security, testing, development, decisions,
roadmap). Decisions/history are recorded rather than silently changed.
**Consequence:** Cross-link, don't duplicate; update docs with code changes.

---

[← Documentation index](README.md)
