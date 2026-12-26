# Phone app: the host console

The phone app is an **appliance console**, not a second code editor. It keeps
the server running, tells you how to reach it, shows storage use and
authorises or revokes backup phones. Repository work belongs to the
[web workspace](web-app.md).

Screenshots: [Server](screenshots/phone-server.png) · [Storage](screenshots/phone-storage.png) · [Backup](screenshots/phone-backup.png) · [Settings](screenshots/phone-settings.png)

## Bottom navigation

| Tab | Answers the question |
|---|---|
| **01 Server** | Is the server running, and where do I find it? |
| **02 Storage** | How much space is used, and by which repositories? |
| **03 Backup** | Am I primary or replica? Which phones may back me up? |
| **04 Settings** | Ports, HTTPS, always-on, sync interval, accounts, logs |

## Server

- **Status block.** **RUNNING** or **STOPPED**, the role (**PRIMARY** or
  **REPLICA**) and whether HTTPS is on. **Start server** and **Stop server**
  control the foreground service; stopping deletes nothing. A start that fails
  (port in use, unreadable certificate) ends in STOPPED, and the reason is in
  **Logs**.
- **Connection.** The web address with **Open web interface**, **Copy
  address** and **Show QR**. The QR holds the plain web address. The SSH
  address and its port are shown below.
- **At a glance.** Repository count and stored bytes; on a replica also the
  last sync time and result. **Access & invites** and **Logs** open the
  subpages described under Settings.
- On a replica a notice says that content is pulled from the primary and
  cannot be changed here.
- "Private network only" is a promise, not a suggestion: use Wi-Fi or a VPN
  such as Tailscale, never a public port forward.

## Storage

- Total bytes used by PocketGit and the device's free space, then three rows:
  git repositories, Git LFS objects and release assets.
- **Repositories** lists each repository by local size with its LFS count and
  bytes. **Open the web interface** leads to the web workspace: repositories
  are created and deleted there, not on the phone.
- A red notice restates the rule: uninstalling the app or clearing its storage
  erases these files. A paired backup phone is the second copy.

## Backup

What the tab shows depends on the role.

**As PRIMARY**

- **Pair a backup phone.** **Generate pairing code** creates a new authorised
  device with its own token and shows a QR code, the URL and the token;
  **Hide code** clears them. Treat all three as a secret: the token can read
  the entire snapshot, every LFS object and every private repository,
  read-only.
- **Authorized backup devices.** Label, last known URL and last sync result of
  each device. **Revoke** asks for confirmation, then deletes the device and
  its token at once. Other devices are unaffected. Tokens never expire; revoke
  a phone you no longer use.

**As REPLICA**

- **Replica sync.** The primary's URL and the last sync time and result.
  **Sync now** pulls immediately. **Promote to primary** asks for
  confirmation, tries to demote the old primary and flips this phone's role.
- **Pair with a primary phone** lets the replica follow another primary
  instead.

**Pair with a primary phone** works on any phone: **Scan pairing QR code**
(camera permission is requested on first use; QR codes that are not PocketGit
pairing codes are ignored and scanning continues), or type the **Primary URL**
and **Pairing token**, then **Switch this phone to replica**. The phone fetches
everything first and becomes REPLICA only once that first sync has succeeded.
If it fails — wrong address, wrong token, primary unreachable — the phone
stays PRIMARY with its own data and shows **Pairing failed**.

The QR payload is `{ "type": "pocketgit-pair", "url": "…", "token": "…", "pin": "…" }`.
`pin`, the SHA-256 of the primary's HTTPS public key, is present only when the
primary serves HTTPS. See [Backup and restore](backup-and-restore.md) for the
full model and the recovery playbook.

## Settings

### 01 Always-on

- **Resume after reboot** restarts the server after Android boots and after
  the app is updated. It cannot override the system's battery management.
- **Open Android app settings** leads to the system page where PocketGit can
  be exempted from battery optimisation. For a phone that stays plugged in,
  keep it charging and on Wi-Fi.
- The service is declared `specialUse`, which avoids Android 15's six-hour
  limit on `dataSync` services.

### 02 Network

- **HTTP port**, **SSH port** and **HTTPS (self-signed)**, then **Save network
  settings**. Ports must be 1–65535, differ from each other and leave 18080
  free: behind HTTPS the server engine itself listens there. Defaults are
  HTTP 8080, SSH 2222 and HTTPS off. An emulator usually needs another HTTP
  port, such as 18081.
- Saving changes nothing until the server is stopped and started again.
- **SSH host key** shows the SHA-256 fingerprint of this phone's SSH key with
  a **Copy** button. It is the value SSH asks you to confirm on a first
  connection; the key is created on demand, so the fingerprint is there
  before the server ever ran.
- Ports, HTTPS and always-on belong to the device. The web admin page shows
  them read-only, together with the host key fingerprint; the PATCH API
  exists for automation.

### 03 Replica sync

- **Sync interval (minutes)** and **Save interval**: 1–1440, default 5. A
  replica pulls on this interval as well as after every push to the primary
  and on **Sync now**. A changed interval applies within 30 seconds.

### 04 Maintenance

- **Access & invites** lists the accounts with **Disable** / **Enable** for
  non-admin accounts, and the invite codes. **Create invite code** issues a
  single-use code that expires after 7 days; it is shown once, so use **Copy
  code**. New users redeem it on the web registration page. On a replica this
  screen is read-only.
- **Server logs** shows the last 200 events, newest first, with errors in red.
  Startup and sync errors include their message. It is the first place to look
  after a failed start or sync.
- **Open source licenses** shows the third-party notices the server also
  provides at `/licenses.md`.
- **Storage root** and a red notice on what uninstalling deletes.

## Setup and QR scanner

- **Setup** appears on first run: choose the one admin account (password of 8
  or more characters) and tap **Create admin account**. The same screen then
  offers **Start server** and **Open the host console**.
- **Scan pairing QR code** opens the camera on a black support bar. If camera
  permission is denied, use the manual fields on the Backup tab.

## Status meanings

| Status | Meaning |
|---|---|
| RUNNING / STOPPED | Foreground server and listeners active / not active |
| PRIMARY / REPLICA | Source of truth / read-only mirror until promoted |
| Last sync OK / failed | Result of the replica's last pull; the message is in Logs |
| Never synced / Waiting for its first sync | A device token exists but no replica has used it yet |
| Pairing failed | The first sync did not succeed; the phone stayed PRIMARY |

---

[← Documentation index](README.md)
