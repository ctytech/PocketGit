# Getting started

**Goal:** go from a fresh checkout to a cloneable repository served from a
phone, in one pass.

**You need:** an Android 10+ phone or emulator, a computer on the same Wi-Fi
or VPN, JDK 17, Android SDK platform 35, Node 22, adb and git. PocketGit has
no hosted service: the phone is the server and the code stays with you.

## 1. Build and install

```sh
git clone https://github.com/ctytech/PocketGit.git
cd PocketGit
cd web && npm install && npm run build && cd ..
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Gradle copies the web build into the APK, so a web-only change needs both
commands again.

## 2. First run on the phone

1. Open **PocketGit**. The setup screen asks for the one admin account:
   username, password (8 or more characters) and its confirmation. There is
   no password recovery, so store it safely.
2. Tap **Create admin account**. Setup continues with **Start the host**;
   choose **Open the host console** for now and set the ports first.
3. Open **Settings → Network**. HTTP defaults to 8080 and SSH to 2222.
   - On an emulator port 8080 is usually busy: set HTTP to **18081** and keep
     SSH at 2222.
   - Leave a real phone on the defaults unless its ports are taken.
   - Tap **Save network settings**. Network changes apply the next time the
     server starts.
4. Return to **Server** and tap **Start server**. Android shows a PocketGit
   notification while the server runs.

The Server screen now shows a live address such as `http://192.168.1.20:8080`.
All hosted data lives in the app's private storage.

## 3. Open the web workspace

- On the phone, tap **Open web interface**. On another device on the same
  Wi-Fi or VPN, open the address shown.
- Or tap **Show QR** and scan it with the computer or tablet.
- Sign in with the admin account.

The first page is **Overview**. Choose **New repository**, give it a name,
pick Private or Public, leave **Initialize with a README.md** checked and
create it. The repository page opens on the Files tab.

If the laptop cannot reach the address, check that both devices are on the
same network or VPN (for example Tailscale). PocketGit serves a LAN or VPN
only.

## 4. Get a clone on your laptop

The **Clone** card shows the repository URL:

```sh
git clone http://<phone-ip>:8080/admin/hello.git
cd hello
echo "hello from my pocket" > hello.txt
git add hello.txt
git commit -m "First commit from the laptop"
git push
```

Git asks for a username and password. The admin account works, but a personal
access token is stronger and can be revoked on its own:

1. In the web UI open **Account → Personal access tokens**.
2. Create a token (for example "laptop-git") and copy it; it is shown once.
3. Give it as the password, or send it as `Authorization: Bearer <token>` to
   the API. A token has the same access as the account that created it.

SSH works as well: add a public key under **Account → SSH keys** and clone
`ssh://admin@<phone-ip>:2222/admin/hello.git`. [Git workflows](git-workflows.md)
covers credential helpers, branches, releases and Git LFS.

## 5. Choose your next step

- **Give one repository to a collaborator?** Create an invite code under
  **Server admin → Invite codes** (or on the phone under **Access & invites**)
  and send it; they register at `/register` with it. Then add them under
  **Repository → Settings → Collaborators**.
- **Keep a second copy?** On the primary phone open **Backup → Generate
  pairing code** and scan it from a second phone's Backup tab. Each backup
  device gets its own revocable token; read
  [Backup and restore](backup-and-restore.md).
- **Run it on an old phone permanently?** Read [Operations](operations.md) and
  enable **Resume after reboot** in Settings.
- **Store large binaries?** Install Git LFS on the laptop, then
  `git lfs track "*.bin"` and push over the HTTP(S) remote; see
  [Git workflows](git-workflows.md#git-lfs).
- **Prefer HTTPS?** In Settings turn on **HTTPS (self-signed)** and restart
  the server. Browsers warn that no authority signed the certificate;
  continue past the warning. Git verifies it once it has the phone's
  certificate chain — see
  [Git workflows](git-workflows.md#http-and-https) — or stay on HTTP within a
  trusted network or a private VPN.

## Good to know

- **Do not uninstall the app** until you have a replica or ZIP copies. Its
  private storage — repositories, LFS objects, release assets and the
  database — goes with it.
- Sessions belong to the device. After a replica imports a snapshot, browsers
  must sign in again.
- If the page does not load, the Server screen must say RUNNING; then check
  the port, the Wi-Fi or VPN, and the address.
  [Troubleshooting](troubleshooting.md) covers the common cases.

## Next

- [Phone app](phone-app.md): every console tab and status
- [Web app](web-app.md): the repository workspace
- [Architecture](architecture.md): what is actually running

---

[← Documentation index](README.md)
