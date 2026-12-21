# Security policy

PocketGit is a personal, self-hosted server. It is designed for a trusted LAN
or a private VPN such as Tailscale — **not** for direct internet exposure.
Read the full [security model](docs/security.md) before exposing it beyond your
own devices.

## Reporting a vulnerability

Please report suspected vulnerabilities privately to the project maintainer
via the private channel through which you received the project. Do not open a
public issue with exploit details. Include:

- the affected version and deployment (phone model / Android version);
- a minimal reproduction and the impact;
- any relevant logs or configuration, with secrets removed.

There is no bug bounty programme and no guaranteed response window; this is a
small project. Good-faith research on your own devices is welcome.

## Scope

- The Android app, embedded Ktor server, sshd transport, git HTTP, Git LFS
  routes, backup protocol and bundled web SPA in this repository.
- Android OS security patches are out of scope.
- Reports about third-party libraries should be sent upstream as well; please
  still tell us if PocketGit is affected.

## Hardening checklist in brief

- Use HTTPS (the server has a self-signed certificate) or a private VPN.
- Use unique admin credentials; prefer personal access tokens over passwords.
- Revoke backup devices you no longer use. A backup token can read the whole
  snapshot and all LFS objects, so treat its QR code as a credential.
- Disable accounts you do not need and rotate tokens if a device is lost.
- Never forward PocketGit's HTTP/SSH port from the internet.
