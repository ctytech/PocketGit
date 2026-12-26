#!/usr/bin/env python3
"""PocketGit API + git end-to-end tests (single primary).

Run against a running PocketGit server, normally through adb forward:
    adb forward tcp:28081 tcp:18081
    POCKETGIT_BASE=http://127.0.0.1:28081 python3 scripts/e2e_api.py

Environment:
  POCKETGIT_BASE       base URL (default http://127.0.0.1:28081)
  POCKETGIT_ADMIN      admin username (default admin)
  POCKETGIT_PASSWORD   admin password (default password123)
  POCKETGIT_EMU_HOST   host alias as seen from the Android app (default 10.0.2.2)

The script is additive: every object name gets a unique suffix so it can be
re-run against the same server. It exits non-zero on the first failure.
"""
import hashlib
import base64
import hmac
import io
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, urlunsplit

import requests

BASE = os.environ.get("POCKETGIT_BASE", "http://127.0.0.1:28081").rstrip("/")
API = BASE + "/api/v1"
ADMIN = os.environ.get("POCKETGIT_ADMIN", "admin")
ADMIN_PASSWORD = os.environ.get("POCKETGIT_PASSWORD", "password123")
EMU_HOST = os.environ.get("POCKETGIT_EMU_HOST", "10.0.2.2")
STAMP = os.environ.get("POCKETGIT_SUFFIX", str(int(time.time()))[-6:])
TMP = tempfile.mkdtemp(prefix="pocketgit-e2e-")

PASSED = 0


def check(condition, label):
    global PASSED
    if not condition:
        raise AssertionError("FAIL: " + label)
    PASSED += 1
    print("PASS", label)


def git(args, cwd=None, check_rc=True):
    env = dict(os.environ)
    env["GIT_TERMINAL_PROMPT"] = "0"
    env["GIT_CONFIG_NOSYSTEM"] = "1"
    env["GIT_CONFIG_GLOBAL"] = os.devnull
    p = subprocess.run(["git", "-c", "credential.helper=", *args], cwd=cwd, env=env,
                       capture_output=True, text=True, timeout=120)
    if check_rc and p.returncode != 0:
        raise AssertionError("git failed: %s\n%s\n%s" % (" ".join(args), p.stdout, p.stderr))
    return p


def commit_all(wt, filename, text, message):
    path = os.path.join(wt, filename)
    os.makedirs(os.path.dirname(path) or wt, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    git(["-C", wt, "add", "."])
    git(["-C", wt, "-c", "user.name=E2E", "-c", "user.email=e2e@example.com",
         "commit", "-q", "-m", message])


def with_creds(owner, repo, user, password):
    u = urlsplit(BASE)
    host = u.hostname or "127.0.0.1"
    port = (":" + str(u.port)) if u.port else ""
    return "%s://%s:%s@%s%s/%s/%s.git" % (u.scheme, user, password, host, port, owner, repo)


def plain_url(owner, repo):
    return "%s/%s/%s.git" % (BASE, owner, repo)


class Client:
    def __init__(self):
        self.s = requests.Session()

    def req(self, method, path, *, json_body=None, data=None, headers=None, files=None, expect=(200,)):
        url = (BASE + path) if path.startswith("/backup/") else (API + path)
        r = self.s.request(method, url, json=json_body, data=data, headers=headers,
                           files=files, timeout=60)
        if expect is not None and r.status_code not in expect:
            raise AssertionError("%s %s -> %s: %s" % (method, path, r.status_code, r.text[:500]))
        return r

    def json(self, method, path, json_body=None, expect=(200,)):
        return self.req(method, path, json_body=json_body, expect=expect).json()


def login(client, username, password):
    r = client.req("POST", "/auth/login", json_body={"username": username, "password": password}, expect=(200,))
    return r.json()


def make_zip():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("from-upload.txt", "uploaded via web archive\n")
        z.writestr("nested/inner.txt", "nested upload\n")
    return buf.getvalue()


# ------------------------------------------------------------------ main
print("== PocketGit API E2E", BASE, "suffix", STAMP)
anon = Client()
admin = Client()
bob = Client()

health = anon.req("GET", "/health").json()
check(health.get("ok") is True and health.get("role") in ("PRIMARY", "REPLICA"), "health endpoint includes site role")
check(health.get("sshPort") is not None and "serverName" in health, "health exposes connection basics")

# --- auth: login / me / invite / register --------------------------------
me = login(admin, ADMIN, ADMIN_PASSWORD)
check(me["username"] == ADMIN and me["role"] == "ADMIN", "admin login")
check(admin.req("GET", "/auth/me").json()["username"] == ADMIN, "auth/me")
check(anon.req("GET", "/auth/me", expect=(401,)).status_code == 401, "auth/me rejects anonymous")
check(anon.req("POST", "/auth/login", json_body={"username": ADMIN, "password": "wrong-password"},
               expect=(401,)).status_code == 401, "login rejects wrong password")

inv = admin.req("POST", "/admin/invites", json_body={}, expect=(201,)).json()
BOB = "bob" + STAMP
r = anon.req("POST", "/auth/register",
             json_body={"inviteCode": inv["code"], "username": BOB, "password": "bobpassword123"},
             expect=(201,))
bob_me = r.json()
check(bob_me["username"] == BOB and bob_me["role"] == "USER", "invite registration")
check(anon.req("POST", "/auth/register",
               json_body={"inviteCode": inv["code"], "username": BOB + "x", "password": "bobpassword123"},
               expect=(400,)).status_code == 400, "reused invite rejected")
login(bob, BOB, "bobpassword123")
check(bob.req("GET", "/auth/me").json()["username"] == BOB, "bob login")

# --- repos: create, visibility, validation -------------------------------
pub = "pub" + STAMP
priv = "priv" + STAMP
empty = "empty" + STAMP
r = admin.req("POST", "/repos", json_body={"name": pub, "description": "public e2e", "visibility": "public",
                                          "initializeReadme": True}, expect=(201,))
pub_repo = r.json()
r = admin.req("POST", "/repos", json_body={"name": priv, "description": "private e2e", "visibility": "private",
                                          "initializeReadme": True}, expect=(201,))
priv_repo = r.json()
r = admin.req("POST", "/repos", json_body={"name": empty, "description": "empty e2e", "visibility": "public",
                                          "initializeReadme": False}, expect=(201,))
empty_repo = r.json()
check(admin.req("POST", "/repos", json_body={"name": pub, "visibility": "public"}, expect=(409,)).status_code == 409,
      "duplicate repo rejected")
check(admin.req("POST", "/repos", json_body={"name": "bad name!", "visibility": "public"},
                expect=(400,)).status_code == 400, "invalid repo name rejected")

vis_anon = {x["name"] for x in anon.req("GET", "/repos").json()}
vis_bob = {x["name"] for x in bob.req("GET", "/repos").json()}
check(pub in vis_anon and priv not in vis_anon, "anonymous sees only public repos")
check(pub in vis_bob and priv not in vis_bob, "bob cannot see private repo in list")
check(anon.req("GET", "/repos/%s/%s" % (ADMIN, priv), expect=(403,)).status_code == 403,
      "private repo metadata denied to anonymous")

# --- empty repo behaviour ------------------------------------------------
tree = admin.req("GET", "/repos/%s/%s/tree?ref=main" % (ADMIN, empty), expect=(404,))
check(tree.status_code == 404, "empty repo tree returns 404 (no commits yet)")
check(admin.req("GET", "/repos/%s/%s/branches" % (ADMIN, empty)).json() == [], "empty repo has no branches")

# --- git HTTP: public clone/push, private clone auth ---------------------
wt = os.path.join(TMP, "pub")
git(["clone", "-q", with_creds(ADMIN, pub, ADMIN, ADMIN_PASSWORD), wt])
check(os.path.exists(os.path.join(wt, "README.md")), "git clone public via HTTP")
commit_all(wt, "hello.txt", "hello from http e2e\n", "add hello")
git(["-C", wt, "push", "-q", "origin", "main"])
git(["-C", wt, "checkout", "-q", "-b", "feature"])
commit_all(wt, "feature.txt", "feature work\n", "add feature file")
git(["-C", wt, "push", "-q", "-u", "origin", "feature"])
git(["-C", wt, "checkout", "-q", "main"])
branches = [b["name"] for b in admin.req("GET", "/repos/%s/%s/branches" % (ADMIN, pub)).json()]
check("main" in branches and "feature" in branches, "git push creates branches")

p = git(["clone", "-q", plain_url(ADMIN, priv), os.path.join(TMP, "priv-anon")], check_rc=False)
check(p.returncode != 0, "anonymous clone of private repo rejected")
p = git(["clone", "-q", with_creds(ADMIN, priv, ADMIN, ADMIN_PASSWORD), os.path.join(TMP, "priv-admin")])
check(p.returncode == 0, "admin can clone private repo with password")
p = git(["clone", "-q", with_creds(ADMIN, priv, BOB, "bobpassword123"), os.path.join(TMP, "priv-bob")], check_rc=False)
check(p.returncode != 0, "bob clone of private repo rejected before collaborator grant")

# --- collaborators (read then write) -------------------------------------
admin.req("PUT", "/repos/%s/%s/collaborators/%s" % (ADMIN, priv, BOB), json_body={"role": "read"})
check(bob.req("GET", "/repos/%s/%s" % (ADMIN, priv)).status_code == 200, "read collaborator can view private repo")
git(["clone", "-q", with_creds(ADMIN, priv, BOB, "bobpassword123"), os.path.join(TMP, "priv-bob2")])
check(True, "read collaborator can clone private repo")
wtb = os.path.join(TMP, "priv-bob2")
commit_all(wtb, "bob.txt", "bob change\n", "bob change")
p = git(["-C", wtb, "push", "-q", "origin", "main"], check_rc=False)
check(p.returncode != 0, "read collaborator cannot push")
admin.req("PUT", "/repos/%s/%s/collaborators/%s" % (ADMIN, priv, BOB), json_body={"role": "write"})
p = git(["-C", wtb, "push", "-q", "origin", "main"])
check(p.returncode == 0, "write collaborator can push")
check(any(b["name"] == "main" for b in admin.req("GET", "/repos/%s/%s/branches" % (ADMIN, priv)).json()),
      "pushed collaborator branch visible")

# --- issues, comments, labels -------------------------------------------
issue = admin.req("POST", "/repos/%s/%s/issues" % (ADMIN, pub),
                  json_body={"title": "Bug one", "body": "broken"}, expect=(201,)).json()
check(issue["number"] == 1, "issue created")
admin.req("POST", "/repos/%s/%s/issues/%d/comments" % (ADMIN, pub, issue["number"]),
          json_body={"body": "a comment"}, expect=(201,))
check(len(admin.req("GET", "/repos/%s/%s/issues/%d/comments" % (ADMIN, pub, issue["number"])).json()) == 1,
      "issue comment listed")
admin.req("POST", "/repos/%s/%s/labels" % (ADMIN, pub),
          json_body={"name": "bug", "color": "#ff0000"}, expect=(201,))
admin.req("PUT", "/repos/%s/%s/issues/%d/labels" % (ADMIN, pub, issue["number"]),
          json_body={"labels": ["bug"]}, expect=(204,))
check(admin.req("GET", "/repos/%s/%s/issues/%d/labels" % (ADMIN, pub, issue["number"])).json() == ["bug"],
      "issue label set")
admin.req("PATCH", "/repos/%s/%s/issues/%d" % (ADMIN, pub, issue["number"]),
          json_body={"state": "closed", "title": "Bug one (fixed)"}, expect=(204,))
closed = admin.req("GET", "/repos/%s/%s/issues?state=closed" % (ADMIN, pub)).json()
check(len(closed) == 1 and closed[0]["title"] == "Bug one (fixed)", "issue state/title updated")

# --- same-repo pull request, diff, merge ---------------------------------
pr = admin.req("POST", "/repos/%s/%s/pulls" % (ADMIN, pub),
               json_body={"title": "Feature PR", "body": "please merge", "headBranch": "feature",
                          "baseBranch": "main"}, expect=(201,)).json()
check(pr["number"] == 1, "same-repo PR created")
diffs = admin.req("GET", "/repos/%s/%s/pulls/%d/diff" % (ADMIN, pub, pr["number"])).json()
check(any(d["path"] == "feature.txt" for d in diffs), "PR diff includes feature.txt")
admin.req("POST", "/repos/%s/%s/pulls/%d/comments" % (ADMIN, pub, pr["number"]),
          json_body={"body": "looks good"}, expect=(201,))
merged = admin.req("POST", "/repos/%s/%s/pulls/%d/merge" % (ADMIN, pub, pr["number"]),
                   json_body={}, expect=(200,)).json()
check(merged.get("merged") is True, "PR merged")
check(admin.req("GET", "/repos/%s/%s/blob?ref=main&path=feature.txt" % (ADMIN, pub)).status_code == 200,
      "merged PR content exists on main")
check(admin.req("POST", "/repos/%s/%s/pulls/%d/merge" % (ADMIN, pub, pr["number"]),
                json_body={}, expect=(409,)).status_code == 409, "merged PR cannot be merged twice")

# --- tags, releases, assets ----------------------------------------------
admin.req("POST", "/repos/%s/%s/tags" % (ADMIN, pub), json_body={"name": "v1.0.0", "ref": "main"}, expect=(201,))
tags = admin.req("GET", "/repos/%s/%s/tags" % (ADMIN, pub)).json()
check(any(t["name"] == "v1.0.0" for t in tags), "tag created")
rel = admin.req("POST", "/repos/%s/%s/releases" % (ADMIN, pub),
                json_body={"tag": "v1.0.0", "name": "Version 1.0.0", "body": "first"}, expect=(201,)).json()
check(rel["tag"] == "v1.0.0", "release created")
r = admin.req("POST", "/repos/%s/%s/releases/v1.0.0/assets" % (ADMIN, pub),
              files={"file": ("notes.txt", b"asset bytes")}, expect=(201,))
asset = r.json()
check(asset["filename"] == "notes.txt", "release asset uploaded")
detail = admin.req("GET", "/repos/%s/%s/releases/v1.0.0" % (ADMIN, pub)).json()
check(len(detail["assets"]) == 1, "release detail lists asset")
dl = admin.req("GET", "/repos/%s/%s/releases/v1.0.0/assets/%d/download" % (ADMIN, pub, asset["id"]))
check(dl.content == b"asset bytes", "release asset download content")
# Path traversal through a multipart filename must be sanitised.
r = admin.req("POST", "/repos/%s/%s/releases/v1.0.0/assets" % (ADMIN, pub),
              files={"file": ("../../../../evil.txt", b"evil")}, expect=(201,))
check(r.json()["filename"] == "evil.txt", "multipart filename path traversal sanitised")

# --- archive upload ------------------------------------------------------
r = admin.req("POST", "/repos/%s/%s/upload" % (ADMIN, pub),
              files={"file": ("upload.zip", make_zip())}, expect=(201,))
check("sha" in r.json(), "zip archive uploaded")
check(admin.req("GET", "/repos/%s/%s/blob?ref=main&path=from-upload.txt" % (ADMIN, pub)).status_code == 200,
      "uploaded archive file visible on main")

# --- repo ZIP export -------------------------------------------------------
r = admin.req("GET", "/repos/%s/%s/archive?ref=main" % (ADMIN, pub))
check(r.headers.get("content-type", "").startswith("application/zip"), "repo archive is a zip")
with zipfile.ZipFile(io.BytesIO(r.content)) as zf:
    check("README.md" in zf.namelist() and "from-upload.txt" in zf.namelist(), "repo archive contains tree files")

# --- Git LFS batch protocol -------------------------------------------------
lfs_bytes = b"PocketGit LFS e2e object\n" + STAMP.encode()
lfs_oid = hashlib.sha256(lfs_bytes).hexdigest()
lfs_base = "%s/%s/%s.git/info/lfs" % (BASE, ADMIN, priv)
lfs_headers = {"Accept": "application/vnd.git-lfs+json", "Content-Type": "application/vnd.git-lfs+json"}
lfs_noauth = requests.post(lfs_base + "/objects/batch", headers=lfs_headers,
                           json={"operation": "upload", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]})
check(lfs_noauth.status_code == 401 and "LFS-Authenticate" in lfs_noauth.headers,
      "LFS batch requires authentication")
lfs_batch = requests.post(lfs_base + "/objects/batch", headers=lfs_headers, auth=(ADMIN, ADMIN_PASSWORD),
                          json={"operation": "upload", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]}).json()
lfs_action = lfs_batch["objects"][0].get("actions", {}).get("upload", {})
check(lfs_action.get("href"), "LFS upload action returned")
up = requests.put(lfs_action["href"], data=lfs_bytes, auth=(ADMIN, ADMIN_PASSWORD))
check(up.status_code == 200, "LFS object uploaded")
again = requests.post(lfs_base + "/objects/batch", headers=lfs_headers, auth=(ADMIN, ADMIN_PASSWORD),
                      json={"operation": "upload", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]}).json()
check("actions" not in again["objects"][0], "LFS upload is idempotent for an existing object")
download = requests.post(lfs_base + "/objects/batch", headers=lfs_headers, auth=(ADMIN, ADMIN_PASSWORD),
                         json={"operation": "download", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]}).json()
dl = requests.get(download["objects"][0]["actions"]["download"]["href"], auth=(ADMIN, ADMIN_PASSWORD))
check(dl.status_code == 200 and dl.content == lfs_bytes, "LFS object downloads with matching bytes")
bad_oid = "0" * 64
bad = requests.post(lfs_base + "/objects/batch", headers=lfs_headers, auth=(ADMIN, ADMIN_PASSWORD),
                    json={"operation": "upload", "objects": [{"oid": bad_oid, "size": len(lfs_bytes)}]}).json()
bad_action = bad["objects"][0].get("actions", {}).get("upload", {})
if bad_action.get("href"):
    bad_up = requests.put(bad_action["href"], data=lfs_bytes, auth=(ADMIN, ADMIN_PASSWORD))
    check(bad_up.status_code == 422, "LFS content hash mismatch rejected")
check(admin.req("GET", "/repos/%s/%s/lfs" % (ADMIN, priv)).json()["totalBytes"] >= len(lfs_bytes),
      "LFS inventory reports stored object")

# Also upload the same object to the public repo whose pointer we are about to
# commit, and confirm that public download batches work without credentials.
pub_lfs_base = "%s/%s/%s.git/info/lfs" % (BASE, ADMIN, pub)
pub_batch = requests.post(pub_lfs_base + "/objects/batch", headers=lfs_headers,
                          json={"operation": "upload", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]})
check(pub_batch.status_code == 401, "public LFS upload still requires authentication")
pub_upload = requests.post(pub_lfs_base + "/objects/batch", headers=lfs_headers, auth=(ADMIN, ADMIN_PASSWORD),
                           json={"operation": "upload", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]}).json()
pub_action = pub_upload["objects"][0].get("actions", {}).get("upload", {})
if pub_action.get("href"):
    check(requests.put(pub_action["href"], data=lfs_bytes, auth=(ADMIN, ADMIN_PASSWORD)).status_code == 200,
          "public repo LFS object uploaded")
pub_download = requests.post(pub_lfs_base + "/objects/batch", headers=lfs_headers,
                             json={"operation": "download", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]})
check(pub_download.status_code == 200 and pub_download.json()["objects"][0].get("actions", {}).get("download"),
      "public LFS downloads require no auth")

# Commit a Git LFS pointer file (the client-side git-lfs filter is not needed
# to exercise the server protocol).
git(["-C", wt, "pull", "-q", "--rebase", "origin", "main"])
pointer = "version https://git-lfs.github.com/spec/v1\noid sha256:%s\nsize %d\n" % (lfs_oid, len(lfs_bytes))
with open(os.path.join(wt, ".gitattributes"), "w", encoding="utf-8") as f:
    f.write("*.bin filter=lfs diff=lfs merge=lfs -text\n")
with open(os.path.join(wt, "lfs-demo.bin"), "w", encoding="utf-8") as f:
    f.write(pointer)
git(["-C", wt, "add", ".gitattributes", "lfs-demo.bin"])
git(["-C", wt, "-c", "user.name=E2E", "-c", "user.email=e2e@example.com", "commit", "-q", "-m", "add LFS pointer"])
git(["-C", wt, "push", "-q", "origin", "main"])
lfs_pointer_blob = admin.req("GET", "/repos/%s/%s/blob?ref=main&path=lfs-demo.bin" % (ADMIN, pub)).json()["contentBase64"]
check(b"git-lfs.github.com/spec/v1" in base64.b64decode(lfs_pointer_blob), "LFS pointer file committed to repo")

# --- search --------------------------------------------------------------
found = admin.req("GET", "/search?q=%s&type=repos" % pub).json()["repos"]
check(any(x["name"] == pub for x in found), "repo search finds repo")
hits = admin.req("GET", "/search?q=hello%20from%20http&type=code").json()["codeHits"]
check(any(h["repo"] == "%s/%s" % (ADMIN, pub) for h in hits), "code search finds file")
commits = admin.req("GET", "/search?q=add%20hello&type=commits").json()["commits"]
check(len(commits) > 0, "commit search finds commit")

# --- webhooks: delivery + HMAC signature ---------------------------------
received = []


class HookHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("Content-Length", "0"))
        received.append((dict(self.headers), self.rfile.read(n)))
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b"ok")

    def log_message(self, *args):
        pass


hook_srv = ThreadingHTTPServer(("0.0.0.0", 0), HookHandler)
hook_port = hook_srv.server_address[1]
threading.Thread(target=hook_srv.serve_forever, daemon=True).start()
hook_url = "http://%s:%d/hook" % (EMU_HOST, hook_port)
hook = admin.req("POST", "/repos/%s/%s/webhooks" % (ADMIN, pub),
                 json_body={"url": hook_url, "events": ["push"], "secret": "s3cr3t"}, expect=(201,)).json()
# A second hook that nobody answers: its delivery must be recorded as failed, with the reason.
dead_probe = socket.socket()
dead_probe.bind(("127.0.0.1", 0))
dead_port = dead_probe.getsockname()[1]
dead_probe.close()
dead = admin.req("POST", "/repos/%s/%s/webhooks" % (ADMIN, pub),
                 json_body={"url": "http://%s:%d/dead" % (EMU_HOST, dead_port), "events": ["push"]}, expect=(201,)).json()
git(["-C", wt, "pull", "-q", "--rebase", "origin", "main"])
commit_all(wt, "hook.txt", "trigger hook\n", "trigger webhook")
git(["-C", wt, "push", "-q", "origin", "main"])
for _ in range(50):
    if received:
        break
    time.sleep(0.1)
check(len(received) > 0, "webhook delivered on push")
if received:
    hdrs, body = received[0]
    lower = {k.lower(): v for k, v in hdrs.items()}
    sig = lower.get("x-pocketgit-signature", "")
    expected_sig = "sha256=" + hmac.new(b"s3cr3t", body, hashlib.sha256).hexdigest()
    check(sig == expected_sig, "webhook HMAC signature valid")


def deliveries_of(hook_id):
    # A delivery is recorded once its attempt is over, just after the push returns.
    path = "/repos/%s/%s/webhooks/%d/deliveries" % (ADMIN, pub, hook_id)
    for _ in range(50):
        rows = admin.req("GET", path).json()
        if rows:
            return rows
        time.sleep(0.1)
    return []


live = deliveries_of(hook["id"])
check(len(live) == 1 and live[0]["event"] == "push" and live[0]["success"] is True
      and live[0]["responseCode"] == 200 and live[0]["error"] is None and live[0]["payloadBytes"] > 0,
      "successful webhook delivery is recorded")
failed = deliveries_of(dead["id"])
check(len(failed) == 1 and failed[0]["success"] is False and failed[0]["responseCode"] is None
      and bool(failed[0]["error"]), "failed webhook delivery records the reason: %r" % (failed[:1]))
check(len(admin.req("GET", "/repos/%s/%s/webhooks/%d/deliveries?limit=abc" % (ADMIN, pub, hook["id"])).json()) == 1,
      "deliveries limit that is not a number falls back to the default")
check(bob.req("GET", "/repos/%s/%s/webhooks/%d/deliveries" % (ADMIN, pub, hook["id"]),
              expect=(403,)).status_code == 403, "webhook deliveries require manage access")
admin.req("GET", "/repos/%s/%s/webhooks/99999999/deliveries" % (ADMIN, pub), expect=(404,))
admin.req("DELETE", "/repos/%s/%s/webhooks/%d" % (ADMIN, pub, hook["id"]), expect=(204,))
admin.req("DELETE", "/repos/%s/%s/webhooks/%d" % (ADMIN, pub, dead["id"]), expect=(204,))
hook_srv.shutdown()

# --- forks, cross-repo PR, sync upstream --------------------------------
r = bob.req("POST", "/repos/%s/%s/fork" % (ADMIN, pub), json_body={}, expect=(201,)).json()
fork = r["fork"]
check(fork["ownerUsername"] == BOB and fork["forkOfId"] == pub_repo["id"], "bob forks public repo")
check(fork["forkParent"] == "%s/%s" % (ADMIN, pub), "forkParent set")
same = bob.req("POST", "/repos/%s/%s/fork" % (ADMIN, pub), json_body={}, expect=(200,)).json()
check(same["fork"]["id"] == fork["id"], "fork is idempotent")

wtf = os.path.join(TMP, "fork")
git(["clone", "-q", with_creds(BOB, pub, BOB, "bobpassword123"), wtf])
git(["-C", wtf, "checkout", "-q", "-b", "forkfeature"])
commit_all(wtf, "fork.txt", "from fork\n", "fork feature")
git(["-C", wtf, "push", "-q", "origin", "forkfeature"])
xpr = bob.req("POST", "/repos/%s/%s/pulls" % (ADMIN, pub),
              json_body={"title": "Cross PR", "body": "from fork", "headBranch": "forkfeature",
                         "baseBranch": "main", "headOwner": BOB, "headRepo": pub},
              expect=(201,)).json()
check(xpr["headOwner"] == BOB and xpr["headRepo"] == pub, "cross-repo PR created")
xd = admin.req("GET", "/repos/%s/%s/pulls/%d/diff" % (ADMIN, pub, xpr["number"])).json()
check(any(d["path"] == "fork.txt" for d in xd), "cross-repo PR diff")
xm = admin.req("POST", "/repos/%s/%s/pulls/%d/merge" % (ADMIN, pub, xpr["number"]),
               json_body={}, expect=(200,)).json()
check(xm["merged"] is True, "cross-repo PR merged")
check(admin.req("GET", "/repos/%s/%s/blob?ref=main&path=fork.txt" % (ADMIN, pub)).status_code == 200,
      "cross-repo merge content on upstream main")
sync = bob.req("POST", "/repos/%s/%s/sync" % (BOB, pub), json_body={}, expect=(200,)).json()
check("main" in sync.get("syncedBranches", []), "fork upstream sync fetched main")
check(bob.req("GET", "/repos/%s/%s/blob?ref=main&path=fork.txt" % (BOB, pub)).status_code == 200,
      "fork main fast-forwarded with upstream content")

# --- stars, watch, activity ----------------------------------------------
st = bob.req("POST", "/repos/%s/%s/star" % (ADMIN, pub), json_body={}).json()
check(st["starred"] is True and st["count"] >= 1, "star repo")
check(bob.req("GET", "/repos/%s/%s" % (ADMIN, pub)).json()["starred"] is True, "RepoDto starred")
w = bob.req("POST", "/repos/%s/%s/watch" % (ADMIN, pub), json_body={}).json()
check(w["watching"] is True, "watch repo")
act = bob.req("GET", "/activity").json()
kinds = {a["kind"] for a in act}
check({"PR_MERGED", "FORKED"} <= kinds, "activity feed contains fork/PR events")
following = bob.req("GET", "/activity?scope=following").json()
check(len(following) > 0 and all(a["repo"] == "%s/%s" % (ADMIN, pub) for a in following),
      "Following activity is filtered to followed repositories")

# --- organizations and teams ---------------------------------------------
org = "org" + STAMP
orgr = "orgrepo" + STAMP
o = admin.req("POST", "/orgs", json_body={"name": org, "description": "E2E org"}, expect=(201,)).json()
check(o["role"] == "OWNER", "org created")
admin.req("POST", "/orgs/%s/members/%s" % (org, BOB), json_body={"role": "MEMBER"})
check(bob.req("POST", "/orgs/%s/repos" % org, json_body={"name": "nope", "visibility": "public"},
              expect=(403,)).status_code == 403, "non-owner cannot create org repo")
orepo = admin.req("POST", "/orgs/%s/repos" % org,
                  json_body={"name": orgr, "visibility": "private", "initializeReadme": True},
                  expect=(201,)).json()
check(orepo["ownerUsername"] == org and orepo["ownerOrgId"] == o["id"], "org repo created")
check(bob.req("GET", "/repos/%s/%s" % (org, orgr), expect=(403,)).status_code == 403,
      "member without team access cannot view private org repo")
team = admin.req("POST", "/orgs/%s/teams" % org, json_body={"name": "devs", "description": "dev team"},
                 expect=(201,)).json()
admin.req("POST", "/orgs/%s/teams/%d/members/%s" % (org, team["id"], BOB), json_body={}, expect=(200,))
admin.req("PUT", "/orgs/%s/teams/%d/repos/%s/%s" % (org, team["id"], org, orgr),
          json_body={"access": "READ"}, expect=(200,))
check(bob.req("GET", "/repos/%s/%s" % (org, orgr)).status_code == 200, "team READ grants private org repo view")
# Git HTTP for org-owned repos is served via the org name, not a username.
wto = os.path.join(TMP, "org")
git(["clone", "-q", with_creds(org, orgr, BOB, "bobpassword123"), wto])
check(os.path.exists(os.path.join(wto, "README.md")), "git clone works for org-owned repo (team READ)")
commit_all(wto, "org.txt", "org change\n", "org change")
p = git(["-C", wto, "push", "-q", "origin", "main"], check_rc=False)
check(p.returncode != 0, "team READ cannot push org repo")
admin.req("PUT", "/orgs/%s/teams/%d/repos/%s/%s" % (org, team["id"], org, orgr),
          json_body={"access": "WRITE"}, expect=(200,))
p = git(["-C", wto, "push", "-q", "origin", "main"])
check(p.returncode == 0, "team WRITE can push org repo")
# Public org repo: anonymous git clone.
opub = "orgpub" + STAMP
admin.req("POST", "/orgs/%s/repos" % org,
          json_body={"name": opub, "visibility": "public", "initializeReadme": True}, expect=(201,))
git(["clone", "-q", plain_url(org, opub), os.path.join(TMP, "orgpub")])
check(True, "anonymous git clone of public org repo")
# Last owner protection.
check(admin.req("DELETE", "/orgs/%s/members/%s" % (org, ADMIN), expect=(409,)).status_code == 409,
      "last org owner protected")

# --- backup token: snapshot + git read for private repos ------------------
r = admin.req("POST", "/admin/backup/pairing", json_body={}, expect=(201,)).json()
token = r["token"]
check(r["url"].startswith("http://") and r["url"].endswith(":18081"), "pairing url is reachable LAN url")
snap = anon.req("GET", "/backup/v1/snapshot", headers={"Authorization": "Bearer " + token})
check(snap.status_code == 200 and "users" in snap.json(), "snapshot fetch with backup token")
snap_json = snap.json()
check(any(o["oid"] == lfs_oid and o["repoId"] == priv_repo["id"] for o in snap_json.get("lfsObjects", [])),
      "snapshot includes Git LFS metadata")
lfs_backup = anon.req("GET", "/backup/v1/lfs/%d/%s" % (priv_repo["id"], lfs_oid),
                     headers={"Authorization": "Bearer " + token})
check(lfs_backup.content == lfs_bytes, "backup token downloads LFS object bytes")
check(anon.req("GET", "/backup/v1/snapshot", expect=(401,)).status_code == 401, "snapshot without token rejected")
# The same pairing token must be a read-only credential for git HTTP.
git(["clone", "-q", with_creds(ADMIN, priv, "backup", token), os.path.join(TMP, "priv-backup")])
check(True, "private repo git clone with backup token (replica read path)")
wtbk = os.path.join(TMP, "priv-backup")
commit_all(wtbk, "shouldfail.txt", "x\n", "no write")
p = git(["-C", wtbk, "push", "-q", "origin", "main"], check_rc=False)
check(p.returncode != 0, "backup token cannot push")
# Replica posts its URL as a header -> primary stores the peer for push notifications.
hed = {"Authorization": "Bearer " + token, "X-PocketGit-Replica-Url": "http://10.0.2.16:18081"}
anon.req("GET", "/backup/v1/snapshot", headers=hed)
peers = admin.req("GET", "/admin/backup").json()
check(any(p["url"] == "http://10.0.2.16:18081" and p["lastSyncAt"] for p in peers),
      "replica URL recorded on primary for push notifications")

# The pairing token is a read-only credential for LFS downloads too.
lfs_pair = requests.post(lfs_base + "/objects/batch", headers={**lfs_headers, "Authorization": "Bearer " + token},
                         json={"operation": "download", "objects": [{"oid": lfs_oid, "size": len(lfs_bytes)}]}).json()
check(lfs_pair["objects"][0].get("actions", {}).get("download"), "pairing token can read LFS objects")

# Revoking one backup device invalidates its token everywhere, immediately.
revive_token = admin.req("POST", "/admin/backup/pairing", json_body={}, expect=(201,)).json()["token"]
other_token = admin.req("POST", "/admin/backup/pairing", json_body={}, expect=(201,)).json()["token"]
revive_url = "http://10.0.2.16:18081/revoke-" + STAMP
anon.req("GET", "/backup/v1/snapshot", headers={"Authorization": "Bearer " + revive_token, "X-PocketGit-Replica-Url": revive_url})
peers = admin.req("GET", "/admin/backup").json()
revive_peer = next(p for p in peers if p["url"] == revive_url)
admin.req("DELETE", "/admin/backup/peers/%d" % revive_peer["id"], expect=(204,))
check(not any(p["id"] == revive_peer["id"] for p in admin.req("GET", "/admin/backup").json()),
      "revoked backup device removed from list")
check(anon.req("GET", "/backup/v1/snapshot", headers={"Authorization": "Bearer " + revive_token}, expect=(401,)).status_code == 401,
      "revoked pairing token can no longer read snapshots")
check(anon.req("GET", "/backup/v1/status", headers={"Authorization": "Bearer " + other_token}).status_code == 200,
      "revoking one device leaves other pairing tokens valid")
p = git(["clone", "-q", with_creds(ADMIN, priv, "backup", revive_token), os.path.join(TMP, "revoked-clone")], check_rc=False)
check(p.returncode != 0, "revoked pairing token cannot clone private repo")
admin.req("DELETE", "/admin/backup/peers/999999999", expect=(404,))

# --- server settings validation ------------------------------------------
check(admin.req("PATCH", "/admin/server", json_body={"httpPort": 0}, expect=(400,)).status_code == 400,
      "invalid http port rejected")
check(admin.req("PATCH", "/admin/server", json_body={"httpPort": 18081, "sshPort": 18081},
                expect=(400,)).status_code == 400, "equal http/ssh ports rejected")
check(admin.req("PATCH", "/admin/server", json_body={"syncIntervalMinutes": 0}, expect=(400,)).status_code == 400,
      "invalid sync interval rejected")
srv = admin.req("GET", "/admin/server").json()
check("safFolder" not in srv and srv.get("storage", {}).get("repoCount", -1) >= 0,
      "server status uses the app-private storage model")

# --- user disable / enable -------------------------------------------------
users = admin.req("GET", "/admin/users").json()
bob_id = next(u["id"] for u in users if u["username"] == BOB)
admin.req("POST", "/admin/users/%d/disable" % bob_id, json_body={}, expect=(204,))
check(bob.req("GET", "/auth/me", expect=(401,)).status_code == 401, "disabled user session invalid")
check(anon.req("POST", "/auth/login", json_body={"username": BOB, "password": "bobpassword123"},
               expect=(401,)).status_code == 401, "disabled user cannot log in")
admin.req("POST", "/admin/users/%d/enable" % bob_id, json_body={}, expect=(204,))
check(bob.req("GET", "/auth/me").status_code == 200, "re-enabled user session accepted")

print("ALL %d CHECKS PASSED" % PASSED)
try:
    shutil.rmtree(TMP)
except Exception:
    pass
