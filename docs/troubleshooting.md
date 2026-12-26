# Troubleshooting

Start with the quick checks, then find the symptom below. Screens are named as
they appear on the phone; API paths are relative to `/api/v1` unless noted.

## Quick checks

1. On the phone's **Server** screen: does it say **RUNNING**, and does the
   address carry the port you set? Browser and git clients must be on the
   same Wi-Fi or VPN.
2. From a laptop: `curl -sS http://<phone-ip>:<http-port>/api/v1/health`. A
   JSON reply with `"ok":true` proves network and server.
3. On the phone, open **Settings → Server logs**: the newest error usually
   holds the real cause.
4. On a replica, check that **Backup** shows Last sync OK; press **Sync now**
   and read the logs again.
5. An Android emulator is a separate computer: forward its port with
   `adb forward tcp:28081 tcp:18081` and use `http://127.0.0.1:28081` on the
   laptop. Inside the emulator the app's own address may be
   `http://10.0.2.16:18081`.

```sh
# server logs over the API (session cookie)
curl -c /tmp/pg.cookie -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"..."}' \
  http://<phone-ip>:<port>/api/v1/auth/login
curl -b /tmp/pg.cookie http://<phone-ip>:<port>/api/v1/admin/logs

# Android host logs
adb logcat -s PocketGit AndroidRuntime
```

## Connection and server

| Symptom | Likely cause | Fix |
|---|---|---|
| Page never loads | Server stopped, wrong address or port, different network, AP isolation | Start the server; compare the address on the Server screen; use the same Wi-Fi or VPN; disable AP isolation |
| Works on the phone, not on the laptop | The laptop cannot route to the phone | Check the subnet or VPN; test `curl .../health` |
| Server does not start: address in use | HTTP or SSH port held by another app; emulators use 8080 | Settings → choose another port → Save network settings → Stop and Start; ports must differ and 18080 is reserved |
| Server shows STOPPED right after Start | The start failed, and it does not pretend to run | Server logs hold `Server start failed on port N: …` (address in use, unreadable certificate); fix and start again |
| A changed port or HTTPS does not apply | Listeners keep the old settings until a restart | Stop server, then Start server; reconnect at the new address |
| Browser warns about the certificate | HTTPS is on and the certificate is self-signed | Continue past the warning, or use a private VPN |
| Git refuses the HTTPS certificate | The client does not trust the phone's certificate | Save the chain and pass it with `http.sslCAInfo` ([Git workflows](git-workflows.md#http-and-https)); for a one-off on a trusted network: `GIT_SSL_NO_VERIFY=true` |
| Web loads but the API returns 401 | The browser session expired, for example after a replica imported a snapshot | Sign in again |
| Web admin has no network fields | By design: they belong to the phone | Change ports and HTTPS on the phone's Settings screen |
| An emulator cannot reach the server | Emulator NAT | Use `adb forward`; for two emulators follow the routing in [Testing](testing.md#6-two-emulator-pairing--sync-manual-procedure) |
| Many errors in the logs | Read the newest first | Include its text when reporting a problem |

## Pairing and sync

| Symptom | Likely cause | Fix |
|---|---|---|
| QR code is not read | Wrong QR code, camera permission denied, glare | Use the QR from **Backup → Generate pairing code**; grant camera permission; use the manual URL and token |
| "Invalid pairing details" | The URL must be `http(s)://host[:port]` and the token non-empty | Copy both exactly; trim spaces |
| Pairing failed, phone stayed primary | The first sync did not succeed | Check the address and token in the error text; the primary must be running and reachable; nothing is half-paired |
| Last sync fails with 401 | The device was revoked, or the primary no longer knows this token (it was promoted or reinstalled) | Generate a new pairing code on the primary and pair again |
| Replica remains empty | First sync still running, or wrong primary address | Wait; check the logs; press **Sync now**; compare the Storage numbers |
| Revoking one phone broke another | It should not: tokens are per device | Check that you revoked the right label; re-pair the affected phone if needed |
| A push does not reach the replica | The primary does not know the replica's address, or it changed | The replica reports its address on every snapshot request; press **Sync now**; see the [backup protocol](architecture.md#backup-protocol) |
| Everyone is signed out after a sync | Expected | Sessions are not copied; sign in again |
| Last sync failed after enabling HTTPS | The replica needs the new HTTPS address | Generate a new pairing code for the HTTPS address and pair again |
| "The primary's HTTPS key changed" | The primary has a new key, after a reinstall or cleared storage | Generate a new pairing code on the primary and scan it |
| A very large push fails with 413 | A push is limited to 1 GiB | Use Git LFS for large files or push in smaller batches |
| Deleting the default branch is rejected | By design, over HTTP and SSH | Point HEAD at another branch first (create one if needed) |
| Promotion left two primaries | Split-brain: two copies were active | Stop serving on one at once, pick the authoritative copy, demote or reinstall the other |
| Data needed after uninstalling | App-private storage was deleted | There is no in-app recovery; restore from a promoted replica or a ZIP |

## Git and HTTP auth

| Symptom | Likely cause | Fix |
|---|---|---|
| 401 on cloning a private repository | Missing or wrong password or token; token revoked | Use username and password, or a PAT as the password; check **Account → Tokens**. Only public repositories clone anonymously |
| 401 "Authentication required" on push | No credentials were sent | Sign in with a username and password or token; a pairing token cannot push |
| 403 on push | Read-only collaborator, or this host is a replica | Ask for a WRITE role, or push to the primary. A replica answers "This device is a replica and accepts no pushes" |
| 404 on clone | Missing `.git` suffix, or a wrong owner or repository name. Case does not matter | Copy the URL from the Clone card |
| Push rejected (non-fast-forward) | The remote has commits you do not have | `git pull --rebase`, then push; force-push only if you accept rewriting history |
| Token lost | Tokens are shown only once | Revoke the old token, create a new one and update the client |
| SSH permission denied | Key not added to the right user, wrong port or key | **Account → SSH keys**; `GIT_SSH_COMMAND='ssh -i <key> -p 2222'`; run `ssh -v` |
| 401 after revoking a backup device | Expected | Pair again with a new code |
| SSH asks to confirm a host key | First connection to this phone | Compare the fingerprint with **Settings → Network** on the phone or the web admin page, then accept. A changed fingerprint on a later connection means the app was reinstalled |

## Git LFS

| Symptom | Likely cause | Fix |
|---|---|---|
| `git lfs` not found | LFS client not installed | Install git-lfs and run `git lfs install` |
| LFS push over an SSH remote fails | LFS over SSH is not implemented | Use the HTTP(S) remote for that repository; ordinary git over SSH keeps working |
| LFS batch returns 401 | No credentials sent | Use an HTTP(S) remote with username and password or a PAT; a backup token can only download |
| "Object exceeds the 100 MB limit" | Per-object limit | Use a release asset or split the file |
| "LFS object hash mismatch" | Content did not match the declared SHA-256 | Run `git lfs push` again and check the working file; a corrupted upload is rejected |
| Large files remain pointer files after a clone | LFS is not installed in that clone or on that machine | `git lfs install`, then `git lfs pull` |
| Missing object (404) on LFS pull | A pointer references an object that was never uploaded | Push with LFS from the client that committed the pointer; the **Large files** tab shows the server's inventory |
| `git lfs lock` fails | File locking is not implemented | Coordinate by convention; this is not a lock server |
| LFS files in a repository ZIP are small | The ZIP contains pointer files only | Expected: the bytes live in the LFS store |

## Accounts and UI

| Symptom | Likely cause | Fix |
|---|---|---|
| Forgot the admin password | There is no password reset | Another copy (a replica) holds the same account; there is no built-in recovery |
| Registration is refused: invalid, used or expired code | Invite codes are single-use and valid for 7 days | Create a new code under **Server admin → Invite codes** or on the phone under **Access & invites** |
| Registration is refused: 403 | This host is a replica; its users are managed on the primary | Register on the primary |
| Username or password refused | Usernames are 1–32 letters, digits, `.`, `_` or `-`; passwords need 8 or more characters | Adjust and retry |
| Username or organization name taken | Usernames and organization names share one namespace | Choose another name |
| Account disabled | An admin disabled it | Ask the admin to enable it under Server admin → Users; disabling also ends its sessions and tokens |
| Writes on a replica return "read-only" | Replica mode | Promote the replica, or make the change on the primary |
| Repository shows "No commits yet" | Empty repository | Push a branch or upload an archive on the Files tab |
| A file cannot be previewed | It is above the 2 MiB preview limit | Fetch it with git |
| An upload fails with 413 | Archive or asset above its limit | See the limits in [Operations](operations.md#limits) |
| An address shows a not-found page | Typo in the URL | Use the sidebar or the repository's Clone card |

## Always-on and Android

| Symptom | Likely cause | Fix |
|---|---|---|
| Server stops after a while | Battery optimisation, Doze or an OEM killer | Keep the charger on, exempt the app from battery optimisation, enable Resume after reboot, keep Wi-Fi on |
| No server after a reboot | Resume after reboot is off, a battery restriction applies, or the phone was locked before boot | Turn the switch on, open the app once to confirm, check the notification and the logs |
| The service is gone after an app update | The package was replaced; auto-start brings it back when the switch is on | Check the Server screen; start it by hand if needed |
| Storage shows more or less than expected | Counts include git objects, LFS and release assets | Use the breakdown; a repository ZIP is not a backup of the server |
| Phone low on space | Large repositories, LFS objects or assets | Find the largest repository on the Storage screen and clean up in the web UI; pair or export first |
| App uninstalled and everything is gone | App-private storage was deleted | Restore from a promoted replica or a ZIP export; there is no in-app recovery |
| Foreground notification missing | Notification permission not granted (Android 13+) | Grant it in the notification settings; the service keeps running either way |

## Diagnostic reference

- `GET /api/v1/health`: public status — name, version, role, ports, HTTPS
  and the SSH host key fingerprint.
- `GET /api/v1/admin/logs`: admin session; the recent log buffer.
- `GET /api/v1/admin/server`: admin session; storage and port facts.
- `GET /backup/v1/status`: with a valid pairing token; the role.
- Phone **Settings → Server logs**: no login needed on the host phone.
- [Testing](testing.md) has the emulator harness for reproducing API, git,
  LFS and lifecycle issues.

---

[← Documentation index](README.md)
