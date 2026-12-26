# Operations

This guide is for keeping PocketGit dependable, especially on an old phone
that is plugged in and left at home: power, network, storage, updates and
recovery.

## Supported setup

- Android 10 (API 29) or newer; PocketGit targets API 35.
- A trusted Wi-Fi network or private VPN (for example Tailscale). **Do not
  port-forward HTTP or SSH from the public internet.** There is no rate
  limiting, WAF or certificate authority integration.
- Default ports: HTTP 8080, SSH 2222. HTTPS is optional and self-signed.
- Everything runs from the app's private storage. See
  [Architecture](architecture.md#storage-and-data).

## Make an old phone a reliable host

1. Install, complete setup, set the HTTP port and start the server.
2. Turn on **Settings → Always-on → Resume after reboot**.
3. **Open Android app settings** and exempt PocketGit from battery
   optimisation. Some vendors also have a separate "autostart" switch.
4. Leave the phone on the charger, on the Wi-Fi you serve from. A phone with a
   weak battery can power off unexpectedly even when plugged in.
5. Note the address on the Server screen and verify it from a laptop once.
   Use a reserved DHCP lease, or a VPN such as Tailscale, so the address stays
   stable.
6. Pair a second phone and check **Last sync OK** periodically. The only real
   protection against a dead phone is a second copy.

The foreground service is declared `specialUse` with a persistent
notification; it does not use Android 15's time-limited `dataSync` type. With
Resume after reboot on, the service restarts after `BOOT_COMPLETED` and
`MY_PACKAGE_REPLACED`. Android's battery manager may still defer networking
during deep sleep: charging plus the battery exemption is the supported
setup.

## Network and address

- The Server screen shows the current address. The chooser prefers Wi-Fi
  (`wlan`), then `swlan`/Ethernet/`en`, then Tailscale/`tun`, and deprioritises
  cellular and peer-to-peer links.
- If you move networks, the address can change: re-check the Server screen.
  VPN addresses stay stable.
- **Show QR** opens the web UI on another device; copy the SSH address for
  git.
- Changing the HTTP or SSH port, or HTTPS, does not restart the server. Stop
  and start it; clients then reconnect at the new address. The web admin shows
  these fields read-only.
- Port 18080 is reserved: behind HTTPS the server engine itself listens there.
- On an emulator, port 8080 is often taken. Set 18081 in Settings, then run
  `adb forward tcp:28081 tcp:18081` on the host.
- With HTTPS on, the phone generates its own certificate when the server
  starts and reissues it, under the same root and key, when its addresses
  change. Browsers show a warning; accept it. Git verifies the certificate
  once it is given the phone's certificate chain (see
  [Git workflows](git-workflows.md#http-and-https)); a private VPN is the
  alternative whenever the traffic matters.

## Lifecycle and updates

- **Start server** launches the foreground service; **Stop server** stops
  HTTP, SSH and the sync timer. Stopping deletes nothing.
- Swiping the app away does not necessarily stop the foreground service. Use
  **Stop server** when you mean to stop serving.
- Installing an update keeps all data. With Resume after reboot on, the server
  comes back by itself after the update.
- **Uninstall, Clear storage and a factory reset delete every hosted byte.**
  There is no undo; do it only with a healthy replica or ZIP copies elsewhere.
- A downgrade is not supported. The database only migrates forward, and an
  older build forced onto the phone finds no migration path and discards the
  metadata database; the repository, LFS and asset files stay on disk.

## Storage and capacity

Storage is app-private; the Storage screen shows the totals and the largest
repositories.

| Data | Location |
|---|---|
| Bare repositories | `filesDir/repos/<owner>/<repo>.git` |
| Release assets | `filesDir/release-assets/<repoId>/<releaseId>/…` |
| Git LFS objects | `filesDir/lfs/<repoId>/<oid>` |
| Metadata | Room SQLite database in app files |

- Deleting a repository removes its git directory, its LFS rows and files and
  its release asset directory. There is no trash or undelete.
- Manage repositories in the web workspace; the Storage screen's **Open the
  web interface** button leads there. A repository ZIP is a copy of one
  branch's files, not a complete backup.
- If the disk is full, start with the largest repository and the LFS counts,
  then free space or pair a replica first.

## Limits

| What | Limit |
|---|---|
| One git push | 1 GiB |
| Archive upload | 256 MiB compressed, 1 GiB expanded |
| Release asset | 512 MiB |
| Git LFS object | 100 MiB |
| Browser session | 30 days |
| Invite code | single use, 7 days |
| Sync interval | 1–1440 minutes |
| Server logs | the last 200 entries, in memory |
| Activity feed | the latest 100 events |
| Webhook deliveries | 50 per hook |

There is no total quota beyond the phone's disk. Request bodies above their
limit are refused with 413; the [API reference](api.md#conventions) has the
exact behaviour.

## Monitoring and diagnosis

- **Server screen**: running state, role, address and, on a replica, the last
  sync.
- **Settings → Server logs**: the last 200 entries, newest first, with errors
  highlighted. Look here after a failed sync, port or startup problem.
- **Web Server admin → Recent logs**: the same buffer, convenient from a
  desktop.
- `GET /api/v1/health`: unauthenticated; returns `ok`, version, name, role,
  ports and the HTTPS flag. Use it from a laptop to check reachability.
- `adb logcat -s PocketGit AndroidRuntime`: the Android log, for problems
  that never reach the in-app log.
- **Storage screen**: used bytes, free space, repository sizes.
- **Backup screen**: last sync result and the device list.

## Routine checklist

- Weekly, or after a big push: check that **Last sync OK** is recent and run
  **Sync now** once.
- Monthly: check free space, scan the logs for repeated errors, and review
  the backup devices; revoke any you no longer own.
- After moving networks: check the address on the Server screen, verify a
  clone, and confirm the replica still reaches the primary. A replica reports
  its own address on every snapshot request.
- Before an update, make sure a replica is healthy; after it, check health and
  the last sync.
- When retiring a phone, revoke its device entry and wipe the app data.

## When something is wrong

See [Troubleshooting](troubleshooting.md) for fixes by symptom and
[Security model](security.md) for the trust model. The safest rollback is to
stop the server, leave the phone as it is and diagnose from the logs; do not
clear app data while it is the only copy.

---

[← Documentation index](README.md)
