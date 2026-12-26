# Design decisions

Short records of the choices that shape PocketGit. Each gives the context,
the decision and what follows from it, so the same question is not reopened by
accident and a change is made knowingly.

## D-001 — The phone is the host console; the web app is the workspace

**Context:** Editing repositories on a phone is cramped, and duplicating admin
flows in two places led to inconsistent permission checks.

**Decision:** The native app owns the server lifecycle, connection details,
storage health, backups, network settings, accounts and logs. Creating and
reviewing repositories — files, issues, pull requests, releases — lives only
in the web workspace.

**Consequences:** No repository create or delete buttons on the phone. The
phone screens stay simple and go through the same API rules as everyone else.

## D-002 — App-private storage only

**Context:** JGit needs real files, so hosting uses `filesDir`. A mirror to a
user-chosen shared folder (Android SAF) would be best-effort, would not
restore by itself, would not clean stale copies and would omit LFS objects: a
false sense of safety.

**Decision:** Files live only in app-private storage: `filesDir/repos`,
`filesDir/release-assets`, `filesDir/lfs`, plus the Room database. There is no
shared-folder picker.

**Consequences:** Uninstalling deletes the data, so the app warns and a paired
replica or a ZIP is the copy mechanism. Storage is one coherent source of
truth.

## D-003 — One revocable token per backup device

**Context:** A single shared pairing token could not be revoked for one phone,
and push notifications could not use a per-device secret.

**Decision:** `POST /admin/backup/pairing` creates a new `backup_peers` row
with its own random token. The token is the credential until that row is
deleted; `DELETE /admin/backup/peers/{id}` revokes it. Validation uses a hash;
the raw token stays on the primary, which needs it to notify that replica.
There is no expiry.

**Consequences:** A lost phone can be cut off without touching other replicas.
Pairing codes, URLs and tokens must be treated as secrets.

## D-004 — Git LFS basic transfer over HTTP(S)

**Context:** Personal projects hold large media, and Git LFS is the standard
client protocol for them.

**Decision:** Implement Git LFS 2.x basic transfer (`batch`, `upload`,
`download`) in the embedded server and in backup sync. Store objects by
SHA-256 under `files/lfs/<repoId>/<oid>`, with a 100 MiB cap per object and no
locks, over HTTP and HTTPS. A repeated upload of the same object succeeds
without writing anything.

**Consequences:** LFS over SSH remotes is not implemented; ordinary git over
SSH still is. Larger artifacts go to Releases. Snapshots include LFS metadata,
and a missing object fails the replica sync rather than leaving a pointer
without its bytes.

## D-005 — Manual promotion; the primary wins

**Context:** Automatic failover needs a quorum or lease, and on a phone network
that invites a split-brain.

**Decision:** Replicas are read-only. Promotion is a manual confirmation on the
replica, which also asks the old primary to demote. A snapshot import replaces
rows and never merges conflicts.

**Consequences:** No automatic failover. Two primaries must be avoided
operationally; the backup guide has a failover playbook.

## D-006 — Always-on uses specialUse and opt-in boot resume

**Context:** Android 15 limits `dataSync` foreground services to about six
hours; an old phone needs to run for days.

**Decision:** Declare `specialUse` with the policy property, add
`FOREGROUND_SERVICE_SPECIAL_USE` and a BootReceiver for BOOT_COMPLETED and
MY_PACKAGE_REPLACED, gated by `server.auto_start`.

**Consequences:** No six-hour cap. The phone still needs to charge and to be
exempted from battery optimisation. The setting is off by default.

## D-007 — Watch is Follow, with a real filter

**Context:** A watch that did not filter anything duplicated Star without
adding value.

**Decision:** The UI name is **Follow**; the `/watch` endpoints keep their
name; `GET /activity?scope=following` returns only events from repositories
the user follows.

**Consequences:** Star is a bookmark counter; Follow drives the activity feed,
which has All and Following views.

## D-008 — Network settings live on the phone

**Context:** Changing ports or HTTPS needs a phone-side server restart and is
device-local configuration. A web form that cannot apply its own save is
misleading.

**Decision:** The web admin page displays server facts; edits happen in the
phone's Settings tab. The PATCH endpoint stays for automation and validation.

**Consequences:** One authoritative place for network settings.

## D-009 — Auth and permission model

**Context:** An invite-only personal host needs simple, predictable roles.

**Decision:** PBKDF2 passwords; HTTP Basic with password or PAT; a session
cookie for the web; invite-only registration; repository permission = admin >
owner > org owner > team > collaborator; PATs are unscoped; a backup token is
read-only (git fetch, LFS and snapshot).

**Consequences:** No public sign-up, no e-mail reset, no fine-grained tokens.
See the [Security model](security.md).

## D-010 — Two visual languages for two contexts

**Context:** A desktop web workspace and a phone console have different jobs
and are read at different distances.

**Decision:** The web app is dark glassmorphism (aurora, translucent glass,
gradient accents, a deep app shell). The phone app is Swiss Minimalism
(off-white paper, black ink, strict type, hairline rules, square corners, a
rare red accent).

**Consequences:** A shared information hierarchy with distinct components. All
user text is English. No generic Material purple; reduced-motion and focus
states are required.

## D-011 — Documentation describes the current version

**Context:** Guides that also narrate older versions make a reader check
whether each sentence still applies, and release notes age badly inside a
repository.

**Decision:** Every page describes the software as it is and is updated in
place with the code. The repository has no change log or roadmap: history
lives in git, and notes and plans stay on the maintainer's machine. Pages are
task-first, with a reference layer (architecture, API, security, testing,
development, decisions), and are written in English.

**Consequences:** A change that alters behaviour updates the matching page in
the same commit. `scripts/check_docs.py` checks the tracked files only, so a
link to a local-only page fails.

## D-012 — Replicas pin the primary's key, not its certificate

**Context:** A self-signed certificate must be reissued when the phone's
addresses change or it nears expiry. A replica that pinned the certificate
itself needed pairing again after every reissue, and a certificate that named
no phone address could not be verified by git at all.

**Decision:** One key pair per install signs a ten-year root and a server
certificate issued by it, which names `localhost`, loopback and the phone's
IPv4 addresses. The server certificate is reissued whenever the addresses
change; the root and the key stay, and only an unreadable keystore gets a new
key. The pairing QR carries the SHA-256 of that key, and a replica pins it.

**Consequences:** A primary keeps its replicas across network changes, and a
client that saved the certificate chain keeps verifying after a reissue. A
reinstall or cleared storage means pairing again, since that is a new key.

## Deliberate non-goals

PocketGit is for one developer on a LAN or a private VPN. These are
deliberate, not forgotten:

- Public-internet hardening: rate limiting, a public certificate authority, a
  web application firewall.
- Automatic failover or consensus. Promotion is manual; the primary wins.
- E-mail delivery, password reset by e-mail, OAuth/SSO, MFA.
- A CI runner, package registry or wiki.
- Git LFS file locking, and LFS over SSH.
- Repository rename, which would break clone URLs and backup paths.
- Fine-grained PAT scopes.

---

[← Documentation index](README.md)
