# Security model

PocketGit is a self-hosted server for a **trusted LAN or a private VPN**. It is
deliberately not hardened for direct exposure to the internet. This page
describes what is protected, where credentials live and what is left out on
purpose.

## Threat model

**Protected against:** other people on the same network who have no
credentials; accidental cross-account access inside PocketGit; lost or retired
backup phones (revoke the device); stale browser sessions after a replica
imports a snapshot.

**Not meaningfully protected against:** an attacker with physical access to an
unlocked phone, a compromised Android OS or a malicious app with root; a weak
admin password; an active network attacker on an untrusted network (especially
over plain HTTP); denial of service; a compromised dependency.

**Out of scope by design:** internet-facing deployment, certificate authority
provisioning, SSO/OAuth, multi-factor authentication, fine-grained PAT scopes,
rate limiting, account lockout, e-mail verification or password reset.

## Credentials at a glance

| Credential | Used for | Server-side storage | Revocation |
|---|---|---|---|
| Password | Web login; HTTP Basic git; SSH | PBKDF2-HMAC-SHA256 + per-user salt | Disable the user (there is no password change or reset) |
| Browser session | Web GUI cookie `pocketgit_session` | SHA-256 hash in sessions table, 30-day TTL | Sign out; a snapshot import clears sessions; disabling the user invalidates access |
| Personal access token (PAT) | HTTP git password / API Bearer | Prefix shown, full token SHA-256 hashed | Delete in Account → Tokens; shown once |
| Invite code | Registration | SHA-256 hash, single use, 7-day TTL | Delete invite; invalid after use or expiry |
| SSH public key | SSH git | Stored public key + fingerprint | Delete in Account → SSH keys |
| Backup pairing token | Snapshot, LFS download, read-only git fetch | Per-device hash; the raw token stays on the primary, to notify that replica | Revoke that device in phone Backup / web Server admin — immediate |

- Tokens are **not scoped**; a PAT has the same rights as its user.
- Passwords are never stored in plaintext and password hashes are salted
  PBKDF2. A snapshot contains those hashes, so a weak password is still a risk
  after snapshot access.
- Registration is invite-only. Pairing tokens have **no expiry**; each device
  has its own, created by Generate pairing code. Deleting the backup peer row
  revokes it immediately.
- Session cookies are HttpOnly and SameSite=Lax, and carry `Secure` whenever
  HTTPS is enabled. Expired sessions are pruned at login.

## Authorization

- Global admins can do everything. Repository access is resolved from global
  admin → owner → organization role → team access → direct collaborator
  (highest wins). Repo roles: READ, WRITE, ADMIN. Issues can be opened with
  view access.
- A **replica** is read-only: REST mutations, git receive-pack, LFS upload and
  SSH push are rejected. `/health` reports the role and the web UI shows a
  banner.
- Public repositories are readable anonymously (web + git). Private ones need
  a valid user (or, for replica sync only, a backup token).
- `visibility` must be exactly `public` or `private`; an unknown value is
  rejected rather than mapped to a default.
- A backup token grants snapshot export (entire metadata), LFS object
  downloads and `git-upload-pack` for all repositories, including private. It
  cannot authenticate as a user, upload, or push.
- Disabling an account ends its sessions and tokens at once.

## Transport

- Default HTTP sends credentials and content in clear text. Use HTTPS in
  Settings (self-signed certificate) or, preferably, a private VPN (e.g.
  Tailscale).
- The phone serves a certificate issued by its own root, which no authority
  signed, so a browser warns. The certificate names the server (`PocketGit`),
  `localhost`, both loopback addresses and the phone's IPv4 addresses, so a
  client that is given the root can verify a connection by address. A new
  address reissues the certificate under the same root, so a client that
  saved the chain once keeps verifying.
- The replica sync channel accepts only the primary's HTTPS key. The pairing
  QR carries the SHA-256 of that public key and the replica pins it; a manual
  URL + token pairing learns the key on its first successful sync (trust on
  first use). The primary reissues its certificate with the same key when its
  addresses change or it nears expiry, so replicas stay paired. A different
  key later — the app was reinstalled or its storage cleared — ends the sync
  with a message asking to pair again, so the pairing token, which opens every
  private repository, is not shown to whoever else answers at that address.
- Request bodies are bounded: the git, blob, diff, upload and LFS limits are
  listed in the [API reference](api.md#conventions). A malformed request is
  answered 400 with a reason.
- SSH uses public-key or password auth on port 2222 by default. The host key
  is generated on the phone, and its SHA-256 fingerprint is shown in the
  phone's Settings → Network, on the web admin page and in
  `GET /api/v1/health`: compare it with the prompt on a first connection.
  SSH warns if the key ever changes.
- Webhooks are outbound HTTP(S) requests from the phone; configure only URLs
  you trust. HMAC uses the per-hook secret and `X-PocketGit-Signature`.
  Redirects are not followed. Every delivery is recorded — the status code,
  or the reason the receiver could not be reached — and the latest 50 per
  hook are listed in the repository settings and over the API.

## Data at rest and device loss

- All repo, LFS, release-asset and database files are in app-private storage;
  Android app backup is disabled (`android:allowBackup=false`). There is no
  app-level encryption beyond the OS and device lock.
- A paired replica stores the same user data (including password hashes). It
  is as sensitive as the primary. Revoking it prevents future fetches but
  cannot erase bytes already copied.
- Uninstall or clear data deletes the only on-phone copy. A lost phone means a
  replica or ZIP is your recovery; use a device lock and keep the OS updated.

## Hardening checklist

1. Use a long, unique admin password; keep it out of shell history.
2. Prefer PATs for git/API clients; revoke tokens you no longer use.
3. Use a private VPN, and never forward HTTP/SSH to the internet. HTTPS
   encrypts, but each client has to be given the phone's certificate chain
   once.
4. Review Authorized backup devices; revoke anything old or unknown. Treat a
   pairing QR as a password.
5. Disable accounts you no longer need; delete old invite codes.
6. Exempt the host from battery optimisation only if you need always-on; keep
   its OS and the app current.
7. Make a replica, verify Last sync OK, and export ZIPs for important repos.
8. Do not put secrets in public repositories; public means public to this host.

## Known limits

- No rate limiting, login throttling or account lockout.
- No MFA, no PAT scopes, no password change or reset.
- No CA-issued HTTPS. The sync channel pins the primary's key; it does not
  validate a chain.
- Logs are an in-memory ring of 200 entries, not a durable audit log.
- Webhook deliveries are not retried, and only the latest 50 per hook are
  kept.
- This list is intentionally explicit: plan your network accordingly.

For reporting a vulnerability, see [SECURITY.md](../SECURITY.md).

---

[← Documentation index](README.md)
