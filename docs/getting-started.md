# Getting started

**Goal:** go from a fresh checkout to a cloneable repository served from a
phone, in one pass.

**You need:** an Android 10+ phone or emulator, a computer on the same Wi-Fi
or VPN, JDK 17, Android SDK 35, Node 22, adb, git. PocketGit has no hosted
service — you run the phone and the code is yours.

## 1. Build and install

From the repository root:

```sh
cd web && npm install && npm run build && cd ..
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The web build is copied into the APK assets by Gradle. A web-only edit needs
both commands again.

## 2. First run on the phone

1. Open **PocketGit**. The setup screen asks for the one admin account:
   username, password (8+ characters) and confirmation.
2. Tap **Create admin account**. The host console opens on **Server**.
3. Open **Settings → Network**. HTTP defaults to 8080; SSH defaults to 2222.
   - On an Android emulator port 8080 is often already busy: set HTTP to
     **18081** and keep SSH at 2222.
   - Change nothing on a real phone unless you need to.
   - Tap **Save network settings**. These fields take effect only after the
     server is stopped and started.
4. Return to **Server** and tap **Start server**. Android shows the ongoing
   PocketGit notification while the server is in the foreground.

You now have a live web address such as `http://192.168.1.20:8080`. If you
changed the HTTP port, it will show that port. There is no shared-folder
picker: all hosted data lives in the app's private storage from here on.

## 3. Open the web workspace

- On the phone, tap **Open web interface**. On another device on the same
  Wi-Fi/VPN, open the displayed URL.
- Or tap **Show QR** and scan it from the computer/tablet.
- Log in with the admin account you just created.

The first page is **Overview**. Try **New repository**, give it a name,
choose Private or Public, leave **Initialize with a README.md** checked and
create it. The repository page opens on the Files tab.

If the URL uses a Wi-Fi address that your laptop cannot reach, check that both
devices are on the same network or VPN (e.g. Tailscale). PocketGit is LAN/VPN
only.

## 4. Get a clone on your laptop

On the repository page, the **Clone** card gives the exact URL. From a
terminal, use your username and password (or, better, a personal access
token):

```sh
git clone http://admin:password@<phone-ip>:8080/admin/hello.git
cd hello
echo "hello from my pocket" > hello.txt
git add hello.txt
git commit -m "First commit from the laptop"
git push
```

`<phone-ip>` is the host name in the Clone card, for example `192.168.1.20`.
For HTTP, the username and password are the same as the web login. A personal
access token is stronger and easier to revoke:

1. In the web GUI open **Account → Personal access tokens**.
2. Create a token (for example "laptop-git") and copy it — it is shown once.
3. Use the token as the password, or as `Authorization: Bearer <token>` for
   the API. Tokens have the same access as your account.

SSH is also available: add your public key on **Account → SSH keys**, then
clone `ssh://admin@<phone-ip>:2222/admin/hello.git`. See
[Git workflows](git-workflows.md) for credential helpers, fingerprints,
branches, releases and Git LFS.

## 5. Choose your next step

- **Give one repository to a collaborator?** Repository → Settings →
  Collaborators, then invite them from **Server admin → Invite codes**.
- **Keep a second copy?** On the primary phone open **Backup → Generate
  pairing code**, then scan it from a second phone's Backup tab. Each backup
  device gets its own revocable token; read
  [Backup and restore](backup-and-restore.md).
- **Run it on an old phone permanently?** Read
  [Operations](operations.md) and enable **Resume after reboot** in Settings.
- **Store big binaries?** Install Git LFS on your laptop, then `git lfs track
  "*.bin"` and push over HTTP(S) — see [Git workflows](git-workflows.md#git-lfs).
- **Prefer HTTPS?** Settings → HTTPS (self-signed) → Save → restart the server.
  Browsers show a certificate warning for the self-signed certificate; sign
  in and continue. Git clients need to trust the certificate or use a
  per-command override while testing.

## Good to know

- **Do not uninstall the app** until you have a replica or ZIP copies: the app's
  private storage (repositories, LFS objects, release assets, database) goes
  with it.
- Sessions and browser state are device-local. After a replica imports a new
  snapshot, old browser sessions are cleared by design.
- If you cannot reach the page: Server must say RUNNING; check the HTTP port,
  the Wi-Fi/VPN, and the "Private network only" note on the Server screen.
  [Troubleshooting](troubleshooting.md) covers the common cases.

## Next

- [Phone app](phone-app.md) — every console tab and status
- [Web app](web-app.md) — the repository workspace
- [Architecture](architecture.md) — what is actually running

---

[← Documentation index](README.md)
