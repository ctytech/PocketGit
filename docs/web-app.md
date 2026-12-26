# Web app: the repository workspace

The web UI is the full coding workspace for PocketGit: one Vue SPA served by
the phone at the address on its Server screen. It adapts from a 1440 px
desktop down to a 390 px phone browser, where the sidebar becomes a drawer.

## Finding your way

- **Sidebar:** Overview, Repositories, Activity, Organizations, Account and,
  for an admin, Server admin. A chip shows whether this host is PRIMARY or
  REPLICA.
- **Top bar:** global search (the `/` key focuses it), **New repository** and
  sign-in or sign-out. On a replica a **Read-only replica** banner sits above
  every page.
- **Overview** (`/`): signed in, it is the dashboard — repository count, stars
  received, organizations, server mode, recent repositories and latest
  activity. Signed out, it is the landing page with recently updated public
  repositories.
- **Repositories** (`/repos`): All / Mine / Private / Public / Following
  filters and a text filter.
- **Search** (`/search`): repositories, code and commits. The query and type
  are part of the URL, so results can be linked. Code and commit search scan
  the default branch of each repository you can see.
- **Activity** (`/activity`): everything, or only repositories you follow.
- **Sign-in and registration** (`/login`, `/register`): registration needs a
  single-use invite code from an admin. There is no open sign-up and no
  e-mail involved.
- **Open source licenses** (`/licenses`, linked in the footer) lists every
  third-party component with its license.
- An unknown address shows a not-found page with a way back.

## Repository page

The header shows owner/repository, visibility, default branch, update time
and whether it is a fork. Actions: **Star** (a bookmark; the count is shown),
**Follow** (adds its events to the Following activity view), **Fork** and
**Sync upstream** for forks.

The **Clone** card gives the HTTP clone URL, a copy button, an expandable SSH
URL and a note about tokens. The card beside it holds repository data and a
**Download ZIP** link for the selected ref.

### Tabs

| Tab | What it does |
|---|---|
| **Files** | Branch picker, breadcrumb path, directory and file list, text preview, README rendering, archive upload, ZIP download |
| **Commits** | History of the selected branch; message, author, relative time, expandable full message |
| **Branches** | Branch and tag lists, and create a tag at a branch |
| **Issues** | All / Open / Closed filter, new issue form, issue list; the detail page has comments and close/reopen |
| **Pull requests** | List and new pull request form, same-repo or across forks; the detail page shows the diff, comments and merge/close/reopen |
| **Releases** | Create a release, Markdown notes, attach files, download assets |
| **Large files** | Git LFS inventory (count, bytes, per-object limit) and the setup commands |
| **Settings** | Description and visibility, collaborators, webhooks, delete repository |

**Files.** Pick a branch, navigate folders (the path is part of the URL) and
click a file to preview it; binary files are detected and files above 2 MiB
are not previewed. At the repository root the README is rendered. **Upload
archive** commits the contents of a `.zip`, `.tar.gz` or `.tgz` file (at most
256 MiB compressed, 1 GiB expanded) to the default branch. **Download ZIP**
exports the selected branch as plain files, without history.

**Issues** take Markdown bodies and comments. **Pull requests** can be opened
between branches of one repository, from a fork in your account to the
repository it was forked from, and from a fork page back to its upstream. The
detail page shows the three-dot diff of the pull request; a patch the server
cut at its size limit is marked as truncated. **Releases** attach a title and
Markdown notes to a tag and accept files of up to 512 MiB each.

**Settings** loads the collaborator and webhook sections separately, so a
page still renders when one of them is not yours to read. Collaborators get a
READ, WRITE or ADMIN role. A webhook takes a payload URL, an optional
comma-separated event list (only `push` is delivered) and an optional HMAC
secret. **Deliveries** under a hook lists its latest attempts: delivered with
the status code, or failed with the reason. Deleting the repository asks for
confirmation.

Repositories cannot be renamed: that would change every clone URL and backup
path.

## Account

- **Personal access tokens**: name one, copy the secret (shown once), and use
  it as the HTTP git password or as `Authorization: Bearer <token>` for API
  calls. Revoke it from the list. Tokens are not scoped; they have your
  permissions.
- **SSH keys**: add an OpenSSH public key with a title and see its SHA256
  fingerprint. Delete the key when a laptop is retired.
- **Profile strip**: your username and role.

There is no form to change or reset a password. An account that loses its
password has to be replaced; the admin account cannot be replaced at all.

## Organizations and teams

Organizations own repositories under their name. The Organizations page
offers a creation form; the organization page shows repositories, members,
teams and team access. Roles are member and owner; team access is READ, WRITE
or ADMIN. The last owner cannot be removed. Organization owners create
organization repositories and manage teams and members; team members see
their teams. Organization repositories clone from `/<org>/<repo>.git`.

## Server admin

For admins only. Ports, HTTPS and always-on live on the host phone, because
changing them needs a phone-side restart: this page shows them read-only.

- **Server cards**: running state, role, repository count and local data. The
  network panel lists the web URL, HTTP and SSH ports, the SSH host key
  fingerprint, HTTPS, sync interval, version and storage path.
- **Backup devices**: **Generate pairing code** shows the primary URL, the
  token and, over HTTPS, the SHA-256 of the server's HTTPS public key. Each code
  adds a device with its own token, valid until it is revoked. The list shows
  every device with its last sync and last URL, and revokes with a
  confirmation. For a scannable QR code use the phone's Backup tab.
- **Users**: disable or enable non-admin accounts. A disabled account's
  sessions and tokens stop working at once.
- **Invite codes**: create a one-time code (shown once, valid for 7 days),
  copy it, and delete unused or expired codes.
- **Recent logs**: recent server log lines, with errors highlighted.

## Permissions and read-only behaviour

- Public repositories are visible to everyone. Private repositories need an
  account with view access: the owner, a collaborator, an organization or a
  team.
- Global admins can do everything. Repository owners and admins change
  settings, manage collaborators and webhooks, and delete. Writers push, open
  same-repo pull requests, create tags and releases, and upload archives and
  assets. Viewers open issues, comment, star, follow, and open a pull request
  from a fork they can view.
- A replica rejects every write — `POST`, `PATCH` and `DELETE`, git pushes
  and LFS uploads — and shows the banner. The buttons reflect this; the API
  remains the source of truth.
- Sessions belong to the device. After a replica imports a snapshot, browsers
  sign in again.

## What the web UI does not do

- Rename a repository, or change ports and HTTPS (use the phone's Settings).
- Upload LFS files by drag and drop (use git-lfs), or lock LFS files.
- Manage issue labels (the API does).

---

[← Documentation index](README.md)
