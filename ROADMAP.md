# Roadmap

## v1 (this build) — status after emulator verification

- [x] Native Compose host GUI: setup wizard, server control, repos, users/invites, backup pairing/sync/promotion, settings, logs
- [x] Embedded Ktor server: SPA serving, REST API, smart-HTTP git, web upload
- [x] Apache sshd git server (keys + password, configurable port) — verified: Ed25519 and RSA key clone + push
- [x] Room persistence, invite-only accounts, sessions, PATs, SSH keys
- [x] Repos: public/private, file browsing, README, commit history, diffs
- [x] Branches, tags, releases with asset upload/download
- [x] Issues with comments and labels
- [x] Same-repo branch-to-branch pull requests with merge (fast-forward or merge commit)
- [x] Search: repos, code, commits
- [x] REST API + webhooks (HMAC-signed deliveries)
- [x] Primary + replica backup: QR/token pairing, auto-after-push + 5-min sync, repos + DB, manual promotion, primary wins — verified two-device (second emulator synced repo + DB via raw-socket upload-pack fetch; JGit's HTTP transport stalls on Android, see ARCHITECTURE.md)
- [x] Vue 3 SPA: visitor, user, and admin views
- [x] Unit tests (33 passing, 1 env-gated skipped) + emulator/HTTP/git/UI-dump verification

## v1.1 — forks, stars/watch/activity, organizations/teams

- [x] Forks: bare-clone fork, fork network tracking, sync upstream (fetch to `refs/remotes/upstream/*` + fast-forward non-diverged branches), cross-repo pull requests with diff and merge-commit merge
- [x] Stars, watch subscriptions, activity feed (push / issue / PR / release / fork events for visible repos)
- [x] Organizations / teams: org-owned repos, org members (owner/member), teams with read/write/admin repo access; effective permission = admin > org owner > team > collaborator
- [x] QR pairing scan crash fix: async camera-provider binding, main-thread scan callback, front-camera fallback, proper executor cleanup
- [x] SPA deep links fixed (Vite absolute base — relative base served index.html for asset requests on `/owner/repo` routes)

## v1.1 verification and hardening round — done

- [x] QR pairing sync with a second phone: the pairing token is now accepted as a read-only git HTTP credential, so replicas can fetch private repos (and org-owned repos resolve through the org namespace) instead of failing the whole sync with 401/404
- [x] Empty (no-commit) repositories sync without failing on "No refs advertised"
- [x] Pairing URL uses https when HTTPS is enabled; the sync client trusts the primary's self-signed certificate; HTTPS replica sync verified
- [x] Replica sends its URL on sync requests; the primary records it on the backup peer and `POST /backup/v1/sync-request` after every push now actually reaches the replica
- [x] Scanner improvements: unrelated QR codes no longer permanently stop scanning, padded camera Y-planes are unpacked correctly, and the QR quiet zone is 4 modules
- [x] Missing `GET .../issues/{number}/labels` route restored
- [x] Same-repo PR diff works for non-default branches after the cross-repo PR change
- [x] Release asset filename path traversal fixed; asset download and webhook deletion are scoped to the repository from the URL
- [x] Snapshot import clears device-local sessions; server port/interval changes validated (API and phone GUI)
- [x] Web: empty repositories render instead of a 404 error page, route param changes reload the repo page, admin server settings form added
- [x] New regression unit tests (QR payload round-trip, same-repo PR diff) and a comprehensive `scripts/e2e_api.py` API/git suite (82 checks)

## Deferred (confirmed not in v1)

- Email notifications / invite emails
- Git LFS
- Automatic failover / split-brain handling
- Public-internet hardening (rate limiting, domain/TLS CA support)
- Running git directly on SAF files (see the JGit/SAF note in `ARCHITECTURE.md`)
