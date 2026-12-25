# HTTP API reference

PocketGit provides a compact JSON API under `/api/v1` for the web GUI and
automation, alongside git smart HTTP, Git LFS and backup endpoints outside
that prefix. This page is the lookup reference: [Architecture](architecture.md)
explains the moving parts and [Security model](security.md) explains the
credential model. The route tables below are the normative contract; there is
no separate generated OpenAPI document.

**Base URL** `http://<phone-ip>:<http-port>` (or HTTPS when enabled). **API
prefix** `/api/v1` unless a table says `/backup/v1`.

## Quick start

```sh
BASE=http://127.0.0.1:8080
curl -s "$BASE/api/v1/health"

# Log in; the response sets the pocketgit_session cookie.
curl -s -c /tmp/pg.cookie -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"password123"}' \
  "$BASE/api/v1/auth/login"

curl -s -b /tmp/pg.cookie "$BASE/api/v1/repos"
```

Replace the sample credentials. A personal access token works for API clients:
`-H 'Authorization: Bearer <PAT>'`.

## Conventions

- **Auth column.** `none` = anonymous; `session` = browser cookie or PAT;
  `admin` = ADMIN user; `view` = can view the repo; `writer` = write access;
  `org owner` / repo owner-admin are resolved by `AuthService.repoAccess`.
  Mutating routes additionally require a PRIMARY: a replica answers 403
  `"This device is a replica (read-only)"`.
- **Payloads.** JSON request and response bodies in UTF-8 unless a route says
  multipart. Send `Content-Type: application/json` for JSON bodies. Errors are
  `{"error":"message"}` with an HTTP status 400/401/403/404/409/413/422/500.
- **Timestamps** are epoch milliseconds. IDs are database integers. All
  routes use lower-case route path except the literal top-level groups
  shown (`/api/v1`, `/backup/v1`); owner and repo names match exactly.
- **Lists are not paginated.** PocketGit is a personal host, so list endpoints
  return the complete visible array. Do not treat array order as stable
  except where documented.
- **Unknown JSON fields are ignored** on request/snapshot decoding. New
  response fields may be added; clients should ignore unknown fields too.
- **Git routes are not under /api/v1.** Smart HTTP and LFS are described in
  their own sections below; Git LFS uses `application/vnd.git-lfs+json`.
- **The web UI and the license notices are static and public.** The SPA, its
  assets and `/licenses.md` (`text/plain; charset=utf-8`, the third-party
  notices) need no token.

Base path for REST: `/api/v1` unless noted. JSON bodies. The web UI
authenticates with the `pocketgit_session` cookie (set on login); the same
endpoints also accept `Authorization: Bearer <PAT>`. Git HTTP
(`/<owner>/<repo>.git/*`) uses Basic auth (password or PAT) and is documented
below alongside Git LFS. Errors are `{ "error": "<message>" }` with a suitable
HTTP status. All timestamps are epoch milliseconds.

**Token summary.** Browser sessions and PATs belong to users. Per-device
backup tokens are separate: a valid token is accepted for read-only git
`git-upload-pack`, snapshot/asset downloads and LFS download batches. It is
never a user session, never allows push and does not expire. Revoke it with
`DELETE /api/v1/admin/backup/peers/{id}`.

## Public site info

`GET /api/v1/health` → 200:

```json
{ "ok": true, "version": "0.1.0", "serverName": "PocketGit",
  "role": "PRIMARY", "httpPort": 8080, "sshPort": 2222, "httpsEnabled": false }
```

`role` is `PRIMARY` or `REPLICA`. The web UI uses this to show the read-only
replica banner. `GET /backup/v1/status` returns `{"role":"PRIMARY"|"REPLICA"}`
and requires a pairing/primary token.

Other GET endpoints: any visible repository metadata, trees and blobs need
only the appropriate view permission; private content without auth returns
401/403.

## Auth / account

| Method | Path | Auth | Body / notes |
|---|---|---|---|
| POST | `/auth/login` | none | `{username, password}` → 200 `{user}` + session cookie |
| POST | `/auth/logout` | session | clears cookie |
| GET | `/auth/me` | session | current user or 401 |
| POST | `/auth/register` | none | `{inviteCode, username, password}` → creates user |
| GET | `/account/tokens` | session | list PATs (prefix + createdAt, never secret) |
| POST | `/account/tokens` | session | `{name}` → `{id, token}` (shown once) |
| DELETE | `/account/tokens/{id}` | session | revoke |
| GET | `/account/ssh-keys` | session | list keys |
| POST | `/account/ssh-keys` | session | `{title, publicKey}` |
| DELETE | `/account/ssh-keys/{id}` | session | |

## Users / invites / admin server

| Method | Path | Auth |
|---|---|---|
| GET | `/admin/users` | admin |
| POST | `/admin/users/{id}/disable` / `enable` | admin |
| GET | `/admin/invites` | admin |
| POST | `/admin/invites` | admin → `{id, code, expiresAt}` (shown once) |
| DELETE | `/admin/invites/{id}` | admin |
| GET | `/admin/server` | admin |
| PATCH | `/admin/server` | admin |
| GET | `/admin/logs` | admin |

`GET /admin/server` returns:
`{running, httpPort, httpsEnabled, sshPort, serverRole, syncIntervalMinutes,
storagePath, version, localUrl, storage: {repoCount, gitBytes, lfsCount,
lfsBytes, assetsBytes, freeBytes}}`.
`PATCH /admin/server` accepts `{httpPort?, httpsEnabled?, sshPort?,
syncIntervalMinutes?}`; ports 1–65535, interval 1–1440, HTTP and SSH ports must
differ (invalid → 400). **These are device-local settings:** changing ports or
HTTPS only takes effect after stopping and starting the server on the host
phone. The web GUI intentionally shows them read-only; the PATCH endpoint
remains for automation.

## Repositories

| Method | Path | Auth |
|---|---|---|
| GET | `/repos` | public repos only when anonymous; all visible when signed in |
| GET | `/repos?owner=<name>` | `<name>` may be a username or org name |
| POST | `/repos` | session: `{name, description, visibility: "public"\|"private", initializeReadme}` |
| GET | `/repos/{owner}/{repo}` | metadata |
| PATCH | `/repos/{owner}/{repo}` | owner/admin: `{description?, visibility?}` |
| DELETE | `/repos/{owner}/{repo}` | owner/admin; also deletes LFS + release assets |
| GET | `/repos/{owner}/{repo}/tree?ref=&path=` | file listing at ref |
| GET | `/repos/{owner}/{repo}/blob?ref=&path=` | file content (text, base64 `contentBase64`) |
| GET | `/repos/{owner}/{repo}/commits?ref=&path=` | commit history (newest first) |
| GET | `/repos/{owner}/{repo}/commits/{sha}` | single commit |
| GET | `/repos/{owner}/{repo}/diff?from=&to=` | unified diff |
| GET | `/repos/{owner}/{repo}/branches` | branch names |
| GET | `/repos/{owner}/{repo}/tags` | tag names + target sha |
| POST | `/repos/{owner}/{repo}/tags` | writer: `{name, ref}` |
| DELETE | `/repos/{owner}/{repo}/tags/{name}` | writer |
| GET | `/repos/{owner}/{repo}/lfs` | view: `{objects: [{oid,size,createdAt}], totalBytes, limitBytes}` |
| GET | `/repos/{owner}/{repo}/archive?ref=` | view: ZIP of the tree (Content-Disposition attachment) |
| GET | `/repos/{owner}/{repo}/collaborators` | owner/admin |
| PUT | `/repos/{owner}/{repo}/collaborators/{username}` | owner/admin: `{role: "read"\|"write"\|"admin"}` |
| DELETE | `/repos/{owner}/{repo}/collaborators/{username}` | owner/admin |
| POST | `/repos/{owner}/{repo}/upload` | writer, multipart `file` (zip or tar.gz) |

`RepoDto` includes `ownerUsername`, `visibility`, `defaultBranch`,
`starCount`, `starred`, `watching` (the follow subscription), `ownerOrgId`,
`forkOfId`, `forkNetworkId`, `forkParent` (`"owner/repo"`), `createdAt`,
`updatedAt`.

## Issues

`{owner}/{repo}/issues` — GET (list, `?state=open|closed|all`), POST
(`{title, body}`), GET `/{number}`, PATCH `/{number}` (`{title?, body?, state?}`),
POST `/{number}/comments` (`{body}`), GET `/{number}/comments`, GET
`/{number}/labels` (JSON array of label names), PUT `/{number}/labels`
(`{labels: [names]}`). Labels are managed per repo: GET/POST
`/repos/{owner}/{repo}/labels`.

## Forks, stars, follows, activity

| Method | Path | Auth | Notes |
|---|---|---|---|
| POST | `/repos/{owner}/{repo}/fork` | session + view | fork into caller's account → `{fork: RepoDto}` (idempotent) |
| POST | `/repos/{owner}/{repo}/sync` | writer | sync fork from parent → `{syncedBranches}` |
| GET | `/repos/{owner}/{repo}/star` | view | `{starred, count}` |
| POST / DELETE | `/repos/{owner}/{repo}/star` | session + view | star / unstar |
| GET | `/repos/{owner}/{repo}/watch` | view | `{watching}` |
| POST / DELETE | `/repos/{owner}/{repo}/watch` | session + view | follow / unfollow |
| GET | `/activity` | session | events for repos the user can view |
| GET | `/activity?scope=following` | session | only repos the user follows |

The API keeps the historical `watch` path name; the UI labels it **Follow**.
Unlike before, `scope=following` actually filters the feed.

## Pull requests (same-repo and cross-repo)

`{owner}/{repo}/pulls` — GET list, POST `{title, body, headBranch,
baseBranch, headOwner?, headRepo?}` (omit head fields for same-repo; set them
for a fork-to-upstream PR), GET `/{number}`, PATCH `/{number}`
(`{title?, body?, state?}`), GET `/{number}/diff` (works cross-repo), POST
`/{number}/comments`, GET `/{number}/comments`, POST `/{number}/merge` →
`{merged: true, sha}` (cross-repo merges always create a merge commit).

## Organizations & teams

Orgs own repositories (`ownerOrgId` on the repo; `ownerId` = 0). Effective
repo access = global admin > org owner > highest team access > direct
collaborator. Team access is `READ` / `WRITE` / `ADMIN`.

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/orgs` | session | Orgs the caller belongs to |
| POST | `/orgs` | session | `{name, description}` → creator becomes OWNER |
| GET | `/orgs/{name}` | session | Org metadata + caller role |
| POST | `/orgs/{name}/repos` | org owner | Create a repo under the org |
| GET | `/orgs/{name}/members` | member | List members |
| POST / DELETE | `/orgs/{name}/members/{username}` | org owner | `{role: "OWNER"\|"MEMBER"}`; last owner protected |
| GET / POST | `/orgs/{name}/teams` | member / org owner | list / create `{name, description}` |
| GET / PATCH / DELETE | `/orgs/{name}/teams/{teamId}` | member / org owner | |
| GET / POST / DELETE | `/orgs/{name}/teams/{teamId}/members[/{username}]` | member / org owner | Added user must be an org member |
| GET | `/orgs/{name}/teams/{teamId}/repos` | member | Team repo access list |
| PUT / DELETE | `/orgs/{name}/teams/{teamId}/repos/{owner}/{repo}` | org owner | `{access: "READ"\|"WRITE"\|"ADMIN"}`; org repos only |

## Releases

`{owner}/{repo}/releases` — GET list, POST `{tag, name, body}` (writer),
GET `/{tag}`, POST `/{tag}/assets` (multipart `file`, writer),
GET `/{tag}/assets/{assetId}/download` (view). The web Releases tab can
create releases, upload assets and download them.

## Search

`GET /search?q=&type=repos|code|commits` (default `repos`).

## Webhooks

`{owner}/{repo}/webhooks` — GET/POST (`{url, events: ["push"], secret}`),
DELETE `/{id}`. Owner/admin only; deliveries are recorded server-side and
signed `X-PocketGit-Signature: sha256=…` (HMAC of raw body when secret set).

## Admin backup devices

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/admin/backup` | admin | `PeerDto[]`: `{id,label,url,pairedAt,lastSyncAt,lastSyncOk}` |
| POST | `/admin/backup/pairing` | admin + PRIMARY | create a new device with its own token → `{url, token}` (**no expiresAt**) |
| DELETE | `/admin/backup/peers/{id}` | admin + PRIMARY | revoke that device (204); 404 if missing |

Generating a code creates a new authorized peer "`Backup device N`" with a
unique random token. The token is valid until that device is revoked. Phone
and web admin can both generate and revoke. The phone web admin panel also
lists the current devices.

## Backup (replica sync, token auth)

Primary-side routes authenticate with
`Authorization: Bearer <pairing token>`. A replica's `/sync-request` route
authenticates with the primary token the replica saved at pairing time.

| Method | Path | Notes |
|---|---|---|
| POST | `/backup/v1/sync-request` | primary → replica: pull now |
| GET | `/backup/v1/snapshot` | DB snapshot JSON (primary wins on import); optional `X-PocketGit-Replica-Url` and `X-PocketGit-Device` headers |
| GET | `/backup/v1/asset/{id}` | release asset bytes for a snapshot's asset id |
| GET | `/backup/v1/lfs/{repoId}/{oid}` | Git LFS object bytes for a snapshot's `lfsObjects` entry |
| POST | `/backup/v1/demote` | old primary accepts promotion of a replica (becomes REPLICA) |
| GET | `/backup/v1/status` | `{"role": "PRIMARY"\|"REPLICA"}` |

The snapshot JSON now has `lfsObjects`: `[{repoId, oid, size, createdAt}]`.
After importing a snapshot a replica downloads missing LFS files through the
backup LFS route, and missing release asset files through the asset route.
`X-PocketGit-Replica-Url` records the replica base URL on its peer (for
push-notification), and `X-PocketGit-Device` updates the peer label. Deleting
the peer row invalidates all these routes for its token immediately.

## Git LFS over HTTP (Git LFS 2.x basic transfer)

The LFS base URL is `<repo-url>/info/lfs` — for example
`http://phone:8080/owner/repo.git/info/lfs`. Auth is the same as git HTTP:
password/PAT as Basic; a pairing token (Bearer, or Basic with the token as
password) grants read-only download access. Uploads require a primary and
write access.

```
POST /<owner>/<repo>.git/info/lfs/objects/batch
PUT  /<owner>/<repo>.git/info/lfs/objects/<oid>
GET  /<owner>/<repo>.git/info/lfs/objects/<oid>
```

Batch request media type is `application/vnd.git-lfs+json`:

```json
{ "operation": "upload", "transfers": ["basic"],
  "objects": [ { "oid": "64 lowercase hex chars", "size": 1234 } ] }
```

The response has `transfer: "basic"` and per-object results:

```json
{ "transfer": "basic", "objects": [
  { "oid": "…", "size": 1234,
    "actions": { "upload": { "href": "http://host/owner/repo.git/info/lfs/objects/…" } } } ] }
```

- Upload batch: stream raw bytes to the PUT href. Server verifies SHA-256 and
  the 100 MiB per-object limit, then returns `{oid, size}` with 200. The
  server checks the upload body hash; mismatch → 422, too large → 413.
- Download batch: returns an `actions.download.href`. Missing object → 200
  with that object's `error: {code: 404, message: …}`. Public repo downloads
  need no auth; private ones follow repo view permissions.
- Upload batch for an existing object omits actions (idempotent). An invalid
  OID or over-limit declared size is an object-level error (422/413).
- Request bodies may omit `transfers`; only the basic transfer is supported.
  Locking endpoints are not implemented. A 401 includes
  `LFS-Authenticate: Basic realm="PocketGit"`.
- `GET /api/v1/repos/{owner}/{repo}/lfs` lists object metadata for the web
  **Large files** tab.

---

[← Documentation index](README.md)
