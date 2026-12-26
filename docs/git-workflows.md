# Git workflows

PocketGit speaks smart HTTP and SSH. Use any git client and a URL from the
repository's **Clone** card.

## Remote URLs and credentials

```
HTTP   http://<phone-ip>:<http-port>/<owner>/<repo>.git
HTTPS  https://<phone-ip>:<http-port>/<owner>/<repo>.git
SSH    ssh://<user>@<phone-ip>:<ssh-port>/<owner>/<repo>.git
```

Ports are set on the phone: HTTP 8080 and SSH 2222 by default. HTTPS replaces
plain HTTP on the same port. `<owner>` is a username or an organization name;
both it and the repository name match regardless of case.

### HTTP and HTTPS

- Public repositories clone anonymously.
- For writes and private repositories use your **username and password**, or a
  **personal access token** as the password. Tokens are created at
  **Account → Personal access tokens** and shown once. They are not scoped: a
  token can do anything its account can.
- HTTP git accepts Basic auth and `Authorization: Bearer <PAT>`; the API
  accepts the Bearer form.
- Let git prompt for the credential or use a credential helper. A credential
  embedded in the URL ends up in shell history.
- HTTPS presents a certificate signed by the phone's own root. Browsers let
  you continue past the warning. Git refuses it until the root is trusted:
  save the chain once and pass it to git as the CA.

  ```sh
  openssl s_client -showcerts -connect <phone-ip>:8080 </dev/null 2>/dev/null \
    | awk '/BEGIN CERTIFICATE/, /END CERTIFICATE/' > pocketgit.pem
  git -c http.sslCAInfo=pocketgit.pem clone https://<phone-ip>:8080/<owner>/<repo>.git
  ```

  Save the whole chain, not just the first certificate: the server
  certificate is reissued whenever the phone's address changes, and the root
  in the file is what keeps validating it. Do this on a network you trust:
  nothing proves that the first chain you see is the phone's. For a one-off
  on a trusted network, `GIT_SSL_NO_VERIFY=true` skips verification for that
  command only. A private VPN is the alternative whenever the traffic matters.

- A backup **pairing token** is read-only. It works for `git fetch`, snapshot
  and LFS downloads, never for a push, and it is not a user credential.
- The default branch cannot be deleted: point HEAD at another branch first.
  Force-pushes and deleting other branches are allowed.
- A replica accepts no pushes and answers 403.

### SSH

1. On the laptop: `ssh-keygen -t ed25519 -C "laptop"`, or reuse a key.
2. On PocketGit: **Account → SSH keys**, add the `.pub` contents and a title.
3. Clone with the port: `ssh://admin@<phone-ip>:2222/admin/hello.git`. With a
   non-default key or port:
   `GIT_SSH_COMMAND='ssh -i ~/.ssh/pocketgit_ed25519 -p 2222' git clone …`.

The SSH server accepts a password or a registered public key and runs only
`git-upload-pack` and `git-receive-pack`; keys are matched by a stored
fingerprint. The host key is generated on the phone and kept in its private
storage: SSH clients trust it on first use and warn if it ever changes. Its
SHA-256 fingerprint is shown on the phone under **Settings → Network**, on
the web admin page and in `GET /api/v1/health`; compare it when SSH asks you
to confirm a new host.

## Everyday git flow

```sh
git clone http://<phone-ip>:8080/admin/hello.git
cd hello
git switch -c feature/readme
# ... edit files ...
git add .
git commit -m "Expand README"
git push -u origin feature/readme
```

Then open the repository in the web UI and choose **Pull requests → New pull
request**. A same-repo pull request merges one branch into another.

A **Fork** is a bare clone of the repository under your own account, and
forking twice changes nothing. From the fork page you can **Open a pull
request to upstream** and **Sync upstream** to fetch its branches.

- Branches are created by pushing them. The Branches tab lists branches and
  tags and can point a tag at any branch.
- The Files tab's **Upload archive** commits the contents of a `.zip`,
  `.tar.gz` or `.tgz` file to the default branch. Archive path traversal is
  rejected.
- **Download ZIP** exports the selected branch as plain files, without
  history; use `git clone` when you need the history.
- The Releases tab creates a release with a tag, Markdown notes and
  downloadable assets. API clients fetch assets through the endpoint in the
  [HTTP API](api.md).

## Limits

| What | Limit | Above it |
|---|---|---|
| One push | 1 GiB | 413; use Git LFS or several pushes |
| Git LFS object | 100 MiB | 413; use a release asset or split the file |
| Archive upload | 256 MiB compressed, 1 GiB expanded | 413 |
| Release asset | 512 MiB | 413 |
| File preview | 2 MiB | 413; fetch the file instead |
| One file's patch in a diff | 512 KiB | shown truncated |

## Git LFS

Git LFS uses the standard 2.x **basic transfer** over the **HTTP or HTTPS
remote**. LFS over an SSH remote is not implemented: use the HTTP(S) URL for
repositories with LFS. Ordinary git over SSH keeps working.

```sh
git lfs install
git lfs track "*.psd"
git add .gitattributes design.psd
git commit -m "Track design source"
git push origin main
```

- Objects are stored by SHA-256 with a **100 MiB per-object limit**.
- The repository's **Large files** tab lists the stored objects, their bytes
  and the limit, and restates the setup command.
- Batch requests use `application/vnd.git-lfs+json`. A missing object returns
  an object-level error, uploads are idempotent and a wrong content hash
  returns 422. Files cannot be locked: there is no `git lfs lock`.
- LFS objects are included in backup sync. Revoking a backup device's token
  also ends its LFS download access.
- `git lfs install` is needed once per machine. In a clone made without it,
  `git lfs pull` fetches the objects behind the pointer files.
- A repository ZIP contains pointer files only; the bytes live in the LFS
  store.

See [Testing](testing.md#5-git-lfs-real-client-check) for the real-client
commands.

## Webhooks

**Repository → Settings → Webhooks** registers a URL for `push` events, the
only event delivered. Each delivery POSTs JSON with `X-PocketGit-Event: push`;
when a secret is set, the body is signed with HMAC-SHA256 in
`X-PocketGit-Signature: sha256=<hex>`.

The server follows no redirects, keeps the latest 50 deliveries per hook
without retrying failures, and never lets a slow or failing receiver hold up a
push. Each delivery is recorded with its status code, or with the reason the
receiver could not be reached. **Deliveries** under a hook in the web UI
lists them, and `GET /api/v1/repos/{owner}/{repo}/webhooks/{id}/deliveries`
returns them.

## What is not a git workflow here

- No CI runner, package registry, submodule management UI or wiki: PocketGit
  is a compact self-hosted git host.
- No force-push button and no LFS locking. Everything JGit's `ReceivePack`
  accepts can be done from a git client.

---

[← Documentation index](README.md)
