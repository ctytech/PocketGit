# PocketGit

A GitHub-like, self-hosted code home that runs entirely on an Android phone.
The server, the native phone console, the glassmorphic web GUI and backup
replication are all written for this project. JGit is the git engine; Ktor,
Apache MINA sshd and BouncyCastle are transport/crypto libraries only.

## What it provides

- **Phone host console (Swiss Minimalism, black & white)** — first-run setup,
  server start/stop, live URL + QR for the web GUI, storage dashboard with
  repo/LFS usage, backup pairing + device revocation, always-on settings,
  accounts/invites and logs. The phone is an appliance console, not a second
  repository editor.
- **Web GUI (Vue 3 + TypeScript + Vite, glassmorphism)** — visitor/landing
  page, overview dashboard, repository browser, commits, branches, issues,
  same-repo and fork pull requests with diffs and merge, releases with asset
  upload/download, Git LFS inventory, collaborator + webhook settings,
  search (repos/code/commits), activity, organizations/teams, account
  (tokens/SSH keys) and server admin.
- **Git access** — smart HTTP (password, PAT or read-only pairing token),
  SSH with keys or password, web zip/tar.gz upload, repository ZIP export.
- **Git LFS 2.x** — standard batch/upload/download endpoints, SHA-256
  content-addressed object storage, 100 MB per-object limit, replicated to
  backup phones. Client-side Git LFS handles tracking; server-side file
  locking is not implemented.
- **Backup** — one primary + replicas. Each backup phone has its own
  revocable token. Generating a pairing code adds an authorized device;
  revoking it immediately invalidates snapshot, LFS and read-only git access
  for that device only. Replicas sync repos + database + LFS after every
  push and on a configurable interval. Manual promotion; primary wins.
- **Always-on helpers for an old phone** — a foreground service declared as
  `specialUse` (not the time-limited dataSync type), an opt-in
  **Resume after reboot** receiver, plus host/network app settings shortcut.
- **Everything is in app-private storage.** The old best-effort SAF folder
  mirror was removed (see ROADMAP): it could go stale and was never restored
  automatically. Uninstalling PocketGit or clearing its data deletes the
  repositories; pair a backup phone or download a repo ZIP.

## Requirements

- Android 10 (API 29) or newer for the host app.
- LAN or a VPN such as Tailscale to reach the server remotely. PocketGit is
  not hardened for direct public-internet exposure.
- A build machine with JDK 17, the Android SDK (API 35) and Node 22 for the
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
app, complete setup (admin account → Start server), then browse to
`http://<phone-ip>:8080/` or use the **Open web interface** button on the
phone's Server tab.

## Design direction

- **Web:** dark aurora field, translucent glass panels with backdrop blur,
  gradient accents, an app shell sidebar + top search, responsive drawer on
  phones, reduced-motion support and accessible focus states. Performance:
  route-level code splitting (`defineAsyncComponent` repo tabs too), marked
  and DOMPurify load only when a Markdown view is needed, build-time gzip
  twins served with `Content-Encoding: gzip`, and hashed assets get
  `Cache-Control: immutable`. Initial JS is ~134 kB raw / 51 kB gzip
  (down from 223 kB / 76 kB).
- **Phone:** off-white paper, near-black ink, strict grid, large editorial
  headlines, hairline rules, square corners and a single signal-red accent.
  Four bottom sections: **Server · Storage · Backup · Settings**.
- **Product split:** the phone is the host console (server, connectivity,
  storage health, backup devices, always-on, accounts/invites, logs). The web
  GUI is the repository workspace. Duplicate, unsafe or contradictory pieces
  were removed after asking the owner: the SAF mirror, the web server settings
  form (port/HTTPS require a phone-side restart) and phone repo create/delete
  forms. Watch was kept but fixed: it is now clear **Follow** and an Activity
  filter (`?scope=following`) actually shows only followed repositories.

## Screenshots

Captured from the API 35 emulator after the v1.2 test run (test fixtures make
the counters look busy; the layouts are the point):

- [Web overview](docs/screenshots/web-overview.png) · [repository](docs/screenshots/web-repository.png) · [server admin](docs/screenshots/web-admin.png) · [login](docs/screenshots/web-login.png)
- [Phone Server console](docs/screenshots/phone-server.png) · [Storage](docs/screenshots/phone-storage.png) · [Backup devices](docs/screenshots/phone-backup.png) · [Settings](docs/screenshots/phone-settings.png)

## Layout

| Path | Contents |
|---|---|
| `app/` | Android host console (Kotlin + Compose), foreground service, embedded Ktor server, JGit engine, Room database, sshd, backup sync |
| `web/` | Vue 3 + TypeScript + Vite glassmorphism SPA (components incl. repository tabs, design system CSS) |
| `scripts/e2e_api.py` | 105-check HTTP/git/LFS/backup end-to-end suite |
| `README.md`, `ARCHITECTURE.md`, `API.md`, `TESTING.md`, `ROADMAP.md` | Documentation |

## Status

The current round (v1.2) redesigned both GUIs, added Git LFS end to end,
replaced the single global backup token with revocable per-device tokens,
added per-device revocation in phone and web admin, added auto-resume after
reboot, a storage dashboard, a web server-address QR, repo ZIP export, repo
settings/collaborators/webhooks UI and release asset upload/download UI.
See `ROADMAP.md` for the complete list, including the features removed with
owner approval.

## Testing

```sh
./gradlew :app:testDebugUnitTest     # 39 tests: 38 pass, 1 env-gated skipped
(cd web && npm run build)             # vue-tsc + Vite build (gzip twins too)
python3 scripts/e2e_api.py            # 105 checks against a running server
```

See `TESTING.md` for the emulator setup, the two-device QR-pairing procedure,
real-git-lfs verification, reboot auto-start test, and browser screenshot checks.

## License

MIT — see `LICENSE`.
