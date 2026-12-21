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
- [x] Unit tests (24) + emulator/HTTP/git/UI-dump verification

## v1.1 — forks, stars/watch/activity, organizations/teams

- [x] Forks: bare-clone fork, fork network tracking, sync upstream (fetch to `refs/remotes/upstream/*` + fast-forward non-diverged branches), cross-repo pull requests with diff and merge-commit merge
- [x] Stars, watch subscriptions, activity feed (push / issue / PR / release / fork events for visible repos)
- [x] Organizations / teams: org-owned repos, org members (owner/member), teams with read/write/admin repo access; effective permission = admin > org owner > team > collaborator
- [x] QR pairing scan crash fix: async camera-provider binding, main-thread scan callback, front-camera fallback, proper executor cleanup
- [x] SPA deep links fixed (Vite absolute base — relative base served index.html for asset requests on `/owner/repo` routes)

## Deferred (confirmed not in v1)

- Email notifications / invite emails
- Email notifications / invite emails
- Git LFS
- Automatic failover / split-brain handling
- Public-internet hardening (rate limiting, domain/TLS CA support)
- Running git directly on SAF files (see the JGit/SAF note in `ARCHITECTURE.md`)
