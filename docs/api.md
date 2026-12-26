# HTTP API reference

PocketGit provides a compact JSON API under `/api/v1` for the web GUI and
automation, alongside git smart HTTP, Git LFS and backup endpoints outside
that prefix. This page is the lookup reference: [Architecture](architecture.md)
explains the moving parts and [Security model](security.md) the credential
model. The route tables are the normative contract; there is no generated
OpenAPI document. Response shapes are typed in `web/src/api.ts`, which the SPA
uses.

**Base URL** `http://<phone-ip>:<http-port>`, or `https://` on the same port
when HTTPS is enabled. **API prefix** `/api/v1` unless a table says
`/backup/v1`.

## Quick start

```sh
BASE=http://127.0.0.1:8080
curl -s "$BASE/api/v1/health"

# Log in; the response sets the pocketgit_session cookie.
curl -s -c /tmp/pg.cookie -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"<password>"}' \
  "$BASE/api/v1/auth/login"

curl -s -b /tmp/pg.cookie "$BASE/api/v1/repos"
```

A personal access token works for API clients: `-H 'Authorization: Bearer <PAT>'`.

## Conventions

- **Auth column.** `none` = anonymous; `session` = browser cookie or PAT;
  `admin` = ADMIN user; `view` = can view the repo; `writer` = write access;
  `org owner` / repo owner-admin are resolved by `AuthService.repoAccess`.
  Mutating routes additionally require a PRIMARY: a replica answers 403
  `"This device is a replica (read-only)"`.
- **Payloads.** JSON request and response bodies in UTF-8 unless a route says
  multipart. Send `Content-Type: application/json` for JSON bodies. Errors are
  `{"error":"message"}` with an HTTP status 400/401/403/404/409/413/422/500.
- **Timestamps** are epoch milliseconds. IDs are database integers. Owner and
  repository names match case-insensitively and resolve to the canonical
  spelling.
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
- **Validation is strict.** An unknown enum value (`visibility`, `state`,
  `role`, `access`), a blank title or comment, a malformed webhook URL or
  release tag is 400 with the reason; nothing falls back to a default that
  would widen access. Usernames are 1–32 of `A-Z a-z 0-9 . _ -` and passwords
  need 8 or more characters. Repository, organization and team names are 1–100
  of the same characters, do not start with `.` or `-` and contain no `..`.
- **Size limits** answer 413 with the limit in the message:

  | What | Limit |
  |---|---|
  | `GET …/blob` preview | 2 MiB (clone or fetch the file instead) |
  | One file's patch in a diff | 512 KiB (`truncated: true` on that file) |
  | `POST …/upload` archive | 256 MiB compressed, 1 GiB expanded |
  | `POST …/releases/{tag}/assets` | 512 MiB per asset |
  | Git push over HTTP(S) | 1 GiB per push (larger history: Git LFS or several pushes) |
  | Git LFS object | 100 MiB |

- **History changed through the API reaches hooks and replicas.** A merge, a
  web upload, a fork sync and tag creation or deletion each fire `push`
  webhooks, appear in `/activity` and notify paired replicas, exactly like a
  git push.

The web UI authenticates with the `pocketgit_session` cookie set on login;
the same endpoints also accept `Authorization: Bearer <PAT>`. Git HTTP
(`/<owner>/<repo>.git/*`) uses Basic auth (password or PAT) and is documented
below alongside Git LFS.

**Token summary.** Browser sessions and PATs belong to users. Per-device
backup tokens are separate: a valid token is accepted for read-only git
`git-upload-pack`, snapshot/asset downloads and LFS download batches. It is
never a user session, never allows push and does not expire. Revoke it with
`DELETE /api/v1/admin/backup/peers/{id}`.

## Public site info

`GET /api/v1/health` → 200:

```json
{ "ok": true, "version": "0.1.0", "serverName": "PocketGit",
  "role": "PRIMARY", "httpPort": 8080, "sshPort": 2222, "httpsEnabled": false,
  "sshHostKeyFingerprint": "SHA256:…" }
```

`role` is `PRIMARY` or `REPLICA`; the web UI uses it to show the read-only
replica banner. `GET /backup/v1/status` returns `{"role":"PRIMARY"|"REPLICA"}`
and requires a pairing/primary token. `sshHostKeyFingerprint` is the SHA-256
fingerprint of the SSH host key in the form ssh clients print
(`SHA256:<base64>`). The key is created on demand, so the fingerprint exists
before the server first ran.

## Auth / account

| Method | Path | Auth | Body / notes |
|---|---|---|---|
| POST | `/auth/login` | none | `{username, password}` → 200 `{user}` + session cookie |
| POST | `/auth/logout` | session | clears cookie |
| POST | `/auth/register` | none | `{inviteCode, username, password}` → 201 `{user}`; 400 for a bad code, 409 when the username is taken; 403 on a replica |
| GET | `/auth/me` | session | current user or 401 |

The login cookie is `HttpOnly`, `SameSite=Lax` and, when HTTPS is enabled,
`Secure`. Registration is invite-only; a replica's users are the primary's to
manage.

| Method | Path | Auth | Body / notes |
|---|---|---|---|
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
| PATCH | `/admin/server` | admin + PRIMARY |
| GET | `/admin/logs` | admin → `[{id, time, level, message}]`, newest first, 200 at most |

Disabling a user ends their sessions and tokens immediately.

`GET /admin/server` returns:
`{running, httpPort, httpsEnabled, sshPort, sshHostKeyFingerprint, serverRole,
syncIntervalMinutes, storagePath, version, localUrl, storage: {repoCount,
gitBytes, lfsCount, lfsBytes, assetsBytes, freeBytes}}`.
`PATCH /admin/server` accepts `{httpPort?, httpsEnabled?, sshPort?,
syncIntervalMinutes?}` → 204; ports 1–65535 with 18080 reserved (behind HTTPS
the engine itself listens there on loopback), interval 1–1440, HTTP and SSH
ports must differ (invalid → 400). These are device-local settings: changed
ports or HTTPS take effect after stopping and starting the server on the host
phone. The web GUI shows them read-only; the PATCH endpoint is for automation.

## Repositories

| Method | Path | Auth |
|---|---|---|
| GET | `/repos` | public repos only when anonymous; all visible when signed in |
| GET | `/repos?owner=<name>` | `<name>` may be a username or org name |
| POST | `/repos` | session + PRIMARY: `{name, description, visibility: "public"\|"private", initializeReadme}` → 201 `RepoDto`; 409 when the name exists |
| GET | `/repos/{owner}/{repo}` | metadata |
| PATCH | `/repos/{owner}/{repo}` | owner/admin: `{description?, visibility?}` |
| DELETE | `/repos/{owner}/{repo}` | owner/admin; also deletes LFS + release assets |
| GET | `/repos/{owner}/{repo}/tree?ref=&path=` | file listing at ref |
| GET | `/repos/{owner}/{repo}/blob?ref=&path=` | file content (text, base64 `contentBase64`) |
| GET | `/repos/{owner}/{repo}/commits?ref=&path=&limit=` | commit history (newest first) |
| GET | `/repos/{owner}/{repo}/commits/{sha}` | single commit |
| GET | `/repos/{owner}/{repo}/diff?from=&to=` | unified diff |
| GET | `/repos/{owner}/{repo}/branches` | branch names |
| GET | `/repos/{owner}/{repo}/tags` | tag names + target sha |
| POST | `/repos/{owner}/{repo}/tags` | writer: `{name, ref}` |
| DELETE | `/repos/{owner}/{repo}/tags/{name}` | writer; 404 when no such tag exists |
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

Notes on the repository routes:

- `visibility` must be `public` or `private` on create and `PATCH`; anything
  else is 400.
- `GET …/commits?limit=` is clamped to 1–500 (default 100).
- Tags created here and releases are tagged as the acting user.
- `POST …/upload` and `GET …/archive` stream: the archive is spooled to a
  file before it is committed, and the ZIP is written to the response as it
  is produced, so large repositories never need to fit in the phone's heap.
- `DELETE /repos/{owner}/{repo}` removes every row in one transaction, including
  webhook deliveries and LFS metadata, then the working copy and files.

## Issues and labels

`{owner}/{repo}/issues` — GET (list, `?state=open|closed|all`), POST
(`{title, body}`), GET `/{number}`, PATCH `/{number}` (`{title?, body?, state?}`),
POST `/{number}/comments` (`{body}`), GET `/{number}/comments`, GET
`/{number}/labels` (JSON array of label names), PUT `/{number}/labels`
(`{labels: [names]}`).

Titles are 1–512 characters, comments and bodies up to 64 KiB; `state` is
`open` or `closed`. Numbers start at 1 and are never reused.

Labels are managed per repository: GET/POST `/repos/{owner}/{repo}/labels`
(owner/admin to create). A label is `{name, color}`: a name of 1–100
characters and a `#rrggbb` color (`#2563eb` when omitted).

## Forks, stars, follows, activity

| Method | Path | Auth | Notes |
|---|---|---|---|
| POST | `/repos/{owner}/{repo}/fork` | session + view | fork into caller's account → `{fork: RepoDto}` (idempotent) |
| POST | `/repos/{owner}/{repo}/sync` | writer | sync fork from parent → `{syncedBranches}` |
| GET | `/repos/{owner}/{repo}/star` | view | `{starred, count}` |
| POST / DELETE | `/repos/{owner}/{repo}/star` | session + view | star / unstar |
| GET | `/repos/{owner}/{repo}/watch` | view | `{watching}` |
| POST / DELETE | `/repos/{owner}/{repo}/watch` | session + view | follow / unfollow |
| GET | `/activity` | session | the latest 100 events for repos the user can view |
| GET | `/activity?scope=following` | session | the same, limited to repos the user follows |

The endpoint is named `watch`; the UI calls it **Follow**.

## Pull requests (same-repo and cross-repo)

`{owner}/{repo}/pulls` — GET list, POST `{title, body, headBranch,
baseBranch, headOwner?, headRepo?}` (omit head fields for same-repo; set them
for a fork-to-upstream PR), GET `/{number}`, PATCH `/{number}`
(`{title?, body?, state?}`), GET `/{number}/diff` (works cross-repo), POST
`/{number}/comments`, GET `/{number}/comments`, POST `/{number}/merge` →
`{merged: true, sha}`.

- The author must be able to view the base repository (and the head, for a
  fork PR). A same-repo PR also needs write access.
- `PATCH` accepts `state: "open"` or `"closed"`; the author or a repository
  admin. A merged PR cannot be reopened (409); `merged` is only ever set by the
  merge route.
- `/{number}/diff` is a three-dot diff against the merge base of the two
  branches, so it shows the PR's own changes, not commits already on the base.
  A file whose patch exceeds 512 KiB comes back with `truncated: true`.
- `merge` on a PR that is not open is 409. In one repository it fast-forwards
  when it can and creates a merge commit otherwise; a head already contained in
  the base is reported as merged at the base tip. Cross-repo merges always
  create a merge commit.

## Organizations & teams

Orgs own repositories (`ownerOrgId` on the repo; `ownerId` = 0). Effective
repo access = global admin > org owner > highest team access > direct
collaborator. Team access is `READ` / `WRITE` / `ADMIN`.

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/orgs` | session | Orgs the caller belongs to |
| POST | `/orgs` | session + PRIMARY | `{name, description}` → creator becomes OWNER |
| GET | `/orgs/{name}` | session | Org metadata + caller role |
| POST | `/orgs/{name}/repos` | org owner | Create a repo under the org |
| GET | `/orgs/{name}/members` | member | List members |
| POST / DELETE | `/orgs/{name}/members/{username}` | org owner | `{role: "OWNER"\|"MEMBER"}`; last owner protected |
| GET / POST | `/orgs/{name}/teams` | member / org owner | list / create `{name, description}` |
| GET / PATCH / DELETE | `/orgs/{name}/teams/{teamId}` | member / org owner | PATCH: `{name?, description?}` |
| GET / POST / DELETE | `/orgs/{name}/teams/{teamId}/members[/{username}]` | member / org owner | Added user must be an org member |
| GET | `/orgs/{name}/teams/{teamId}/repos` | member | Team repo access list |
| PUT / DELETE | `/orgs/{name}/teams/{teamId}/repos/{owner}/{repo}` | org owner | `{access: "READ"\|"WRITE"\|"ADMIN"}`; org repos only |

## Releases

`{owner}/{repo}/releases` — GET list, POST `{tag, name?, body?}` (writer),
GET `/{tag}`, POST `/{tag}/assets` (multipart `file`, writer),
GET `/{tag}/assets/{assetId}/download` (view). The web Releases tab can
create releases, upload assets and download them.

A release tag must be a valid git tag without `/` and without a leading `-`
(it is addressed as one path segment). The tag is created at the default
branch tip if it does not exist yet; a release is attached to an existing tag
without moving it. `name` defaults to the tag. A second release for the same
tag is 409.

## Search

`GET /search?q=&type=repos|code|commits` (default `repos`). Code and commit
search scan the default branch of each repository the caller can see, skip
files above 256 KiB and return at most 100 hits.

## Webhooks

`{owner}/{repo}/webhooks` — GET/POST (`{url, events: ["push"], secret}`),
DELETE `/{id}`. Owner/admin only; each delivery is POSTed with
`X-PocketGit-Event: push` and signed `X-PocketGit-Signature: sha256=…`
(HMAC of the raw body when a secret is set).

`url` must be an `http(s)` URL with a host and at least one event is
required. Redirects are not followed, so a signed body never travels to a
host nobody configured.

`GET {owner}/{repo}/webhooks/{id}/deliveries?limit=` lists the recorded
attempts of a hook, newest first (owner/admin; 404 for an unknown hook).
`limit` defaults to 20 and is at most 50. Each row is
`{id, event, success, responseCode, error, payloadBytes, createdAt}`:
`responseCode` is the receiver's answer, and `error` holds the reason when
there was none, in which case `responseCode` is null. The newest 50 are kept
per hook, failures are not retried, and they go when the hook is deleted.

## Admin backup devices

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/admin/backup` | admin | `PeerDto[]`: `{id,label,url,pairedAt,lastSyncAt,lastSyncOk}` |
| POST | `/admin/backup/pairing` | admin + PRIMARY | create a new device with its own token → `{url, token, pin}`; no expiry |
| DELETE | `/admin/backup/peers/{id}` | admin + PRIMARY | revoke that device (204); 404 if missing |

Generating a code creates a new authorised peer "`Backup device N`" with a
unique random token, valid until that device is revoked. Phone and web admin
can both generate and revoke.

`pin` is the SHA-256 of the primary's HTTPS public key (null over HTTP).
The phone's pairing QR carries it and the replica pins the key; a manual URL +
token pairing learns the key on its first successful sync instead. A phone
only becomes a replica after that first sync has succeeded.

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

The snapshot JSON includes `lfsObjects`: `[{repoId, oid, size, createdAt}]`.
After importing a snapshot a replica downloads missing LFS files through the
backup LFS route, and missing release asset files through the asset route.
`X-PocketGit-Replica-Url` records the replica base URL on its peer (for
push-notification), and `X-PocketGit-Device` updates the peer label. Deleting
the peer row invalidates all these routes for its token immediately.

## Git smart HTTP

`GET /<owner>/<repo>.git/info/refs?service=git-upload-pack|git-receive-pack`
and `POST /<owner>/<repo>.git/git-upload-pack|git-receive-pack`.

- **Auth:** Basic (password or PAT as password), Bearer PAT, or a pairing
  token for read-only fetch. Public repositories clone anonymously. A
  missing or wrong credential is 401 with `WWW-Authenticate: Basic`.
- **Replicas refuse pushes with 403**, at the advertisement and the pack
  exchange alike.
- **The default branch cannot be deleted** over HTTP or SSH: the ref update
  is rejected with `deletion of the current branch is prohibited`. Force
  pushes and deleting other branches are allowed.
- **Pushes are spooled to a file, fetches stream.** A clone's pack is written
  to the response as JGit produces it and a push is read from disk, so the
  size of a repository does not bound the phone's heap. Bodies above 1 GiB
  are 413.
- Advertisements and packs carry `Cache-Control: no-cache`. Owner and
  repository names are matched case-insensitively.
- A push runs post-push handling asynchronously: webhooks and replica
  notifications never hold the client's response open.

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
