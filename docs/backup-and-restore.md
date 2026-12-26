# Backup and restore

PocketGit backup is **live replication**, not an archive file. One or more
replica phones mirror a primary. You can see whether each replica is current,
revoke its access and — if the primary is gone — promote a replica by hand.

## The model

| Term | Meaning |
|---|---|
| **Primary** | The source of truth. Its repositories, database and LFS objects win. |
| **Replica** | A read-only mirror that pulls the primary's snapshot, git repositories and LFS objects. |
| **Backup device** | A named authorisation record on the primary, with its own token and URL. |
| **Promotion** | Making a replica the new primary. Manual, never automatic. |

There is no automatic failover and no conflict merge: never let two primaries
serve the same data. If the old primary is reachable during promotion it is
asked to demote itself (its role becomes REPLICA); if it is unreachable,
leave it off and repair it as a replica later.

## What is copied

- Bare git repositories: all branches, tags and refs.
- Users, invites, PAT records (hashes), SSH keys, repos, collaborators,
  issues, comments, labels, pull requests and releases with asset files,
  webhooks.
- Organizations, members, teams and team repository access.
- Stars, follows and the activity feed.
- Git LFS metadata and object bytes.

**Device-local, not copied:** server settings (ports, HTTPS, sync interval),
sessions, backup device rows and tokens, webhook delivery records and logs.
Sessions are cleared on import, so everyone signs in again after a replica
syncs.

The snapshot is JSON and its import runs in one database transaction. The
first sync copies every repository in full; later syncs fetch only what
changed and skip a repository that did not. Missing release assets and LFS
objects are filled in last. A sync that cannot download an LFS object fails
instead of leaving a pointer without its bytes: run **Sync now** and check
**Logs** until it succeeds.

## Pair a phone as a replica

On the **primary**:

1. Open **Backup → Generate pairing code**. This creates a new authorised
   device and shows a QR code, the URL and the token. The label starts as
   "Backup device N".
2. Treat all three as a secret: a valid token can read the whole snapshot,
   every LFS object and every private repository, read-only.
3. The web **Server admin → Backup devices** page can generate the URL and
   token as well. For a scannable QR code use the phone's Backup tab.

On the fresh **replica** phone:

1. Install PocketGit and complete first-run setup. The account is temporary:
   the primary's snapshot replaces it. Start its server.
2. Open **Backup → Pair with a primary phone**, scan the code with **Scan
   pairing QR code** or type the URL and token, then **Switch this phone to
   replica**. The phone fetches everything first.
3. Once the first sync has succeeded the role becomes REPLICA and **Last sync
   OK** appears. The Server and Storage screens should show the primary's
   repository count and data size, and the web UI shows the **Read-only
   replica** banner.

If the first sync fails, the phone stays PRIMARY with its own data and
reports **Pairing failed**. Nothing is half-paired: fix the address or token
and try again.

The QR payload is `{ "type": "pocketgit-pair", "url": "…", "token": "…", "pin": "…" }`;
`pin` is the SHA-256 of the primary's HTTPS public key and is absent when the
primary serves HTTP.
Unrelated QR codes are ignored and the scanner keeps looking. Camera
permission is requested on first use; use the manual fields if it is denied.

## Authorised devices and revocation

The primary's **Backup** tab lists every backup device with its label, last
known URL and last sync result. The web **Server admin → Backup devices**
page has the same list and revoke button.

- Generating a pairing code **adds a device**; it does not rotate other
  devices' tokens.
- **Revoke** deletes that device's token. Snapshot, LFS download and read-only
  git access stop immediately for that token. Other devices are unaffected.
- Tokens have **no expiry**. Revoke a phone you sold, lost or no longer use.
  "Never synced" or "Waiting for its first sync" means the token exists but
  no replica has used it yet.
- A replica's label comes from its Android model and its URL from what it
  reports on its first snapshot request. That URL is how the primary reaches
  it for a **sync now** request after every push.

## When sync runs

- **On a timer.** A replica checks every 30 seconds whether its sync interval
  has passed since the last sync; the interval is 5 minutes by default and is
  set under **Settings → Replica sync**.
- **After a push.** For each paired replica with a known URL the primary sends
  `POST /backup/v1/sync-request`, authenticated with that replica's own
  token.
- **On demand** with **Sync now**, and right after a successful pairing.

One sync goes through the snapshot, the repositories, the import, the missing
release assets, the missing LFS objects, and finally removes what the primary
has deleted. Errors go to **Logs** and to the last-sync flag.

## Promote / failover playbook

Use this when the primary phone is lost or cannot run:

1. Confirm that the replica's last sync is recent and its Storage shows what
   you expect.
2. On the replica, tap **Backup → Promote to primary** and confirm.
3. PocketGit asks the old primary to demote itself if it is reachable, then
   flips this phone to PRIMARY and forgets its primary URL and token.
4. On the new primary, review **Authorized backup devices** and generate fresh
   pairing codes for the other phones. Treat the old primary as gone until it
   is wiped or reinstalled and paired again as a replica.
5. Update bookmarks and remotes: the web address is the new phone's IP, while
   the repository paths stay the same.

Never keep two phones in PRIMARY role for the same data.

## Restore onto a new phone

- **The primary is alive:** install PocketGit, complete setup and pair the new
  phone from the primary. This creates a live replica; promote it later or
  keep it as the backup.
- **All old phones are gone:** the supported copies are live replicas and
  repository ZIP exports. A ZIP contains files only — no issues, accounts or
  history. Recover from a replica by promoting it; recover plain source by
  unzipping a ZIP into a repository.
- **Only a primary, no replica:** export each repository as a ZIP before
  uninstalling the app. Accounts, issues, pull requests, releases and LFS
  metadata are not included, so pair a replica *before* you need it.

## Verify the mirror

- The primary's **Backup → Authorized backup devices** shows **Last sync OK**
  with a recent time.
- The replica's **Storage** shows the same repository count and bytes.
- The replica's web UI shows the read-only banner; open a private repository
  and an organization repository to confirm access.
- Push a commit to the primary and confirm that it reaches the replica through
  the push-triggered sync, not only on the timer.

## Security notes

- A backup token reads the snapshot, which contains users, password hashes,
  PAT hashes, SSH public keys, issues and repository data. Treat the QR code
  and the token like a password.
- Sync over HTTPS pins the primary's public key. The pairing QR carries its
  SHA-256; a manual URL and token pairing trusts the key it sees on the first
  successful sync and refuses any other from then on. The primary reissues its
  certificate with the same key when its address changes, so a replica stays
  paired across network changes. If the primary gets a new key — after a
  reinstall or cleared storage — pair again. Over plain HTTP nothing is
  authenticated; use a private VPN for remote pairs.
- A paired device holds the full mirror, so protect it like the primary.
- Revocation is immediate at the primary, but it cannot erase bytes already
  copied.

## Troubleshooting

- **Pairing fails or the camera cannot scan:** use the manual URL and token;
  confirm both phones are on the same Wi-Fi or VPN and that the primary's
  address opens in the replica's browser. Emulators need port routing, so do
  not infer phone reachability from an emulator.
- **Last sync failed:** open **Logs** for the message. Confirm the token is
  still in the primary's device list, the primary is running and its address
  still matches.
- **"The primary's HTTPS key changed":** the primary has a new key, after a
  reinstall or cleared storage. Generate a new pairing code there and scan it.
- **Sessions are gone on the replica:** expected. A snapshot import clears
  sessions; sign in again.
- **Storage differs from the primary:** check the replica for a failed last
  sync; storage counts are not a security boundary.

---

[← Documentation index](README.md)
