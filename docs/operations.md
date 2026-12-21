# Operations

This guide is for keeping PocketGit dependable, especially on an old phone
that is plugged in and left at home. It covers the day-2 concerns: power,
network, storage, upgrades and recovery.

## Supported setup

- Android 10 (API 29) or newer; PocketGit targets API 35.
- A trusted Wi-Fi network or private VPN (e.g. Tailscale). **Do not port-forward
  HTTP or SSH from the public internet.** There is no rate limiting, WAF or
  certificate authority integration.
- Default ports: HTTP 8080, SSH 2222. HTTPS is optional and self-signed.
- Everything runs from the app's private storage. See
  [Architecture](architecture.md#storage-and-data).

## Make an old phone a reliable host

1. Install, complete setup, set the HTTP port, start the server.
2. **Settings → Always-on → Resume after reboot** (on).
3. **Open Android app settings** and exempt PocketGit from battery
   optimisation. Some vendors also have a separate "autostart" switch.
4. Leave the phone on charger; keep it on the Wi-Fi you will serve from. A
   phone with a weak battery can power off unexpectedly even when plugged in.
5. Note the URL on the Server screen and verify it from a laptop once. Use a
   reserved DHCP lease (or a VPN such as Tailscale) so the address is stable.
6. Pair a second phone and check **Last sync OK** periodically. The only real
   protection against a dead phone is a second copy.

The foreground service is declared `specialUse` and has a persistent
notification; it does not use the time-limited Android 15 `dataSync` type. The
BootReceiver restarts it on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` when
Resume-after-reboot is enabled. Android's battery manager may still defer
networking during deep sleep; plugging in and charging plus the battery
exemption is the supported setup.

## Network and address

- The Server tab shows the chosen URL. The address chooser prefers Wi-Fi
  (`wlan`), then swlan/Ethernet/en, then Tailscale/tun, and deprioritises
  cellular and P2P links. `localIpAddress()` skips loopback/link-local.
- If you move networks, the URL can change. Re-check the Server tab; VPN
  addresses stay stable if you use Tailscale.
- Use **Show QR** in the Server tab to open the web GUI on another device.
  For git, copy the SSH address (shows the SSH port).
- Changing HTTP/SSH ports or HTTPS in phone Settings does **not** live-reload
  the server: stop and start it. Clients must then reconnect at the new port /
  scheme. The web admin shows these fields read-only by design.
- On an emulator, port 8080 is often already held. Set 18081 in Settings, then
  `adb forward tcp:28081 tcp:18081` on the host.
- A self-signed HTTPS certificate triggers browser warnings and may need git
  client trust settings. There is no automatic public CA issuance.

## Lifecycle and upgrades

- **Start server** launches the foreground service; **Stop server** stops
  HTTP, SSH and the sync timer. Data is not deleted by stopping.
- Killing the app task does not necessarily stop the foreground service.
  Use the Stop button when you intend to stop serving.
- After an app rebuild/reinstall, Android sends `MY_PACKAGE_REPLACED`; with
  Resume-after-reboot enabled the server restarts automatically (verified in
  the test pass). Installation preserves app data unless you uninstall.
- Room schema is v3 with automatic migration from v1/v2. Back up or pair a
  replica before a large upgrade anyway. Downgrading the app is not supported.
- Pre-v1.2 backup peers share a legacy global token. They still work after
  upgrade, but revoke and re-pair to get per-device revocable tokens.
- **Uninstall / Clear storage / factory reset deletes all hosted data.**
  There is no undo. Uninstall only after you have a healthy replica or ZIPs.

## Storage and capacity

Storage is app-private; the Storage tab shows totals and the largest repos:

| Data | Location |
|---|---|
| Bare repositories | `filesDir/repos/<owner>/<repo>.git` |
| Release assets | `filesDir/release-assets/<repoId>/<releaseId>/…` |
| Git LFS objects | `filesDir/lfs/<repoId>/<oid>` |
| Metadata | Room SQLite database in app files |

- Git LFS per-object limit is **100 MiB**. For larger artifacts use Releases
  (assets) or split the file. There is no total quota beyond the phone's disk.
- Deleting a repository removes its git directory, LFS rows/files and release
  asset directory. There is no trash/undelete.
- Use the Storage tab's **Open the web interface** link for repository actions.
  A ZIP download is a copy of one branch's files; it is not a complete backup.
- If the disk is full, start by checking the largest repo and LFS counts, then
  free space or pair the replica first.

## Monitoring and diagnosis

- **Server tab** — running state, role, URL, last sync (replica).
- **Server logs** — last 200 entries, newest first; errors highlighted. Look
  here after sync failures or port/startup problems.
- **Web Server admin → Recent logs** — same buffer, convenient from a desktop.
- **`GET /api/v1/health`** — unauthenticated; returns `ok`, version,
  `serverName`, `role`, ports, HTTPS flag. Use from a laptop to check reach.
- **Storage tab** — used bytes, free space, repo sizes.
- **Backup tab** — last sync OK/failed, last URL, device list.

## Routine checklist

- Weekly (or after a big push): open Backup and check **Last sync OK** is
  recent; do one **Sync now**.
- Monthly: check Storage free space; review Server logs for repeated errors;
  review backup devices and revoke any you no longer own.
- After moving networks: re-arm the host URL, verify a clone and re-pair if the
  replica's saved URL changed (the replica reports its URL again on each
  snapshot fetch).
- Before an app upgrade: make sure a replica is healthy; after it, re-check
  health and last sync.
- When retiring a phone: unpair/revoke the device and remove the app data.

## When something is wrong

See [Troubleshooting](troubleshooting.md) for symptom-first fixes and
[Security](security.md) for the trust model. The fastest safe rollback is to
stop the server, keep the phone as-is, and diagnose from logs; do not clear app
data while it is your only copy.

---

[← Documentation index](README.md)
