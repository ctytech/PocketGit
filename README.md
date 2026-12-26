<div align="center">

<img src="docs/assets/pocketgit-mark.svg" width="76" height="76" alt="PocketGit" />

# PocketGit

**A complete git home that fits in your pocket.**

Turn an Android phone into a private code host — repositories, code review, releases, Git LFS and phone-to-phone backups — without a cloud account.

[Quick start](docs/getting-started.md) · [Documentation](docs/README.md) · [Architecture](docs/architecture.md) · [HTTP API](docs/api.md) · [Testing](docs/testing.md)

</div>

![PocketGit workspace overview](docs/screenshots/web-overview.png)

PocketGit is built for one developer and a phone that is always nearby: an old phone on a charger in the corner, or the phone in your pocket. The phone is the server. A glassmorphic web UI is the workspace. A Swiss-minimal console on the phone keeps the machine alive.

## What it does

| Capability | What it gives you |
|---|---|
| **Work with git** | Smart HTTP and SSH clone/push, branches, tags, commit history, diffs, archive upload and ZIP export. |
| **Review and organise** | Issues, labels, comments, same-repo and fork pull requests, releases with downloadable assets, organizations and teams. |
| **Store large files** | Git LFS 2.x batch / upload / download, SHA-256 verification, 100 MB per-object limit, included in backup sync. |
| **Keep a second copy** | Primary → replica mirroring with revocable per-device tokens, after every push and on a timer; manual promotion; live progress in logs. |
| **Stay alive on a shelf** | A `specialUse` foreground service, optional **Resume after reboot**, storage dashboard and a server URL QR code. |
| **Host it privately** | All repositories, LFS objects and release assets are in the app's private storage. LAN or VPN only by design. |

## The product shape

- **The phone app is the host console.** Server start/stop, the live URL + QR, storage health, backup devices, network settings, people and logs. It deliberately does not manage repositories from the phone.
- **The web app is the workspace.** Browse code, raise issues, review and merge pull requests, publish releases, manage collaborators/webhooks, track LFS objects and configure the server.
- **Backups are live replicas.** A paired second phone mirrors repositories, database and LFS objects. It is checkable, revocable and promotable — not a dead archive.

## Quick start

Requirements: JDK 17, Android SDK with API 35, Node 22, adb and an Android 10+ phone or emulator.

```sh
cd web && npm install && npm run build && cd ..
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Open **PocketGit** on the phone:

1. Create the admin account.
2. In **Settings** confirm the HTTP port (default 8080; an emulator usually needs 18081 because 8080 is occupied), then **Save network settings**.
3. Return to **Server** and tap **Start server**. Open the URL shown there from a laptop on the same Wi-Fi or VPN — or tap **Show QR**.
4. Create a repository in the web UI and clone it over HTTP or SSH.

The complete walkthrough, including tokens, HTTPS and Git LFS, is in [Getting started](docs/getting-started.md).

## Documentation

| If you want to… | Start here |
|---|---|
| Install PocketGit and push your first commit | [Getting started](docs/getting-started.md) |
| Understand the phone's Server / Storage / Backup / Settings tabs | [Phone app](docs/phone-app.md) |
| Tour the repository workspace and admin pages | [Web app](docs/web-app.md) |
| Clone, authenticate, use branches, PATs, SSH keys or Git LFS | [Git workflows](docs/git-workflows.md) |
| Pair a backup phone, revoke a device or recover after a loss | [Backup and restore](docs/backup-and-restore.md) |
| Run the server reliably on an old phone | [Operations](docs/operations.md) |
| Diagnose a connection, sync or login problem | [Troubleshooting](docs/troubleshooting.md) |
| Read the design of the server and sync protocol | [Architecture](docs/architecture.md) |
| Call the HTTP API or the LFS endpoint | [API reference](docs/api.md) |
| Understand the permission and token model | [Security model](docs/security.md) |
| Build, extend and test the project | [Development](docs/development.md) · [Testing](docs/testing.md) |
| See what is next and what was deliberately removed | [Roadmap](docs/roadmap.md) · [Decisions](docs/decisions.md) |

Every relative link and heading anchor in these pages is checked by `python3 scripts/check_docs.py`.

More screenshots: [web repository](docs/screenshots/web-repository.png), [web admin](docs/screenshots/web-admin.png), [phone Server](docs/screenshots/phone-server.png), [phone Backup](docs/screenshots/phone-backup.png), [phone Storage](docs/screenshots/phone-storage.png), [phone Settings](docs/screenshots/phone-settings.png).

## Project status

**Current milestone: v1.2 — glass web UI, Swiss phone console, Git LFS, revocable backups.**

- 96 JVM unit tests (95 pass, 1 env-gated skip), including real `git` over the embedded server, and a 105-check API/git/LFS end-to-end suite.
- v1.2 was verified on API 35 and API 29 (Android 10) emulators, Chrome at 1440 px and 390 px, real `git-lfs` 3.8.1, and a reboot auto-start test. Android lint is clean for minSdk 29. Details: [Testing](docs/testing.md).
- **Unreleased on `main`:** a code audit for correctness, efficiency and robustness (the Unreleased section of the [Changelog](CHANGELOG.md)). Its unit tests, build, lint and web build pass; the emulator, browser and device checks above have not been repeated on it yet.
- The data model, API and compatibility notes are in [Architecture](docs/architecture.md) and [API reference](docs/api.md). Historical and deferred items: [Roadmap](docs/roadmap.md).

Contributions are welcome — start with [CONTRIBUTING.md](CONTRIBUTING.md) and [Development](docs/development.md). For security reports, read [SECURITY.md](SECURITY.md).

## License

MIT — see [LICENSE](LICENSE).

PocketGit ships with open-source components under their own licenses. They are
listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), which the app also
serves at `/licenses` in the web UI and shows under Settings on the phone.
