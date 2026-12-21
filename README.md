# PocketGit

A GitHub-like code hosting platform that runs entirely on Android phones.
No other hosting platform's code is used: the server, the native phone GUI,
and the web GUI are all written for this project. JGit is used only as the
underlying git engine, and Ktor / Apache MINA sshd only as HTTP/SSH transport
libraries — all hosting, auth, UI, and backup logic is PocketGit's own.

## What it provides

- **Host management GUI (native Kotlin + Compose)** on the phone running the
  server: first-run setup, server start/stop and status, storage (SAF) picking,
  repo/user management, backup pairing (QR), sync status, promotion, settings,
  and logs.
- **Web GUI (Vue 3 + TypeScript + Vite, one SPA)** served by the embedded
  server: visitor view (public repos), signed-in user view (repos, issues,
  pull requests, releases, search, SSH keys, personal access tokens), and a
  remote admin view (users, invites, server settings, backup pairing, logs).
  The REST API also exposes webhooks, releases, org teams and repo admin.
- **Git access**: smart HTTP, SSH (configurable port, keys + password), and
  web zip/tar.gz upload.
- **Features (v1)**: public/private repos, file browsing, README, commit
  history, diffs, branches, tags, releases with assets, issues with
  comments/labels, same-repo branch-to-branch pull requests with merge,
  search (repos / code / commits), REST API, and webhooks.
- **Redundancy**: one primary + replicas. Replicas sync bare repos **and**
  the app database automatically after every push and every 5 minutes
  (configurable). Pair with a QR code + token. Manual promotion of a replica
  to primary; while a primary exists, primary wins conflicts.

## Requirements

- Android 10 (API 29) or newer for the host app.
- LAN or a VPN such as Tailscale to reach the server remotely. PocketGit is
  not hardened for direct public-internet exposure.
- A build machine with JDK 17, the Android SDK (API 35), and Node 22 for the
  web build. See `TESTING.md`.

## Building

```sh
# Web SPA (output is copied into the APK assets by Gradle)
cd web && npm install && npm run build && cd ..

# Android app
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Install with `adb install app/build/outputs/apk/debug/app-debug.apk`, open the
app, complete the setup wizard (create the admin account, pick a storage
folder), start the server, then browse to `http://<phone-ip>:8080/` from a
browser on the same LAN/VPN.

## Layout

| Path | Contents |
|---|---|
| `app/` | Android app: Compose GUI, foreground service, embedded Ktor server, JGit git engine, Room database, sshd, backup sync |
| `web/` | Vue 3 + TypeScript + Vite single-page app (visitor + user + admin) |
| `README.md`, `ARCHITECTURE.md`, `API.md`, `TESTING.md`, `ROADMAP.md` | Project documentation |
| `scripts/` | Verification scripts (build, emulator, HTTP/git smoke tests, API E2E, UI dumps) |

## Status

See `ROADMAP.md` for what is in v1 and what is deferred. The post-v1.1
hardening round fixed QR-pairing replica sync for private, org-owned and
empty repositories, made the pairing URL and sync transport work with
HTTPS, wired push-triggered replica notifications, and fixed several API
gaps found by the end-to-end suite.

## Testing

```sh
./gradlew :app:testDebugUnitTest     # unit tests (one env-gated test skipped)
(cd web && npm run build)             # TypeScript check + SPA build
python3 scripts/e2e_api.py            # 80+ API/git checks against a running server
```

See `TESTING.md` for the emulator setup, the two-device QR-pairing test and
the HTTPS/SSH checks.

## License

MIT — see `LICENSE`.
