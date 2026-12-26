# Backup and restore

PocketGit backup is **live replication**, not an archive file. A primary phone
is mirrored by one or more replica phones. You can see whether each replica is
current, revoke its access, and — if the primary is gone — promote a replica by
hand.

## The model

| Term | Meaning |
|---|---|
| **Primary** | The source of truth. Its repositories, database and LFS objects win. |
| **Replica** | A read-only mirror that pulls the primary's snapshot + git repos + LFS objects. |
| **Backup device** | A named authorisation record on the primary, with its own token and URL. |
| **Promotion** | Making a replica the new primary. Manual, never automatic. |

There is no automatic failover and no conflict merge: never have two primaries
serving the same network. If the old primary is reachable during promotion it
is asked to demote itself (role becomes REPLICA); if it is unreachable, leave it
off and repair it as a replica later.

## What is copied

A pull copies everything needed to serve the same data:

- bare git repositories (all branches, tags, refs);
- users, invites, PAT records (hashes), SSH keys, repos, collaborators,
  issues/comments/labels, PRs/comments, releases and asset files, webhooks;
- organizations, members, teams and team repository access;
- stars, follows and the activity feed;
- Git LFS metadata and object bytes.

**Device-local, not copied:** server settings (ports, HTTPS, sync interval),
sessions (cleared after import), backup device rows/tokens, webhook delivery
records and in-memory logs. Because browser sessions are cleared, everyone
must sign in again after a replica syncs.

The snapshot is JSON; the import runs in one Room transaction. Repos and LFS
objects are fetched before or after the import as appropriate, and missing
release assets or LFS objects are filled in. A missing LFS object currently
fails that sync instead of producing a pointer-only mirror. Use **Sync now**
and check **Logs** after a partial failure.

## Pair a phone as a replica

On the **primary**:

1. Open **Backup → Generate pairing code**. This creates a new authorised
   device and shows a QR, URL and token. The label starts as "Backup device N".
2. Leave the screen open (or use the URL+token fields manually) and treat the
   QR as a secret. A valid token can read the whole snapshot, all LFS objects
   and private repositories read-only.
3. Alternatively the web **Server admin → Backup devices** page can generate
   URL + token. For a scannable QR use the phone's Backup tab.

On the fresh **replica** phone:

1. Install PocketGit and finish first-run setup (the account is temporary —
   it will be replaced by the primary snapshot). Start its server.
2. Go to **Backup → Pair with a primary**, then **Scan pairing QR code** and
   scan the code, or type the URL and token. Tap the pairing button. The phone
   becomes REPLICA and starts syncing.
3. Wait for "Last sync OK". The Server tab / Storage screen should show the
   same repository count and data size. A **Read-only replica** banner appears
   in the web GUI for that host.

The QR payload is `{ "type": "pocketgit-pair", "url": "...", "token": "..." }`.
Unrelated QR codes are ignored; the scanner keeps looking. Camera permission is
requested on first use; use the manual fields if denied.

## Authorised devices and revocation

The primary's **Backup** tab lists every backup device with its label, last
known URL and last sync result. The web **Server admin → Backup devices**
page has the same list and revoke button.

- Generating a pairing code **adds a device**. It does not rotate other
  devices' tokens.
- **Revoke** deletes that device's token. Snapshot, LFS download and read-only
  git access stop immediately for that token. Other devices are unaffected.
- Tokens have **no expiry**. Revoke a phone you sold, lost, or no longer use.
  "Waiting for its first sync / Never synced" means the token exists but no
  replica has contacted the primary yet.
- The replica's device name comes from `X-PocketGit-Device` (the Android
  model) on its first snapshot request; its URL comes from
  `X-PocketGit-Replica-Url`. That URL is what lets the primary send a
  **sync now** request after every push.
- **Legacy upgrade note:** devices paired before v1.2 shared one global token.
  They keep working after the database migration, but cannot be revoked
  independently. Revoke the legacy device(s) and pair again to get per-device
  tokens.

## When sync runs

- After every push to a primary: for each paired replica with a known URL, the
  primary sends `POST /backup/v1/sync-request` using that device's token.
- On the replica's **Sync interval** timer (default every 5 minutes, Setting →
  Replica sync).
- When you press **Sync now** on the replica.
- A sync explicitly does: fetch snapshot JSON → fetch every repo over HTTP →
  import snapshot → fetch missing release assets → fetch missing LFS objects.
  Errors are written to the phone Logs and to the last-sync flag.

## Promote / failover playbook

Use this when the primary phone is lost or cannot run:

1. Confirm the replica's last sync is recent and its Storage matches what you
   expect.
2. On the replica: **Backup → Promote to primary**. Confirm the dialog.
3. PocketGit calls the old primary's `/backup/v1/demote` if reachable, then
   flips this phone to PRIMARY and clears the replica's primary URL/token.
4. Review **Authorized backup devices** on the new primary and generate fresh
   pairing codes for other phones. Treat the old primary as gone until you
   wipe/reinstall it and pair it again as a replica.
5. Update DNS/bookmarks: the web address is the new phone's IP; clients use the
   previous repository paths unchanged.

After promotion, the old primary is read-only replica and rejects writes.
Never keep two phones in PRIMARY role for the same data.

## Restore onto a new phone

- **Primary is alive:** install PocketGit, complete setup, pair the new phone
  from the primary (Backup → Generate pairing code → scan it on the new phone).
  This creates a live replica. You can promote it later, or keep it as the
  backup.
- **All old phones are gone:** there is no server-side backup-import screen.
  The supported copies are live replicas and repository ZIP exports. A ZIP
  contains files only (no issues, accounts or history). Recover from a replica
  by promoting it; recover plain source by unzipping a ZIP into a repository.
- **Only a primary with no replica:** export each repository ZIP before
  uninstalling the app, but remember accounts, issues, PRs, releases and LFS
  metadata are not included. Pair a replica *before* you need it.

## Verify the mirror (recommended after pairing)

- **Backup → Authorized backup devices** shows `Last sync OK` and a recent
  time on the primary.
- On the replica, **Storage** shows matching repository count/bytes.
- In the replica web UI the global read-only banner appears; open a private
  repo and the organisation repo (if any) to confirm access.
- Optional deeper checks: compare `GET /api/v1/repos` counts and try a
  `git clone` of a private repo using a normal account.
- Push a commit to the primary and confirm the replica receives it via the
  push-triggered sync (look at the replica's timeline; do not rely on timer).

## Security notes

- A backup token reads the snapshot, which contains users, password hashes,
  PAT hashes, SSH public keys, issues and repo data. It is a sensitive
  credential; treat the QR and token like a password.
- Sync over HTTPS pins the primary's certificate. The pairing QR carries its
  SHA-256; a manual URL + token pairing trusts the certificate it sees on the
  first successful sync and refuses any other from then on. If the primary's
  certificate is regenerated (new server name, expiry, reinstall), pair again.
  Over plain HTTP nothing is authenticated; use a private VPN for remote pairs.
- Any paired device should also be protected: it holds the full mirror.
- Revocation is immediate at the primary for snapshot/LFS/git tokens; the
  device may still hold old copy data, as with any backup.

## Troubleshooting

- **Pairing fails / no QR scan:** use manual URL+token; confirm both phones are
  on the same Wi-Fi/VPN and the primary URL works from the replica browser.
  Emulators need NAT routing/port-forward calibration — do not infer phone
  reachability from an emulator.
- **Last sync failed:** open **Logs** for the message; confirm the token is
  still in the primary's device list (not revoked), the primary is running and
  HTTPS certificate mode hasn't changed.
- **"The primary's HTTPS certificate changed":** the primary regenerated its
  certificate (server name changed, it expired, the app was reinstalled).
  Generate a new pairing code there and scan it.
- **Pairing failed:** the phone stays a primary with its own data. A phone
  only becomes a replica once the first sync has succeeded, so a wrong address
  or token leaves nothing half-paired; fix the details and try again.
- **Android 10–12 says `Snapshot request failed` after QR pairing:** fixed in
  current builds (API 33-only `java.io` calls and JGit 6); update and scan
  again. The primary showing the replica IP only proves the snapshot request
  reached it.
- **New phone shows old sessions missing:** expected; snapshot import clears
  sessions.
- **Storage differs:** check the replica for a failed last sync and local
  leftovers; storage counts are not a security boundary.

---

[← Documentation index](README.md)
