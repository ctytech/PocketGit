# Troubleshooting

Start with the quick checks, then find the symptom below. Screens are named as
they appear in the UI; API paths are relative to `/api/v1` unless noted.

## Quick checks

1. On the phone **Server** tab: is it **RUNNING** and does the URL match the
   hostname and port you typed? Browser and git clients must be on the same
   Wi-Fi or VPN.
2. From a laptop: `curl -sS http://<phone-ip>:<http-port>/api/v1/health`.
   A JSON reply with `{"ok":true,...}` proves network and server.
3. On the phone **Logs** tab: the last error usually includes the real cause.
4. For a replica: check **Backup** shows Last sync OK; use **Sync now**; then
   read Logs.
5. An Android emulator is a separate computer: forward the port from the host
   with `adb forward tcp:28081 tcp:18081` and use
   `http://127.0.0.1:28081` from the laptop. The phone's own URL can be
   `http://10.0.2.16:18081` inside the emulator.

```sh
# fetch server logs (session cookie)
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
| Page never loads | Server stopped, wrong IP/port, different network, VPN, AP isolation | Start server; compare Server URL; use same Wi-Fi/VPN or Tailscale; disable AP isolation |
| Works on phone, not on laptop | Laptop can't route to phone's Wi-Fi; firewall | Check subnet/VPN; use `Show QR`; test `curl .../health` |
| Server won't start / address in use | HTTP or SSH port held by another app; emulator uses 8080 | Settings → choose another port → save → Server → start; ports must differ; 18080 is reserved |
| Server shows STOPPED right after Start | The start failed; the notification is removed rather than claiming "running" | Read Logs for `Server start failed on port N: …` (address in use, unreadable certificate); fix and start again |
| Changed port doesn't apply | Listener is still on old port until restart | Server → Stop server → Start server; reconnect using new port |
| Changed HTTPS doesn't apply / browser warning | Requires restart; self-signed certificate | Stop/start; accept browser warning or use private VPN; git may need trust setting |
| Web loads but API returns 401 | Browser session expired after replica import (by design) | Log in again; sessions are device-local and replaced on snapshot import |
| HTTPS git reports certificate failure | Self-signed cert not trusted | Trust the phone certificate or use local-test `GIT_SSL_NO_VERIFY=true` only; prefer VPN |
| Web admin has no network fields | Deliberate (device-local settings) | Change ports/HTTPS on the phone Settings screen |
| Emulator can't reach URL | Emulator NAT isolates the primary and replica; 8080 often occupied | Use adb forward for host access; for two emulators use the test-harness DNAT described in Testing |
| Lots of errors in Logs | Inspect the newest ERROR first; include its text in reports | Server startup/sync errors log message details |

## Pairing and sync

| Symptom | Likely cause | Fix |
|---|---|---|
| QR code not read | Wrong QR, camera permission denied, glare | Use QR from **Backup → Generate pairing code**; grant camera permission; use manual URL + token |
| Unrelated QR freezes scanner | Fixed in current build | Update; scanner ignores non-PocketGit payloads and keeps scanning |
| Pair says invalid pairing details | URL must be http(s)://host[:port], token non-blank | Copy the URL and token exactly; trim spaces |
| Pairing fails but URL opens | Host not reachable from replica; wrong IP | Put both phones on same Wi-Fi/VPN; test the URL in the replica browser |
| Last sync fails / snapshot 401 | Device was revoked, or the primary re-paired another device | Check Authorized backup devices; generate a new code and re-pair |
| Android 10–12: primary shows the replica IP, but sync says `Snapshot request failed` | Old build used API 33-only `java.io` methods and JGit 6 (Java 11 APIs) | Update to the current build; `./gradlew :app:lintDebug` checks the minSdk 29 API surface |
| First start after enabling HTTPS stays STOPPED | Old build skipped replacing Android's limited `BC` provider, so certificate generation failed with `X.509 not found`; starting HTTP first ran the SSH startup fix | Update to the current build; server Logs now reports `Server start failed: …` |
| Replica remains empty/waiting | First sync still running, or wrong primary URL | Wait; check Logs; `Sync now`; compare Storage numbers |
| Revoking one phone broke another? | It should not; tokens are per-device | Check you revoked the right label; re-pair the affected phone if needed |
| Push doesn't notify replica | Replica never sent its URL because its snapshot request failed, or URL changed | Confirm a snapshot fetch happened; check Backup last URL; press Sync now; see Architecture |
| After sync all users are logged out | Expected | Sessions are not copied; log in again |
| Last sync failed after enabling HTTPS | Replica must reach https URL | Ensure HTTPS server is running; re-generate pairing code for new https URL; check logs |
| Sync says the primary's HTTPS certificate changed | The primary regenerated its certificate (server name, expiry, reinstall); the replica refuses to send its token to a stranger | Generate a new pairing code on the primary and scan it |
| Pairing failed, phone stayed primary | Expected: the role changes only after a successful first sync | Check URL and token in the error text; the primary must be running and reachable |
| Browser rejects the self-signed certificate without a "proceed" link | Old build issued a certificate without subjectAltName | Update; the certificate is reissued at next start. Browsers and git clients that trusted the old one must trust the new one; existing replicas are unaffected (they had nothing pinned) |
| Push of a very large repository fails with 413 | A single push is limited to 1 GiB | Use Git LFS for large files or push in smaller batches |
| Deleting the default branch is rejected | By design, over HTTP and SSH | Point HEAD at another branch first (create it if needed) |
| Legacy phone lost and you had two old pairs | Pre-v1.2 peers shared one global token | Revoke the legacy rows on the primary and create fresh per-device codes |
| Promotion made both phones primary | Split-brain: two copies were active | Stop serving on one immediately; pick the authoritative copy; demote/reinstall the other; plan one primary |
| I need the old data back after uninstall | App-private storage was deleted | There is no in-app recovery without a replica or ZIP backup; restore from promoted replica if you have one |

## Git and HTTP auth

| Symptom | Likely cause | Fix |
|---|---|---|
| 401 on clone private repo | Missing/wrong password or token; token revoked | Use username + password or PAT as password; check Account → Tokens; public repos only allow anonymous |
| 403 / Authentication required on push | Read-only collaborator, replica device, or wrong account | Ask for Write role or use the primary; replica is read-only |
| 404 on clone URL | Missing `.git` suffix, wrong owner/repo case | Use the exact Clone card URL including `.git` |
| Push rejected (non-fast-forward) | Remote has commits you don't have | `git pull --rebase` then push; force-push only if you accept rewriting history |
| Token lost | Tokens are shown only once | Revoke the old token and create a new one; update the client |
| SSH permission denied | Key not added to the right user, wrong port/key | Account → SSH keys; `GIT_SSH_COMMAND='ssh -i <key> -p 2222'`; run `ssh -v` |
| SSH user missing / access denied | Username typo, disabled account, key not matched | Check Account/user state and fingerprint; use `ssh://user@host:port/...` |
| 401 after revoking backup device | Expected | Pair again with a new code |

## Git LFS

| Symptom | Likely cause | Fix |
|---|---|---|
| `git lfs` not found | LFS client not installed | Install git-lfs (3.8.1 tested), run `git lfs install` |
| LFS push over SSH fails / no auth | LFS over SSH is not implemented | Use the HTTP(S) clone URL for that repo; git over SSH still works for normal objects |
| LFS batch 401 | No credentials sent | Use HTTP(S) remote with user+password/PAT; backup token can download only |
| "Object exceeds the 100 MB limit" | Per-object limit | Use a release asset or split the file |
| "LFS object hash mismatch" | Content didn't match declared SHA-256 | Re-run `git lfs push`; verify the working file; corrupted uploads are rejected |
| Large files remain pointer files after clone | LFS filters not installed in that clone/machine | `git lfs install` then `git lfs pull` |
| Missing object (404) on LFS pull | Pointer references object never uploaded | Push with LFS from the client that committed the pointer; use Large files tab to see server inventory |
| `git lfs lock` fails | File locking not implemented | Coordinate by convention; it is not a git LFS lock server |
| LFS duplicated in repo ZIP? | ZIP contains pointer files only | Expected: bytes are in LFS store, not the zip |

## Accounts and UI

| Symptom | Likely cause | Fix |
|---|---|---|
| Forgot admin password | PocketGit has no password-reset flow | Use a replica as a copy; there is no built-in recovery of the admin account |
| Invite code invalid/used/expired | Single-use, 7-day expiry | Create a new code in Server admin → Invite codes or phone Access |
| Username/organization name conflict | Same namespace | Choose a unique name; org names and usernames share the namespace |
| Account disabled | Admin disabled it | Ask the admin to re-enable on Server admin → Users; disable revokes active sessions |
| Buttons on replica return "read-only" | Replica mode | Promote the replica to primary or do it on the primary |
| Repository shows "No commits yet" | Empty repo | Push a branch or upload an archive in Files |
| Search repo shows wrong counts | Lists are snapshot at load time; tab change refreshes | Refresh the page/switch tabs; parallel API state is not realtime |
| Password fields look cleared in uiautomator | Compose masks password values in accessibility dumps | This is normal; type the field and continue |

## Always-on and Android

| Symptom | Likely cause | Fix |
|---|---|---|
| Server stops after a while | Battery optimisation / Doze / OEM killer | Charger on; exempt app from battery optimisation; enable Resume after reboot; keep Wi-Fi |
| After reboot no server | Resume-after-reboot off, battery restriction, or phone locked boot | Turn switch on; open app once to confirm; check notification; review Logs |
| App update dropped the service | Package replaced; auto-start restarts it if switch is on | Check Server status; start manually if needed |
| Storage shows less/more than expected | Counts include git objects, LFS and release assets | Use the breakdown; repository ZIP is not a backup of the server |
| Phone low on space | Large repos/LFS/assets | Storage tab → find largest repo → delete/clean via web; pair/export first |
| App uninstalled and all repos gone | App-private storage deletion | Restore from promoted replica or a ZIP export; no in-app recovery exists |
| Foreground notification missing | Android notification permission not granted (Android 13+) | Check notification settings; service can still be foreground, but grant it for visibility |

## Diagnostic reference

- `GET /api/v1/health` — public status (name, version, role, ports, TLS).
- `GET /api/v1/admin/logs` — admin session, recent logs.
- `GET /api/v1/admin/server` — admin session, storage + port facts.
- `GET /backup/v1/status` — with a valid pairing/primary token, returns role.
- Phone **Logs** tab — no login needed on the host phone.
- The [Testing](testing.md) guide has the exact emulator harness and test
  environment for reproducing API/LFS/lifecycle issues.

---

[← Documentation index](README.md)
