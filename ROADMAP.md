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

## Deferred (confirmed not in v1)

- Forks (and therefore cross-repo pull requests)
- Stars, watch subscriptions, activity feed
- Organizations / teams (permissions in v1 are owner + direct collaborators)
- Email notifications / invite emails
- Git LFS
- Automatic failover / split-brain handling
- Public-internet hardening (rate limiting, domain/TLS CA support)
- Running git directly on SAF files (see the JGit/SAF note in `ARCHITECTURE.md`)
