# Web app: the repository workspace

The web GUI is the full coding workspace for PocketGit. It is one Vue SPA
served by the phone at the URL shown on its Server screen. It adapts from a
1440px desktop down to a 390px phone browser; on narrow screens the sidebar
becomes a drawer.

## Finding your way

- **Sidebar:** Overview, Repositories, Activity, Organizations, Account and
  (for an admin) Server admin. A server chip shows PRIMARY/REPLICA.
- **Top bar:** global search, the `/` keyboard shortcut, **New repository**
  and login/logout. A **Read-only replica** banner sits above every page when
  this host is a replica.
- **Overview** (signed in) is the dashboard: repository count, stars received,
  organizations, server mode, recent repositories and latest activity. Signed
  out, the same route is the public landing page with recently updated public
  repositories.
- **Repositories** has All / Mine / Private / Public / Following filters and a
  local text filter.
- **Search** covers *Repositories*, *Code* and *Commits*; the query and type
  are placed in the URL so results are linkable.
- **Activity** has All activity and Following. Following is the real filter
  behind the repository's **Follow** button.
- **Open source licenses** (the footer link) lists every third-party component
  in the app with its license. The same text is served as plain text at
  `/licenses.md`.

## Repository page

The header shows owner/repository, visibility, default branch, update time
and whether it is a fork. Actions: **Star** (bookmark; count shown),
**Follow** (adds its events to the Following activity view), **Fork** and
**Sync upstream** for forks.

The **Clone** card gives the HTTP clone URL, a copy button, an expandable SSH
URL and a note about tokens. The other side card has repository data and a
**Download ZIP** link for the selected ref.

### Tabs

| Tab | What it does |
|---|---|
| **Files** | Branch picker, breadcrumb path, directory/file list, text preview with binary detection, README rendering, archive upload, ZIP download |
| **Commits** | History for the selected branch; message, author, relative time, expandable full message |
| **Branches** | Branch and tag lists plus create a tag at a branch |
| **Issues** | All/Open/Closed filter, new issue form, issue list; detail page has comments and close/reopen |
| **Pull requests** | List and new PR form; create same-repo, fork-to-current and fork-to-upstream PRs; detail page shows diff files, merge/close/reopen and comments |
| **Releases** | Create release, Markdown notes, attach files, download assets |
| **Large files** | Git LFS inventory (count, bytes, per-object limit) and setup commands |
| **Settings** | Description/visibility, collaborators, webhooks and delete repository |

**Files** details: choose a branch in the picker, navigate folders via links
with the path in the URL, click a file to preview it, or upload a `.zip`,
`.tar.gz` or `.tgz` archive (it becomes a commit on the default branch).
README is loaded only at the repository root; the ZIP link uses the
currently chosen branch. Repository names cannot be renamed — that would
change every clone URL and backup path.

**Issues** support Markdown bodies/comments and open/closed state. **Pull
requests** work for same-repo branches, from a fork in your account, and from
a fork back to its upstream (via the "Open a pull request to upstream" form
on the fork page). The detail page shows file diffs with added/deleted line
colouring and merge/close/reopen controls.

**Releases** can create a tag-backed release; assets are uploaded from the
release card and downloaded via a per-release link.

**Settings** loads the collaborator and webhook sections separately so a
non-manager still sees the page instead of an empty error. Collaborators can
be added with READ/Write/Admin role. Webhooks take a payload URL, optional
comma-separated events (currently `push` is delivered) and optional HMAC
secret. Delete is behind a confirmation.

**Large files** explains how to use Git LFS on a laptop and lists objects on
the server. It does not upload large files for you; LFS uses git from the
command line.

## Account

- **Personal access tokens**: name it, copy the one-time secret, use it as
  the HTTP git password or `Authorization: Bearer <token>` for API calls.
  Revoke from the list. Tokens are not scoped; they have your permissions.
- **SSH keys**: add an OpenSSH public key with a title and see its SHA256
  fingerprint. Delete when a laptop is retired.
- **Profile strip** shows your username and role.

## Organizations and teams

Organizations own repositories under their name. The Organizations list
offers a simple creation form; the organization page shows repositories,
members, teams and team access. Roles: member vs owner; team access READ,
WRITE or ADMIN. The last owner cannot be removed. Org owners can create
organization repositories and manage teams/members; team members see their
teams. Org-owned repositories clone at `/<org>/<repo>.git`.

## Server admin

Admin-only. It is deliberately **read-only for network settings** — ports,
HTTPS and always-on belong to the phone's Settings screen because changing
them requires a phone-side restart.

- Server cards: running state, role, repository count, local data. The
  network/status panel lists web URL, HTTP/SSH ports, HTTPS, sync interval,
  version, storage path.
- **Backup devices**: Generate pairing code (shows URL and token), list
  authorised devices with last sync and last URL, revoke with confirmation.
  For a scannable QR use the host phone's Backup tab; the token/URL are the
  same mechanism. The token does not expire until revoked.
- **Users**: disable/enable non-admin accounts.
- **Invite codes**: create a one-time code (shown once; expires after 7
  days), copy it, delete unused or old codes.
- **Recent logs**: recent server log lines, ERROR highlighted.

## Permissions and read-only behaviour

- Public repos are visible to visitors. Private repos need a viewer account,
  collaborator access or org/team access.
- Global admins can manage everything. Repository owners/admins can update
  settings, manage collaborators/webhooks and delete. Writers can push, open
  same-repo PRs, create tags/releases and upload archives/assets. Viewers can
  open issues, comment, star/follow and open a cross-repo PR from a fork they
  can view.
- A replica rejects POST/PATCH/DELETE writes, git receive-pack and LFS upload
  and shows the banner. UI buttons reflect this; the API remains the source of
  truth.
- Stale browser sessions after a replica imports a snapshot are intentional:
  sessions are device-local. Log in again.

## What the web UI does not do

- Rename a repository; change server ports/HTTPS; upload LFS bytes by drag and
  drop (use git-lfs); Git LFS file locking; and label management is API-only.
- Manage SAF/shared folders — that feature was removed with the storage
  redesign. See [Decisions](decisions.md).

---

[← Documentation index](README.md)
