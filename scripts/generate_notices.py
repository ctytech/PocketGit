#!/usr/bin/env python3
"""Generate THIRD_PARTY_NOTICES.md: the license notices for everything a
PocketGit release ships.

    python3 scripts/generate_notices.py           # rewrite THIRD_PARTY_NOTICES.md
    python3 scripts/generate_notices.py --check   # exit 1 when the file is stale

Run it after adding, removing or upgrading a dependency, and after editing the
web/src/components/AppIcon.vue icons. Standard library only; it needs one
Gradle resolution and `npm ci` in web/, as after a normal build. --no-gradle
reuses the previous Gradle report.

Sources, all read locally:
  * Android runtime: `./gradlew -q :app:noticesDependencies` lists the
    artifacts a release APK contains. Licenses come from each module's POM in
    the Gradle cache and from the LICENSE / NOTICE files inside the jar or AAR.
  * Web runtime: the npm packages in WEB_RUNTIME, the ones bundled into
    web/dist. License texts come from web/node_modules.
  * scripts/notices/: upstream NOTICE and license files that are not inside
    the published artifacts, kept verbatim with the version they were taken
    from. The script fails when that version no longer matches.
"""
import argparse
import functools
import io
import json
import os
import re
import subprocess
import sys
import zipfile
import xml.etree.ElementTree as ET
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "THIRD_PARTY_NOTICES.md"
NOTICES = ROOT / "scripts" / "notices"
WEB = ROOT / "web"
REPORT = ROOT / "app" / "build" / "reports" / "notices" / "release-runtime.json"
GRADLE_HOME = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

# Modules whose POM declares no license. The Bouncy Castle Licence travels
# inside bcprov as org/bouncycastle/LICENSE.class and is read from there.
LICENSE_OVERRIDES = {"org.bouncycastle": "BouncyCastle"}

# Where a POM offers several licenses, the one PocketGit uses and how the file
# describes the choice.
CHOSEN = {"org.eclipse.jetty.alpn:alpn-api": "Apache-2.0"}
DUAL_NOTES = {
    "org.eclipse.jetty.alpn:alpn-api":
        "also offered under the Eclipse Public License 1.0; PocketGit uses it under Apache-2.0",
}

# Upstream NOTICE files that a project keeps in its repository root instead of
# inside its jars. (module prefix, file in scripts/notices, versions the file
# was taken from, where it was taken from)
CURATED = [
    ("io.netty", "netty-NOTICE.txt", "4.1.116.Final",
     "https://github.com/netty/netty/blob/netty-4.1.116.Final/NOTICE.txt"),
    # Netty's NOTICE refers to one license file per piece of embedded code.
    ("io.netty", "netty-embedded-LICENSES.txt", "4.1.116.Final",
     "licenses of the embedded code, from https://github.com/netty/netty/tree/netty-4.1.116.Final/license"),
    ("org.jetbrains.kotlin", "kotlin-NOTICE.txt", "2.0.21, 2.1.10",
     "https://github.com/JetBrains/kotlin/blob/v2.1.10/license/NOTICE.txt"),
    ("org.jetbrains.kotlinx:kotlinx-coroutines", "kotlinx-coroutines-NOTICE.txt", "1.9.0",
     "https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/license/NOTICE.txt"),
    ("org.jetbrains.kotlinx:kotlinx-serialization", "kotlinx-serialization-NOTICE.txt", "1.7.3",
     "https://github.com/Kotlin/kotlinx.serialization/blob/v1.7.3/license/NOTICE.txt"),
    ("org.jetbrains.kotlinx:kotlinx-io", "kotlinx-io-NOTICE.txt", "0.5.4",
     "https://github.com/Kotlin/kotlinx-io/blob/v0.5.4/NOTICE"),
    ("com.google.zxing", "zxing-NOTICE.txt", "3.5.3",
     "https://github.com/zxing/zxing/blob/zxing-3.5.3/NOTICE"),
]

# Third-party code that a component embeds without shipping its license text.
# host module: (component, license id, file in scripts/notices, host version,
# where the file was taken from)
EMBEDDED = {
    "androidx.camera:camera-core": (
        "libyuv, compiled into libimage_processing_util_jni.so", "BSD-3-Clause",
        "libyuv-LICENSE.txt", "1.4.0",
        "https://chromium.googlesource.com/libyuv/libyuv/+/refs/heads/main/LICENSE"),
}

# npm packages whose code is bundled into web/dist. Versions come from
# web/package-lock.json. (package, what ships, license, license file in the
# package, project URL; " (first section)" keeps the file only up to its next
# top-level heading)
WEB_RUNTIME = [
    ("vue", "Vue runtime", "MIT", "LICENSE", "https://github.com/vuejs/core"),
    ("vue-router", "router", "MIT", "LICENSE", "https://github.com/vuejs/router"),
    ("marked", "Markdown renderer", "MIT", "LICENSE.md", "https://github.com/markedjs/marked"),
    ("dompurify", "HTML sanitizer", "Apache-2.0 or MPL-2.0; PocketGit uses Apache-2.0", "LICENSE",
     "https://github.com/cure53/DOMPurify"),
    ("vite", "modulepreload polyfill in the entry chunk", "MIT", "LICENSE.md (first section)",
     "https://github.com/vitejs/vite"),
]
# The license header of a source file, printed when the package's LICENSE
# does not carry the same copyright line.
WEB_HEADERS = {"marked": "lib/marked.esm.js"}
# Packages whose license file is the standard Apache-2.0 text, printed once
# at the end of the file.
WEB_APACHE = {"dompurify"}

# Code that is not an npm dependency of this project but is copied or inlined.
# (name, version, what ships, file in scripts/notices, project URL)
WEB_DERIVED = [
    ("Feather Icons", "4.29", "The stroke icons in web/src/components/AppIcon.vue are derived from them.",
     "feather-icons-LICENSE.txt", "https://feathericons.com"),
    ("Babel helpers", "n/a", "Inlined into DOMPurify's distribution file (regenerator-runtime).",
     "babel-helpers-LICENSE.txt", "https://github.com/babel/babel"),
]

LICENSE_ORDER = ["EDL-1.0", "MIT", "BouncyCastle", "BSD-3-Clause", "CC0-1.0"]
LICENSE_HEADING = {
    "EDL-1.0": "Eclipse Distribution License 1.0 (BSD-3-Clause)",
    "MIT": "MIT",
    "BouncyCastle": "Bouncy Castle Licence (MIT-style)",
    "BSD-3-Clause": "BSD 3-Clause",
    "CC0-1.0": "CC0 1.0 Universal (public domain dedication)",
}
# Project pages for modules whose POM has no <url>.
PROJECT_URLS = {
    "org.bouncycastle": "https://www.bouncycastle.org",
    "org.eclipse.jgit": "https://www.eclipse.org/jgit/",
}
CC0_TEXT = """CC0 1.0 Universal. The authors dedicated this work to the public domain by
waiving all of their rights to the work worldwide under copyright law,
including all related and neighboring rights, to the extent allowed by law.
You can copy, modify, distribute and perform the work, even for commercial
purposes, all without asking permission.

https://creativecommons.org/publicdomain/zero/1.0/legalcode"""

INTRO = """# Third-party notices

PocketGit is released under the MIT license (see `LICENSE`). The app and its
web interface are built with the open-source components listed here. They
remain the property of their authors and are used under their own licenses,
which follow. Where a component offers several licenses, PocketGit uses it
under Apache-2.0: DOMPurify (Apache-2.0 or MPL-2.0) and the Jetty ALPN API
(Apache-2.0 or EPL-1.0). Eclipse JGit is used under the Eclipse Distribution
License 1.0.

This file is generated by `scripts/generate_notices.py`; do not edit it. It
ships in the APK as `assets/licenses.md`, is served at `/licenses.md`, and is
shown at `/licenses` in the web interface and under Settings in the phone
console."""


def fail(message):
    sys.exit("generate_notices: " + message)


# ---------------------------------------------------------------- inputs

def resolve_android():
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    try:
        subprocess.run([str(wrapper), "-q", ":app:noticesDependencies"], cwd=ROOT, check=True)
    except subprocess.CalledProcessError:
        fail(":app:noticesDependencies failed")
    return load_report()


def load_report():
    if not REPORT.is_file():
        fail(f"{REPORT.relative_to(ROOT)} not found. Run without --no-gradle.")
    modules, seen = [], set()
    for module in json.loads(REPORT.read_text(encoding="utf-8")):
        coordinate = (module["group"], module["name"], module["version"])
        if coordinate not in seen:  # Gradle lists an artifact once per edge that resolved to it
            seen.add(coordinate)
            modules.append(module)
    return modules


def pom_root(group, name, version, depth=0):
    directory = GRADLE_HOME / "caches" / "modules-2" / "files-2.1" / group / name / version
    poms = sorted(directory.glob(f"*/{name}-{version}.pom"))
    if not poms:
        if depth:
            return None
        fail(f"no POM cached for {group}:{name} {version}; resolve the project with Gradle first")
    return ET.parse(poms[0]).getroot()


def pom_licenses(module, depth=0):
    """The <licenses> of a module, following <parent> while it declares none."""
    root = pom_root(module["group"], module["name"], module["version"], depth)
    if root is None:
        return []
    found = [(license.findtext("m:name", default="", namespaces=NS).strip(),
              license.findtext("m:url", default="", namespaces=NS).strip())
             for license in root.findall("m:licenses/m:license", NS)]
    if found or depth > 8:
        return found
    parent = root.find("m:parent", NS)
    if parent is None:
        return []
    return pom_licenses({
        "group": parent.findtext("m:groupId", namespaces=NS),
        "name": parent.findtext("m:artifactId", namespaces=NS),
        "version": parent.findtext("m:version", namespaces=NS),
    }, depth + 1)


def to_spdx(name, url):
    text = f"{name} {url}".lower()
    if "publicdomain/zero" in text or "cc0" in text:
        return "CC0-1.0"
    if "apache" in text:
        return "Apache-2.0"
    if "eclipse distribution" in text or "edl" in text:
        return "EDL-1.0"
    if "mit" in text:
        return "MIT"
    if "bsd" in text and "libyuv" in text:
        return "BSD-3-Clause"
    return None


def license_ids(module, declared):
    """The license ids a module is used under. Anything unmapped stops the
    script, so a new dependency is reviewed instead of slipping through."""
    key = artifact_key(module)
    if module["group"] in LICENSE_OVERRIDES:
        return [LICENSE_OVERRIDES[module["group"]]]
    if key in CHOSEN:
        if not any(to_spdx(name, url) == CHOSEN[key] for name, url in declared):
            fail(f"{key} {module['version']} no longer offers {CHOSEN[key]}; update CHOSEN")
        return [CHOSEN[key]]
    if not declared:
        fail(f"{key} {module['version']} declares no license in its POM. Add it to LICENSE_OVERRIDES.")
    ids = []
    for name, url in declared:
        spdx = to_spdx(name, url)
        if spdx is None:
            fail(f"{key} {module['version']} uses the unmapped license {name!r} ({url}). Add it to to_spdx().")
        # A license that belongs to embedded code is handled by EMBEDDED.
        if spdx != EMBEDDED.get(key, (None, None))[1] and spdx not in ids:
            ids.append(spdx)
    if len(ids) > 1 and key not in DUAL_NOTES:
        fail(f"{key} {module['version']} offers several licenses ({ids}). Record the choice in CHOSEN and DUAL_NOTES.")
    return ids


# ---------------------------------------------------------------- artifacts

def decode(data):
    try:
        return data.decode("utf-8").replace("\r\n", "\n")
    except UnicodeDecodeError:
        return data.decode("latin-1").replace("\r\n", "\n")


def artifact_key(module):
    return f"{module['group']}:{module['name']}"


def key_sort(module):
    return artifact_key(module), module["version"]


LEGAL_ENTRY = re.compile(r"(^|/)(LICENSE|NOTICE)[^/]*$|(^|/)licen[sc]es?/[^/]+$")


def embedded_legal_files(artifact):
    """{entry: text} of the LICENSE and NOTICE files a jar or AAR carries."""
    out = {}

    def collect(names, read, prefix=""):
        for name in names:
            if LEGAL_ENTRY.search(name) and not name.endswith((".class", "/")):
                out[prefix + name] = decode(read(name))

    with zipfile.ZipFile(artifact) as archive:
        collect(archive.namelist(), archive.read)
        if artifact.endswith(".aar") and "classes.jar" in archive.namelist():
            with zipfile.ZipFile(io.BytesIO(archive.read("classes.jar"))) as classes:
                collect(classes.namelist(), classes.read, "classes.jar!")
    return out


def class_utf8_constants(data):
    """The UTF-8 constants (constant pool tag 1) of a .class file."""
    pos, count = 10, int.from_bytes(data[8:10], "big")  # magic, then minor and major version
    sizes = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    out, index = [], 1
    while index < count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = int.from_bytes(data[pos:pos + 2], "big")
            pos += 2
            out.append(data[pos:pos + length].decode("utf-8", "replace"))
            pos += length
        else:
            pos += sizes[tag]
            if tag in (5, 6):  # long and double occupy two pool slots
                index += 1
        index += 1
    return out


class PlainText(HTMLParser):
    BLOCK = {"html", "body", "p", "li", "ul", "h1", "h2", "h3", "h4", "div", "br"}

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts = []
        self.skipped = 0

    def handle_starttag(self, tag, attrs):
        if tag == "head":
            self.skipped += 1
        elif tag == "li":
            self.parts.append("\n- ")
        elif tag in self.BLOCK:
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag == "head":
            self.skipped -= 1
        elif tag in self.BLOCK:
            self.parts.append("\n")

    def handle_data(self, data):
        if not self.skipped:
            self.parts.append(data)


def html_to_text(html):
    parser = PlainText()
    parser.feed(html)
    text = re.sub(r"[ \t\r]+", " ", "".join(parser.parts))
    text = re.sub(r" *\n *", "\n", text)
    return re.sub(r"\n{3,}", "\n\n", text).strip() + "\n"


def jar_entry(artifact, entry, convert=lambda text: text):
    with zipfile.ZipFile(artifact) as archive:
        return convert(decode(archive.read(entry)))


def bouncy_castle_license(artifact):
    """The Bouncy Castle Licence, verified against bcprov. The jar stores it
    as one string per line in org/bouncycastle/LICENSE.class (a StringBuilder
    joins them at runtime), so the lines cannot be re-ordered from the class
    file alone; the text comes from scripts/notices and must match the lines."""
    with zipfile.ZipFile(artifact) as archive:
        lines = {line.strip() for line in
                 class_utf8_constants(archive.read("org/bouncycastle/LICENSE.class"))}
    text = curated_file("bouncycastle-LICENSE.txt")
    if {line.strip() for line in text.splitlines() if line.strip()} - lines:
        fail("scripts/notices/bouncycastle-LICENSE.txt no longer matches org/bouncycastle/LICENSE.class; refresh it")
    return text


@functools.lru_cache(maxsize=None)
def apache_license_text():
    # The Gradle wrapper jar in this repository carries the canonical text.
    return jar_entry(ROOT / "gradle" / "wrapper" / "gradle-wrapper.jar", "META-INF/LICENSE").strip() + "\n"


def is_apache_text(text):
    """True for the Apache-2.0 terms. Some copies append the official
    "How to apply" boilerplate after END OF TERMS AND CONDITIONS."""
    return text.split("END OF TERMS AND CONDITIONS")[0].split() == apache_license_text().split("END OF TERMS AND CONDITIONS")[0].split()


def curated_file(name):
    path = NOTICES / name
    if not path.is_file():
        fail(f"missing scripts/notices/{name}")
    return path.read_text(encoding="utf-8").strip("\n") + "\n"


# ---------------------------------------------------------------- formatting

def normalize(text):
    return " ".join(text.split())


def fence(text):
    text = text.strip("\n") + "\n"
    longest = max((len(run.group(0)) for run in re.finditer(r"`+", text)), default=0)
    marks = "`" * max(3, longest + 1)
    return f"{marks}text\n{text}{marks}"


def cell(value):
    return str(value).replace("|", "\\|").replace("\n", " ")


# ---------------------------------------------------------------- android

def group_by_license(modules):
    by_license = {}
    for module in modules:
        for spdx in license_ids(module, pom_licenses(module)):
            by_license.setdefault(spdx, []).append(module)
    for group in by_license.values():
        group.sort(key=key_sort)
    return by_license


def check_pin(found, expected, label, name):
    """A curated file was taken from a specific version. Fail when the
    project moves on, so the file gets refreshed instead of going stale."""
    found = sorted(found)
    if not found:
        fail(f"no module matches {label!r} any more; remove scripts/notices/{name} and its entry")
    if found != sorted(version.strip() for version in expected.split(",")):
        fail(f"{label} is now at {found}, but scripts/notices/{name} was taken from {expected}. "
             "Refresh the file and its entry in scripts/generate_notices.py.")


def apache_table(modules, versions):
    rows = {}
    for module in modules:
        rows.setdefault((module["group"], module["version"]), []).append(module["name"])
    lines = ["| Organization | Components | Version |", "|---|---|---|"]
    for (group, version), names in sorted(rows.items()):
        lines.append(f"| {cell(group)} | {cell(', '.join(sorted(names)))} | {cell(version)} |")
    text = ("These components are licensed under the Apache License, Version 2.0. "
            "The full text is in the last section.\n\n" + "\n".join(lines))
    for key, note in sorted(DUAL_NOTES.items()):
        if key in versions:
            text += f"\n\n**{key}** {versions[key]} is {note}."
    return text


def component_line(modules):
    """'**group** artifact, artifact version — url' for one (group, version)."""
    group, version = modules[0]["group"], modules[0]["version"]
    url = PROJECT_URLS.get(group) or pom_root(group, modules[0]["name"], version).findtext("m:url", namespaces=NS)
    names = ", ".join(sorted({module["name"] for module in modules}))
    return f"**{group}** {names} {version}" + (f" — {url}" if url else "")


def license_sections(by_license, embedded, versions, modules):
    """One section per license other than Apache-2.0. Returns the blocks and
    the embedded texts they printed, so nothing is printed twice or dropped."""
    blocks, printed = [], set()
    for spdx in LICENSE_ORDER:
        shipped = by_license.get(spdx, [])
        rows, texts, lines = {}, {}, []
        for module in shipped:
            rows.setdefault((module["group"], module["version"]), []).append(module)
            key = artifact_key(module)
            for entry, text in embedded[key].items():
                if "NOTICE" not in entry.rsplit("/", 1)[-1]:
                    texts[f"`{entry}` shipped by {module['name']}"] = text
            if key == "org.bouncycastle:bcprov-jdk18on":
                texts["`org/bouncycastle/LICENSE.class` shipped by bcprov-jdk18on"] = bouncy_castle_license(module["file"])
            if key == "org.eclipse.jgit:org.eclipse.jgit":
                # JGit's about.html carries the EDL and the notices of code it embeds.
                texts["`about.html` shipped by org.eclipse.jgit"] = jar_entry(module["file"], "about.html", html_to_text)
        lines += [component_line(group) for _, group in sorted(rows.items())]
        for host, (component, spdx_of_component, name, host_versions, source) in EMBEDDED.items():
            if spdx_of_component == spdx and host in versions:
                check_pin([versions[host]], host_versions, host, name)
                lines.append(f"{component}, inside **{host}** {versions[host]} — {source}")
                texts["License text"] = curated_file(name)
        if spdx == "CC0-1.0" and shipped:
            texts["Public domain dedication"] = CC0_TEXT
        if not lines:
            continue
        blocks.append(f"### {LICENSE_HEADING[spdx]}\n\n" + "\n\n".join(lines))
        for title, text in sorted(texts.items()):
            blocks.append(title + ":\n\n" + fence(text).rstrip("\n"))
            printed.add(normalize(text))
    return blocks, printed


def embedded_section(embedded, printed):
    """Every other license or NOTICE file the artifacts carry, each distinct
    text once, with the files and artifacts it came in."""
    groups, carried_apache = {}, []
    for key, files in sorted(embedded.items()):
        for entry, text in sorted(files.items()):
            if normalize(text) in printed:
                continue
            if is_apache_text(text):
                carried_apache.append(f"`{entry}` in {key}")
            else:
                groups.setdefault(normalize(text), {"text": text, "from": []})["from"].append(f"`{entry}` in {key}")
    blocks = ["### License and NOTICE files inside the components"]
    if carried_apache:
        if len(carried_apache) > 8:
            blocks.append(f"{len(carried_apache)} artifacts ship the Apache-2.0 text in a LICENSE file of their own.")
        else:
            blocks.append("The Apache-2.0 text is also shipped by: " + ", ".join(carried_apache) + ".")
    for group in sorted(groups.values(), key=lambda group: group["from"]):
        blocks.append(", ".join(sorted(group["from"])) + ":\n\n" + fence(group["text"]).rstrip("\n"))
    return blocks


def notice_section(modules):
    blocks = ["These projects keep their NOTICE file in the repository root instead of inside their "
              "jars. Section 4(d) of the Apache License asks for it to accompany redistribution:"]
    for prefix, name, versions, source in CURATED:
        # A prefix is a group (io.netty) or a group and artifact stem (a:b).
        matching = {module["version"] for module in modules
                    if artifact_key(module).startswith((prefix + ":", prefix + "-"))}
        check_pin(matching, versions, prefix, name)
        blocks.append(f"**{prefix}** {versions} — {source}:\n\n" + fence(curated_file(name)).rstrip("\n"))
    return blocks


def android_blocks(modules, by_license, embedded, versions):
    blocks = ["## Android runtime",
              f"These components are compiled into the APK: {len(modules)} artifacts from "
              f"{len({module['group'] for module in modules})} organizations. The release build does "
              "not minify, so every runtime dependency ships.",
              "### Apache License 2.0",
              apache_table(by_license.get("Apache-2.0", []), versions)]
    license_blocks, printed = license_sections(by_license, embedded, versions, modules)
    blocks += license_blocks
    blocks += embedded_section(embedded, printed)
    blocks += notice_section(modules)
    return blocks


# ---------------------------------------------------------------- web

def web_version(lock, package):
    entry = lock.get(f"node_modules/{package}")
    if not entry:
        fail(f"{package} is not in web/package-lock.json; update WEB_RUNTIME")
    return entry["version"]


def web_license(package, name):
    path = WEB / "node_modules" / package / name.removesuffix(" (first section)")
    if not path.is_file():
        fail(f"{path.relative_to(ROOT)} not found. Run `npm ci` in web/ first.")
    text = path.read_text(encoding="utf-8")
    if name.endswith(" (first section)"):
        text = text.split("\n# ")[0]  # the rest covers build-time dependencies that do not ship
    return text.strip("\n") + "\n"


def web_blocks(lock):
    rows = ["| Package | Version | What ships | License |", "|---|---|---|---|"]
    for package, what, license_label, _, _ in WEB_RUNTIME:
        rows.append(f"| {cell(package)} | {cell(web_version(lock, package))} | {cell(what)} | {cell(license_label)} |")
    for name, version, what, _, _ in WEB_DERIVED:
        rows.append(f"| {cell(name)} | {cell(version)} | {cell(what)} | MIT |")
    blocks = ["## Web runtime",
              "The web interface's JavaScript bundles contain code from these packages; each "
              "project is linked below its row. Every chunk also carries a comment pointing "
              "here.\n\n" + "\n".join(rows)]
    for package, _, license_label, name, url in WEB_RUNTIME:
        blocks.append(f"### {package} {web_version(lock, package)} — {license_label}\n\n{url}")
        text = web_license(package, name)
        if package in WEB_APACHE:
            if not is_apache_text(text):
                fail(f"the LICENSE of {package} is no longer the Apache-2.0 text; drop it from WEB_APACHE")
            blocks.append("Its LICENSE file is the Apache-2.0 text in the last section.")
        else:
            blocks.append(f"`{name.removesuffix(' (first section)')}`:\n\n" + fence(text).rstrip("\n"))
        if package in WEB_HEADERS:
            source = (WEB / "node_modules" / package / WEB_HEADERS[package]).read_text(encoding="utf-8")
            header = re.match(r"\s*(/\*\*[\s\S]*?\*/)", source)
            if not header:
                fail(f"no license header at the top of {package}/{WEB_HEADERS[package]}")
            blocks.append(f"Header of `{WEB_HEADERS[package]}`:\n\n" + fence(header.group(1)).rstrip("\n"))
    for name, _, what, file_name, url in WEB_DERIVED:
        blocks.append(f"### {name} — MIT\n\n{what}\n\n{url}\n\n" + fence(curated_file(file_name)).rstrip("\n"))
    return blocks


# ---------------------------------------------------------------- main

def build(modules):
    by_license = group_by_license(modules)
    embedded = {artifact_key(module): embedded_legal_files(module["file"]) for module in modules}
    versions = {artifact_key(module): module["version"] for module in modules}
    lock = json.loads((WEB / "package-lock.json").read_text(encoding="utf-8"))["packages"]
    blocks = [INTRO]
    blocks += android_blocks(modules, by_license, embedded, versions)
    blocks += web_blocks(lock)
    blocks += ["## Apache License 2.0",
               "Applies to every component listed under Apache License 2.0 above.\n\n"
               + fence(apache_license_text()).rstrip("\n")]
    return "\n\n".join(blocks) + "\n"


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true",
                        help="exit 1 when THIRD_PARTY_NOTICES.md differs from the generated text")
    parser.add_argument("--no-gradle", action="store_true",
                        help="reuse app/build/reports/notices/release-runtime.json instead of running Gradle")
    args = parser.parse_args(argv)
    modules = load_report() if args.no_gradle else resolve_android()
    text = build(modules)
    current = OUT.read_text(encoding="utf-8") if OUT.exists() else None
    if args.check:
        if text == current:
            print("THIRD_PARTY_NOTICES.md is up to date")
            return 0
        print("THIRD_PARTY_NOTICES.md is out of date. Run: python3 scripts/generate_notices.py")
        return 1
    status = "unchanged" if text == current else f"wrote {OUT.relative_to(ROOT)}"
    OUT.write_text(text, encoding="utf-8")
    print(f"{status}: {len(modules)} Android artifacts, {len(WEB_RUNTIME) + len(WEB_DERIVED)} web entries, "
          f"{len(text):,} characters")
    return 0


if __name__ == "__main__":
    sys.exit(main())
