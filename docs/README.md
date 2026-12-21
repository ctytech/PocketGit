# PocketGit documentation

PocketGit is a self-hosted git workspace that runs on an Android phone. This
documentation is organised by **what you are trying to do**, with reference
material collected separately.

> New here? Read [Getting started](getting-started.md) first. It takes one
> repository from a fresh phone to a working clone.

## Start here

| I want to… | Read |
|---|---|
| Install, start and publish my first repository | [Getting started](getting-started.md) |
| Use the Server / Storage / Backup / Settings console on the phone | [Phone app](phone-app.md) |
| Browse the repository workspace, admin and account pages | [Web app](web-app.md) |
| Clone, authenticate, branch, release or use Git LFS | [Git workflows](git-workflows.md) |
| Pair a backup phone, revoke a device, or recover | [Backup and restore](backup-and-restore.md) |
| Keep an old phone running as a server | [Operations](operations.md) |
| Fix "I cannot connect / sync / log in" | [Troubleshooting](troubleshooting.md) |

## Reference

| Topic | Read |
|---|---|
| Components, storage, data model and sync protocol | [Architecture](architecture.md) |
| REST, Git HTTP and Git LFS endpoints | [HTTP API](api.md) |
| Threat model, credentials and hardening | [Security model](security.md) |
| Build setup, code map and contributor workflow | [Development](development.md) |
| Automated and manual verification | [Testing](testing.md) |
| Current scope, deferred ideas and approved removals | [Roadmap](roadmap.md) · [Decisions](decisions.md) |
| Release-to-release changes | [Changelog](../CHANGELOG.md) |

## The mental model

- **The phone is the machine.** Its host console starts the foreground server,
  shows the network address and owns device-local settings.
- **The browser is the workspace.** Repositories, issues, pull requests,
  releases, collaborators and webhooks are managed in the web GUI.
- **A repository has one primary.** Replicas mirror it and can be promoted
  manually. The primary always wins on sync.
- **Everything is app-private.** Repos, release assets and LFS objects live in
  the app sandbox; a paired replica or downloaded ZIP is a copy.
- **Two token families are unrelated:** browser/API sessions and PATs belong to
  a user; per-device backup tokens only grant replica pull access.

## Reading paths

- **First-time host:** [Getting started](getting-started.md) →
  [Phone app](phone-app.md) → [Web app](web-app.md) → [Backup and restore](backup-and-restore.md).
- **Operator:** [Operations](operations.md) → [Backup and restore](backup-and-restore.md)
  → [Security model](security.md) → [Troubleshooting](troubleshooting.md).
- **Developer:** [Development](development.md) → [Architecture](architecture.md)
  → [HTTP API](api.md) → [Testing](testing.md) → [Decisions](decisions.md).

## Conventions used here

- Commands are written for a POSIX shell and assume the repository root unless
  a command says otherwise.
- Placeholders use angle brackets: `<phone-ip>`, `<token>`, `<owner>/<repo>`.
- "Primary" and "replica" are roles in the backup model; they do not change a
  user's permissions.
- "Follow" is the user-facing name for the `/watch` API endpoint. The filter
  is `/activity?scope=following`.
- Docs are in English, like the app. Each guide goes from a goal to the next
  place to read; deep implementation notes live in
  [Architecture](architecture.md), not in the walkthroughs.
- After editing Markdown, run `python3 scripts/check_docs.py`; it verifies
  relative links and heading anchors across the README, root policy pages and
  all docs.

## Where the other files live

| File | What it is |
|---|---|
| [`../README.md`](../README.md) | Project front door: value, screenshots, quick start, doc map |
| [`../CHANGELOG.md`](../CHANGELOG.md) | What changed in each milestone |
| [`../CONTRIBUTING.md`](../CONTRIBUTING.md) | How to propose and submit a change |
| [`../SECURITY.md`](../SECURITY.md) | How to report a vulnerability |
| [`../LICENSE`](../LICENSE) | MIT licence |
| [`screenshots/`](screenshots/) | Verified web and phone screenshots from the v1.2 pass |
