# PocketGit API contract

Base path: `/api/v1`. JSON bodies. Web UI authenticates with the
`pocketgit_session` cookie (set on login). The same endpoints also accept
`Authorization: Bearer <PAT>` for API clients. Git HTTP (`/<owner>/<repo>.git/*`)
is separate and uses Basic auth (password or PAT) — see `ARCHITECTURE.md`.
The primary's pairing token is also accepted for git HTTP `git-upload-pack`
(`Authorization: Bearer <token>`, or Basic with any username and the token
as password) on private and org-owned repos; it is read-only and cannot push.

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
POST `/{number}/comments` (`{body}`), GET `/{number}/labels` (returns a
JSON array of label names), PUT `/{number}/labels` (`{labels: [names]}`).
Labels are managed per repo: GET/POST `/repos/{owner}/{repo}/labels`.

## Forks, stars, watches, activity

| Method | Path | Auth | Notes |
|---|---|---|---|
| POST | `/repos/{owner}/{repo}/fork` | session + view | Fork into the caller's account → `{fork: RepoDto}` (idempotent: returns the existing fork) |
| POST | `/repos/{owner}/{repo}/sync` | writer | Sync a fork from its parent upstream → `{syncedBranches}` |
| GET | `/repos/{owner}/{repo}/star` | view | `{starred, count}` |
| POST / DELETE | `/repos/{owner}/{repo}/star` | session + view | star / unstar |
| GET | `/repos/{owner}/{repo}/watch` | view | `{watching}` |
| POST / DELETE | `/repos/{owner}/{repo}/watch` | session + view | watch / unwatch |
| GET | `/activity` | session | Recent events (push, issues, PRs, releases, forks) for repos the user can view |

`RepoDto` now also carries `ownerOrgId`, `forkOfId`, `forkNetworkId`,
`forkParent` (`"owner/repo"`), `starCount`, `starred`, and `watching`.

## Pull requests (same-repo and cross-repo)

`{owner}/{repo}/pulls` — GET list, POST `{title, body, headBranch, baseBranch,
headOwner?, headRepo?}` (omit `headOwner`/`headRepo` for same-repo; set them
for a fork-to-upstream PR — the author need only view the head repo),
GET `/{number}`, PATCH `/{number}` (`{title?, body?, state?}`),
GET `/{number}/diff` (works cross-repo), POST `/{number}/comments`,
POST `/{number}/merge` → `{merged: true, sha}` (cross-repo merges always
create a merge commit).

## Organizations & teams

Orgs own repositories (`ownerOrgId` on the repo, `ownerId` = 0).
Effective repo access = global admin > org owner > highest team access >
direct collaborator. Team access is `READ` / `WRITE` / `ADMIN`.

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/orgs` | session | Orgs the caller belongs to |
| POST | `/orgs` | session | `{name, description}` → creator becomes OWNER |
| GET | `/orgs/{name}` | session | Org metadata + caller's role |
| POST | `/orgs/{name}/repos` | org owner | Create a repo under the org |
| GET | `/orgs/{name}/members` | member | List members |
| POST / DELETE | `/orgs/{name}/members/{username}` | org owner | `{role: "OWNER"\|"MEMBER"}`; last owner protected |
| GET / POST | `/orgs/{name}/teams` | member / org owner | List / create `{name, description}` |
| GET / PATCH / DELETE | `/orgs/{name}/teams/{teamId}` | member / org owner | |
| GET / POST / DELETE | `/orgs/{name}/teams/{teamId}/members[/{username}]` | member / org owner | Added user must be an org member |
| GET | `/orgs/{name}/teams/{teamId}/repos` | member | Team repo access list |
| PUT / DELETE | `/orgs/{name}/teams/{teamId}/repos/{owner}/{repo}` | org owner | `{access: "READ"\|"WRITE"\|"ADMIN"}`; org repos only |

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
| PATCH | `/admin/server` | admin: `{httpPort?, httpsEnabled?, sshPort?, syncIntervalMinutes?}`; ports 1-65535, interval 1-1440, HTTP/SSH ports must differ (invalid → 400) |
| GET | `/admin/backup` | admin: role + peers |
| POST | `/admin/backup/pairing` | admin: generate pairing token → `{url, token, expiresAt}` |
| GET | `/admin/logs` | admin: recent log lines |

## Backup (replica sync, token auth)

Primary-side routes authenticate with `Authorization: Bearer <pairing token>`
(LAN/Tailscale only; the token expires after 30 days). A replica's
`/sync-request` route authenticates with the primary token the replica saved
when paired. The pairing URL returned by `/admin/backup/pairing` uses
`https://` when HTTPS is enabled and prefers a Wi-Fi/Ethernet address.

| Method | Path | Notes |
|---|---|---|
| POST | `/backup/v1/sync-request` | primary → replica: pull now |
| GET | `/backup/v1/snapshot` | DB snapshot JSON (primary wins on import); optional `X-PocketGit-Replica-Url` header |
| GET | `/backup/v1/asset/{id}` | release asset bytes for a snapshot's asset id |
| POST | `/backup/v1/demote` | old primary accepts promotion of a replica (becomes REPLICA) |
| GET | `/backup/v1/status` | `{ "role": "PRIMARY" \| "REPLICA" }` |

A replica sends its own base URL as `X-PocketGit-Replica-Url` on snapshot
requests. The primary records it on the matching backup peer so that a push
can POST `/backup/v1/sync-request` to that URL (this is what enables the
auto-after-push sync).
