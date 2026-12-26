# Roadmap

PocketGit is a focused personal project. The roadmap lists what is done,
what is genuinely next, and what is intentionally not a goal. Release-by-release
details live in [the changelog](../CHANGELOG.md); architectural choices are
recorded in [Decisions](decisions.md).

## Current milestone — v1.2 (complete)

**Theme: a mature, legible workspace in both contexts.**

- Glassmorphism web redesign and responsive app shell; overview dashboard and
  repositories list; repo tabs for files, commits, branches, issues, PRs,
  releases, LFS and settings.
- Swiss Minimalism host console: Server / Storage / Backup / Settings.
- Git LFS 2.x basic transfer with snapshot replication.
- Per-device revocable backup tokens and revocation in phone + web admin.
- Always-on foreground mode (`specialUse`) plus tested Resume after reboot.
- Storage dashboard, URL QR, ZIP export, release asset UI, repo settings,
  collaborator + webhook UI, issue/PR close/reopen, Following filter.
- Documentation restructured around tasks and a reference layer.

The v1.2 verification baseline is 40 JVM tests (39 pass, 1 env-gated skip),
105 E2E checks, clean Android lint for minSdk 29, an API 29 QR-pairing HTTPS
sync, Chrome desktop/mobile checks, uiautomator phone checks, a real git-lfs
3.8.1 round trip and a reboot auto-start check. See [Testing](testing.md).

## Unreleased — code audit

A full audit of the server, transport, sync, routes, phone console and web UI
is merged on `main`; the [changelog](../CHANGELOG.md) lists every change. It
fixed a replica sync that could corrupt the mirror, made sync incremental,
bounded the memory git traffic uses and grew the JVM suite to 96 tests. The
E2E suite and the emulator, browser, phone and reboot checks have not been
repeated on this code — repeat them before the next release.

## Earlier milestones

- **v1.0** — native host app, Ktor/sshd, JGit, accounts/PATs/SSH keys, repos,
  browsing, commits, diffs, branches/tags, releases, issues, labels, same-repo
  PRs, search, webhooks, primary/replica backup, Vue SPA.
- **v1.1** — forks + cross-repo PRs + upstream sync; stars, activity,
  organizations and teams; QR scanner fixes; HTTPS pairing; per-peer read
  access for private/org/empty repos; replica URL header for push-triggered
  sync; an 82-check E2E suite.

## Next candidates (not commitments)

Listed roughly by value for one developer. None are promised for a date.

- **Continuous integration** — run unit tests, web build and E2E in CI with an
  emulator (or a JVM server harness).
- **Backup visibility** — a per-repo sync summary and retry for a single faulty
  asset/LFS object, and choice of how many snapshots to retain.
- **LFS and repository quotas** — show growth over time; policy thresholds
  before the phone fills up.
- **More automation** — webhook retry queue and delivery inspection UI; a
  simple scheduled "health summary" notification on the phone.
- **Granular personal access tokens** — scopes and per-token last-used UI.
- **Conflicts-safe transfer** — encrypted, portable full-backup archive for
  cold storage (a live replica remains the preferred copy).

## Non-goals

These are deliberate, not forgotten:

- Public-internet hardening (rate limiting, public CA, WAF) — PocketGit is for
  LAN or a private VPN.
- Automatic failover / consensus. Promotion is manual; primary wins.
- E-mail delivery, password reset e-mail, OAuth/SSO, MFA.
- A GitHub-Actions-style CI runner, package registry or wiki.
- Git LFS file locking and LFS over SSH.
- Repository rename (it would break clone URLs and backup paths).

## Deliberately removed

The owner approved these removals in v1.2 because they were misleading,
duplicated or bypassed permission/replica invariants:

| Removed | Why | Replacement |
|---|---|---|
| SAF shared-folder mirror | Best effort, never restored, no cleanup, no LFS — false safety | App-private storage; replica + ZIP |
| Web server settings form | Required phone-side restart; device-local config | Read-only facts; phone Settings |
| Phone repo create/delete forms | Bypassed API permission/replica checks, duplicated workspace | Phone Storage overview; web repo management |
| Watch as a marker only | Did not filter activity; duplicated Star | **Follow** + `?scope=following` Activity filter (kept, fixed) |

The full reasoning is in [Decisions](decisions.md).

---

[← Documentation index](README.md)
