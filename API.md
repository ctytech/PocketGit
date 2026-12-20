# PocketGit API contract

Base path: `/api/v1`. JSON bodies. Web UI authenticates with the
`pocketgit_session` cookie (set on login). The same endpoints also accept
`Authorization: Bearer <PAT>` for API clients. Git HTTP (`/<owner>/<repo>.git/*`)
is separate and uses Basic auth (password or PAT) — see `ARCHITECTURE.md`.

All timestamps are epoch millis. Errors are `{ "error": "<message>" }` with a
suitable HTTP status (400/401/403/404/409/500).

## Auth / account

| Method | Path | Auth | Body / notes |
|---|---|---|---|
| POST | `/auth/login` | none | `{username, password}` → 200 `{user}` + session cookie |
| POST | `/auth/logout` | session | clears cookie |
| GET | `/auth/me` | session | current user or 401 |
| POST | `/auth/register` | none | `{inviteCode, username, password}` → creates user |
| GET | `/account/tokens` | session | list PATs (prefix + createdAt, never the secret) |
| POST | `/account/tokens` | session | `{name}` → `{id, token}` (token shown once) |
| DELETE | `/account/tokens/{id}` | session | revoke |
| GET | `/account/ssh-keys` | session | list keys |
| POST | `/account/ssh-keys` | session | `{title, publicKey}` |
| DELETE | `/account/ssh-keys/{id}` | session | |

## Users / invites (admin)

| Method | Path | Auth |
|---|---|---|
| GET | `/admin/users` | admin |
| POST | `/admin/users/{id}/disable` / `enable` | admin |
| GET | `/admin/invites` | admin |
| POST | `/admin/invites` | admin → `{code, expiresAt}` (code shown once) |
| DELETE | `/admin/invites/{id}` | admin |

## Repos

| Method | Path | Auth |
|---|---|---|
| GET | `/repos` | public repos only, unauthenticated; all repos visible to user if signed in |
| GET | `/repos?owner=<user>` | list by owner |
| POST | `/repos` | session: `{name, description, visibility: "public"\|"private", initializeReadme}` |
| GET | `/repos/{owner}/{repo}` | metadata |
| PATCH | `/repos/{owner}/{repo}` | owner/admin: `{description?, visibility?}` |
| DELETE | `/repos/{owner}/{repo}` | owner/admin |
| GET | `/repos/{owner}/{repo}/tree?ref=&path=` | file listing at ref |
| GET | `/repos/{owner}/{repo}/blob?ref=&path=` | file content (text, base64 `content`) |
| GET | `/repos/{owner}/{repo}/commits?ref=&path=` | commit history (newest first) |
| GET | `/repos/{owner}/{repo}/commits/{sha}` | single commit |
| GET | `/repos/{owner}/{repo}/diff?from=&to=` | unified diff |
| GET | `/repos/{owner}/{repo}/branches` | branch names |
| GET | `/repos/{owner}/{repo}/tags` | tag names + target sha |
| POST | `/repos/{owner}/{repo}/tags` | writer: `{name, ref}` |
| GET | `/repos/{owner}/{repo}/collaborators` | owner/admin |
| PUT | `/repos/{owner}/{repo}/collaborators/{username}` | owner/admin: `{role: "read"\|"write"\|"admin"}` |
| DELETE | `/repos/{owner}/{repo}/collaborators/{username}` | owner/admin |
| POST | `/repos/{owner}/{repo}/upload` | writer, multipart `file` (zip or tar.gz) |

## Issues

`{owner}/{repo}/issues` — GET (list, `?state=open|closed|all`), POST
(`{title, body}`), GET `/{number}`, PATCH `/{number}` (`{title?, body?, state?}`),
POST `/{number}/comments` (`{body}`), GET `/{number}/labels`,
PUT `/{number}/labels` (`{labels: [names]}`). Labels are managed per repo:
GET/POST `/repos/{owner}/{repo}/labels`.

## Pull requests (same-repo, branch to branch)

`{owner}/{repo}/pulls` — GET list, POST `{title, body, headBranch, baseBranch}`,
GET `/{number}`, PATCH `/{number}` (`{title?, body?, state?}`),
POST `/{number}/comments`, POST `/{number}/merge` → `{merged: true, sha}`.

## Releases

`{owner}/{repo}/releases` — GET list, POST `{tag, name, body}` (writer),
GET `/{tag}`, POST `/{tag}/assets` (multipart, writer),
GET `/{tag}/assets/{assetId}/download`.

## Search

`GET /search?q=&type=repos|code|commits` (default `repos`).

## Webhooks

`{owner}/{repo}/webhooks` — GET/POST (`{url, events: ["push"], secret}`),
DELETE `/{id}`. Deliveries are recorded server-side.

## Admin / server

| Method | Path | Auth |
|---|---|---|
| GET | `/admin/server` | admin: status, ports, role, storage paths, version |
| PATCH | `/admin/server` | admin: `{httpPort?, httpsEnabled?, sshPort?, syncIntervalMinutes?}` |
| GET | `/admin/backup` | admin: role + peers |
| POST | `/admin/backup/pairing` | admin: generate pairing token → `{url, token, expiresAt}` |
| GET | `/admin/logs` | admin: recent log lines |

## Backup (replica sync, token auth)

`Authorization: Bearer <pairing token>`, LAN/Tailscale only.

| Method | Path | Notes |
|---|---|---|
| POST | `/backup/v1/sync-request` | primary → replica: pull now |
| GET | `/backup/v1/snapshot` | DB snapshot JSON (primary wins on import) |
| POST | `/backup/v1/demote` | old primary accepts promotion of a replica |
| GET | `/backup/v1/status` | role + last sync info |
