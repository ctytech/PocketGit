# Phone app: the host console

The phone app is an **appliance console**, not a second code editor. Its job
is to keep the server healthy, tell you how to reach it, show storage use,
and authorise or revoke backup phones. Repository work belongs to the
[web workspace](web-app.md).

Screenshots: [Server](screenshots/phone-server.png) · [Storage](screenshots/phone-storage.png) · [Backup](screenshots/phone-backup.png) · [Settings](screenshots/phone-settings.png)

## Bottom navigation

| Tab | Answers the question |
|---|---|
| **01 Server** | Is the server running? Where is it? What is my URL / SSH endpoint / QR? |
| **02 Storage** | How much space is used? What are the biggest repositories? Any LFS objects? |
| **03 Backup** | Am I primary or replica? Which phones may back me up? |
| **04 Settings** | Should it start after reboot? Which ports/HTTPS? Sync interval? |

Subpages (Access, Logs, QR scanner) have a Back button and are reached from
the Server or Settings screens.

## Server

- The black status block says **RUNNING** or **STOPPED** and shows the role
  (PRIMARY or REPLICA) and HTTP/HTTPS mode. **Start server** / **Stop server**
  controls the foreground service. Stopping does not delete anything.
- **Connection** shows the live URL, **Open web interface**, **Copy address**
  and **Show QR**. The QR encodes the plain web URL, useful for a laptop or
  tablet camera. The SSH endpoint is shown below it.
- **At a glance** shows repository count and bytes stored. **Access & invites**
  and **Logs** subpages are in the same scroll.
- "Private network only" is a promise, not a suggestion: use Wi-Fi/Ethernet
  or a VPN such as Tailscale, never a public port forward.
- If this device is a **replica**, a read-only notice appears here. All write
  actions are rejected until it is promoted.

## Storage

- Total bytes used by PocketGit, device free space, then three rows: git
  repositories, Git LFS objects, release assets.
- The repository list is sorted by local size and shows per-repo git size and
  LFS count/bytes. Management links go to the web workspace; there are no
  delete or create repo controls on the phone any more.
- **This is the only copy on this phone.** App-private files are removed by
  uninstall, "Clear storage" or factory reset. A paired replica is the live
  copy; a repository ZIP is a manual copy. The Storage screen rests this in a
  danger notice.

## Backup

The black role block is the source of truth:

- **PRIMARY** — this phone can authorise backup phones. **Generate pairing
  code** creates a new device with its own token and shows the QR, URL and
  token. Treat it as a secret: a backup token can read the entire snapshot,
  all LFS objects and private repositories read-only.
- **REPLICA** — this phone mirrors its primary. **Sync now** pulls immediately.
  **Promote to primary** asks for confirmation, attempts to demote the old
  primary and flips this device. Use it for planned failover or recovery.

**Authorized backup devices** lists label, last known URL and last sync
result. **Revoke** opens a confirmation dialog. Revoking deletes the device
record and invalidates its token immediately for snapshots, LFS and read-only
git. Other devices are unaffected. There is no expiry; a token lasts until
revoked.

**Pair with a primary** contains **Scan pairing QR code** (camera permission
is requested on first use; unrelated QR codes are ignored and scanning
continues) and manual URL + token fields for when the camera is unavailable
or you copied the values. Pairing changes this phone to REPLICA and starts a
sync.

See [Backup and restore](backup-and-restore.md) for the full model and the
recovery playbook.

## Settings

### Always-on

- **Resume after reboot** (stored as `server.auto_start`): a BootReceiver
  restarts the foreground service after Android boots and after the app is
  replaced. It cannot override Android's battery management.
- **Open Android app settings** opens the system app page, where you can
  exempt PocketGit from battery optimisation. For a permanently plugged-in
  phone, leave it charging and on Wi-Fi.
- The service is declared `specialUse` (not `dataSync`), avoiding Android
  15's six-hour dataSync cap.

### Network

- HTTP port, SSH port, HTTPS (self-signed), then **Save network settings**.
  Validation requires ports 1–65535 and HTTP≠SSH. Changes do not restart the
  server; go to Server → Stop → Start. The current server keeps running on
  the old port until then.
- Defaults: HTTP 8080, SSH 2222, HTTPS off. An emulator typically has 8080
  occupied; use e.g. 18081.
- Ports, TLS and always-on are device-local: the web admin can read them but
  cannot change them. The PATCH API exists for automation/tests.

### Replica sync and maintenance

- **Sync interval (minutes)**: 1–1440; replicas pull on this interval in
  addition to after-push notifications and **Sync now**.
- **Access & invites** opens the account list (disable/enable non-admin
  users; create invite codes) and invite list. Invite codes are single-use
  and expire after 7 days. This screen is read-only on a replica.
- **Server logs** shows the last 200 entries, newest first. Errors are shown
  in red; sync failures and server startup errors also include their message.
- **Open source licenses** shows the third-party notices shipped with the app,
  the text the server provides at `/licenses.md`.
- The version, storage root and data warning sit at the bottom.

## Setup, QR scanner and access

- **Setup** is shown on first run: admin account, then **Start server** /
  **Open the host console**. It no longer asks for a shared storage folder.
- **Scan pairing QR code** opens the camera with a black support bar; the QR
  payload must be `{ "type": "pocketgit-pair", "url": "...", "token": "..." }`.
  If camera permission is denied, use the manual fields on Backup.
- **Access & invites** shows all accounts with role/status, an Enable/Disable
  action for non-admins, a create-invite action and the current invite list.
  The code is shown once; use Copy code.
- **Server logs** is the first place to look after a failed sync or startup.

## Status meanings

| Status | Meaning |
|---|---|
| RUNNING / STOPPED | Foreground server process and listeners active / not active |
| PRIMARY | Source of truth; can authorise backup devices |
| REPLICA | Read-only mirror; writes rejected until promoted |
| Last sync OK/failed | Result of the last replica pull; details in Logs |
| Waiting for its first sync | A device token exists but no replica has contacted the primary |

---

[← Documentation index](README.md)
