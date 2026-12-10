#!/usr/bin/env python3
"""Generate assets/notices/NOTICES.txt: the open-source notices of what ships inside the apps.

    python3 -I scripts/gen-notices.py            write the file
    python3 -I scripts/gen-notices.py --check    rebuild it and compare byte for byte (exit 1 on any difference)

Options: --gradle CMD (the Gradle launcher, default ./gradlew, always run with --offline),
--report FILE (read an earlier dependency report instead of running Gradle), --save-report FILE
(keep the report this run made), --gradle-home DIR (default $GRADLE_USER_HOME, else ~/.gradle).

Sources, all read offline and nothing fetched:
  * Android: the release runtime classpath of :app-android. Desktop: the runtime classpath of
    :app-desktop as a Linux machine resolves it, for the Linux packages; the Windows MSI's rows
    are made from those rows, each *-linux-x64 artifact named by its *-windows-x64 counterpart
    at the same version, so that no other system's libraries need to be in the Gradle cache.
    iPhone: the Kotlin/Native
    libraries of :core's iosArm64 framework, libsodium (linked into that framework) and the Safari
    build of the browser extension, which the iPhone app carries. Each module's licence comes from
    its POM in the Gradle cache, following parent POMs that the cache holds; a module's own licence
    files inside its jar or aar are kept for that module; a module with none is shown with the
    developers or organization its POM names as its holders, never another package's. Platform
    POMs (BOMs) ship no code and are left out.
  * What no POM names: native libraries and data inside a jar (libsodium in lazysodium, libffi in
    JNA's native library, Skia and ICU's data in skiko), a copy of the Public Suffix List inside a
    jar, and the Java runtime that the desktop installers carry. Their licence texts are kept in
    scripts/ and pinned by sha256.
  * Web vault and browser extension: the entries of web/ and extension/ package-lock.json that are
    not marked "dev", with the licence the lock (or the package's package.json) states, and each
    package's own LICENSE file from node_modules where it has one.
  * The Public Suffix List (spec/psl/), under MPL-2.0.
The server is not an app and is left out.

Every licence named gets its full text, and every distinct text is written once. A module whose
licence cannot be found offline, a licence name this script does not know, an MPL-2.0 module with
no source address, or a licence whose text is nowhere offline stops the run with the list: nothing
is guessed.
"""

from __future__ import annotations

import fnmatch
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "assets" / "notices" / "NOTICES.txt"
PSL_DAT = ROOT / "spec" / "psl" / "public_suffix_list.dat"

LINUX_SECTION = "Desktop app for Linux"
WINDOWS_SECTION = "Desktop app for Windows"
# (section title, Gradle project, configuration, extra Gradle arguments).
GRADLE_SECTIONS = [
    ("Android app", ":app-android", "releaseRuntimeClasspath", ()),
    (LINUX_SECTION, ":app-desktop", "runtimeClasspath", ()),
    ("iPhone app", ":core", "iosArm64CompileKlibraries", ()),
]
NPM_SECTIONS = [
    ("Web vault", "web"),
    ("Browser extension", "extension"),
]
# The order of the sections in the file.
SECTION_ORDER = ["Android app", WINDOWS_SECTION, LINUX_SECTION, "iPhone app"] + [t for t, _ in NPM_SECTIONS]
# The iPhone app carries the Safari build of the extension (app-ios/scripts/prepare.sh).
IPHONE_SECTION = "iPhone app"
DESKTOP_SECTIONS = [WINDOWS_SECTION, LINUX_SECTION]

# The desktop's classpath depends on the system it is built for: Compose and Skia ship native code
# per system, in artifacts named for it. The Windows MSI's rows are the Linux rows with each
# *-linux-x64 artifact (today desktop-jvm-linux-x64 and skiko-awt-runtime-linux-x64) replaced by
# its *-windows-x64 counterpart at the same version, under the licence written here, which must be
# the licence of the Linux artifact's POM.
LINUX_SUFFIX = "-linux-x64"
WINDOWS_SUFFIX = "-windows-x64"
WINDOWS_LICENCE = "Apache-2.0"
# An artifact built for one system and architecture; only Linux x64 ones may be in the classpath
# the desktop notices are made from.
SYSTEM_ARTIFACT = re.compile(r"-(?:linux|windows|macos|mingw|osx)-[A-Za-z0-9_]+$")
# skiko's runtime carries ICU's data (icudt74l): built into the native library of the Linux jar,
# and as icudtl.dat in the Windows jar. Both rows get the kept ICU 74 text. The run stops when
# the Linux library the cache holds no longer names icudt74l, so that a newer ICU is read by a
# person before its text is written.
ICU_RUNTIME = "org.jetbrains.skiko:skiko-awt-runtime-linux-x64"
ICU_MARKER = b"icudt74l"
ICU_ROW = "ICU 74 data (icudt74l), inside {coord}"
SKIKO_LIBRARY = re.compile(r"^(?:lib)?skiko-[^/]+\.(?:so|dll|dylib)$")

# A POM names its licence in words; these are the names and addresses this script maps to an SPDX
# id. Anything else stops the run, so that a new licence is read by a person before it ships.
POM_LICENCES = {
    "apache-2.0": "Apache-2.0",
    "apache 2.0": "Apache-2.0",
    "apache license 2.0": "Apache-2.0",
    "apache license, version 2.0": "Apache-2.0",
    "apache software license - version 2.0": "Apache-2.0",
    "the apache license, version 2.0": "Apache-2.0",
    "the apache software license, version 2.0": "Apache-2.0",
    "apache license version 2.0": "Apache-2.0",
    "apache-2.0 license": "Apache-2.0",
    "mit": "MIT",
    "mit license": "MIT",
    "the mit license": "MIT",
    "bsd-3-clause": "BSD-3-Clause",
    "the bsd 3-clause license": "BSD-3-Clause",
    "bsd 3-clause license": "BSD-3-Clause",
    "bsd-2-clause": "BSD-2-Clause",
    "isc": "ISC",
    "isc license": "ISC",
    "lgpl-2.1-or-later": "LGPL-2.1-or-later",
    "eclipse public license - v 2.0": "EPL-2.0",
    "eclipse public license v2.0": "EPL-2.0",
    "eclipse public license 2.0": "EPL-2.0",
    "mozilla public license, version 2.0": "MPL-2.0",
    "bouncy castle licence": "Bouncy Castle Licence",
}
# Licences that have no SPDX id: the notices name them as the package's POM does. Bouncy Castle's
# text (META-INF/LICENSE.md in the jar of bcprov-jdk18on 1.87, read on 9 December 2026) has the
# words of the MIT licence, but the notices keep its own name and its own text, never "MIT".
NAMED_LICENCES = ["Bouncy Castle Licence"]
POM_LICENCE_URLS = {
    "https://www.apache.org/licenses/license-2.0.txt": "Apache-2.0",
    "http://www.apache.org/licenses/license-2.0.txt": "Apache-2.0",
    "https://www.apache.org/licenses/license-2.0": "Apache-2.0",
    "http://www.apache.org/licenses/license-2.0": "Apache-2.0",
    "https://opensource.org/licenses/mit": "MIT",
    "http://opensource.org/licenses/mit": "MIT",
    "https://opensource.org/licenses/mit-license.php": "MIT",
    "http://www.opensource.org/licenses/mit-license.php": "MIT",
}

# Licence texts kept in scripts/, each pinned by its sha256 so that a changed copy stops the run.
#   libyuv-LICENSE.txt: libyuv's LICENSE (BSD-3-Clause), from
#     https://chromium.googlesource.com/libyuv/libyuv/+/refs/heads/main/LICENSE, 6 December 2026;
#     libyuv's PATENTS file is not part of it.
#   libsodium-LICENSE.txt: the LICENSE of libsodium 1.0.22 (ISC), from the release tarball that
#     scripts/ci/build-libsodium-ios.sh pins (its sha256 below).
#   libffi-LICENSE.txt: the LICENSE of the libffi copy in JNA's own source at its tag 5.14.0 (MIT).
#   skia-LICENSE.txt: Skia's LICENSE (BSD-3-Clause).
#   icu-LICENSE.txt: from ICU 74.2's LICENSE (sha256 17510cf7a58b4879b887ec05a45d72cf1b73544dd9ec7e72f20110ed104229ee),
#     the Unicode License V3 and the third-party sections that cover data in icudtl.dat: ICU's
#     own licence of 1.8.1 to 57.1 (data carried over from those releases), the Chinese/Japanese,
#     Lao and Burmese word break dictionaries and the time zone database, all of which the data
#     file holds. The sections for code (double-conversion) and for ICU4C's build files (pkg.m4,
#     config.guess, install-sh) are left out: none of them is in the data file.
#   openjdk-LICENSE.txt, openjdk-ASSEMBLY_EXCEPTION.txt, openjdk-ADDITIONAL_LICENSE_INFO.txt: the
#     top-level LICENSE (GPL-2.0 with the Classpath Exception), ASSEMBLY_EXCEPTION and
#     ADDITIONAL_LICENSE_INFO of the OpenJDK 17 updates source. The installers carry the runtime
#     of the JDK that packages them, so its row names no version; these texts are the same in
#     every OpenJDK release.
PINNED = {
    "libyuv": ("libyuv-LICENSE.txt", "2b2cc1180c7e6988328ad2033b04b80117419db9c4c584918bbb3cfec7e9364f"),
    "libsodium": ("libsodium-LICENSE.txt", "508a76d186356c0dd807a670ef510964f8724557024796a2c426c6c0e19ab683"),
    "libffi": ("libffi-LICENSE.txt", "2c9c2acb9743e6b007b91350475308aee44691d96aa20eacef8e199988c8c388"),
    "skia": ("skia-LICENSE.txt", "5f787c1dee3c56547f09ccc2906ab5f5293c4d8dd6c8654e573216c38e908dbd"),
    "icu": ("icu-LICENSE.txt", "ae8630506fd295a979f0238489786a773f8b26cc6b23545d1bdb26cf78e7a30b"),
    "openjdk": ("openjdk-LICENSE.txt", "4b9abebc4338048a7c2dc184e9f800deb349366bdf28eb23c2677a77b4c87726"),
    "openjdk-assembly": ("openjdk-ASSEMBLY_EXCEPTION.txt", "a44eb7b5caf5534c6ef536b21edb40b4d6babf91bf97d9d45596868618b2c6fb"),
    "openjdk-additional": ("openjdk-ADDITIONAL_LICENSE_INFO.txt", "a69bce275ba7a3570af6579cb0f55682cd75fedfcd49e0e8e9022270c447c916"),
}
# The libsodium release the kept LICENSE comes from, as scripts/ci/build-libsodium-ios.sh pins it.
LIBSODIUM_RELEASE = ("1.0.22", "adbdd8f16149e81ac6078a03aca6fc03b592b89ef7b5ed83841c086191be3349")

# Licences a POM names without saying which one, settled by hand: (group:name, licence name, url)
# -> (SPDX id, label, kept text). CameraX's camera-core bundles libyuv and names it only "BSD
# License"; libyuv's LICENSE is BSD-3-Clause.
POM_PINNED = {
    ("androidx.camera:camera-core", "BSD License", "https://chromium.googlesource.com/libyuv/libyuv/+/refs/heads/main/README.chromium"):
        ("BSD-3-Clause", "libyuv LICENSE", "libyuv"),
}

# Code inside a module's archive that its POM does not name: (module pattern, member pattern, row
# name, licence, kept text). A row is written only when the archive really holds such a member.
EMBEDDED = [
    ("com.goterl:lazysodium-*", r"(?:^|/)libsodium\.(?:so|dylib|dll)$", "libsodium, the native library inside {coord}", "ISC", "libsodium"),
    ("net.java.dev.jna:jna", r"(?:^|/)(?:lib)?jnidispatch\.(?:so|dll|jnilib|a)$", "libffi, inside the native library of {coord}", "MIT", "libffi"),
    ("org.jetbrains.skiko:skiko-awt-runtime-*", SKIKO_LIBRARY.pattern, "Skia, inside the native library of {coord}", "BSD-3-Clause", "skia"),
]
# A copy of the Public Suffix List inside any shipped archive; the NOTICE beside it says where the
# list comes from.
PSL_COPY = re.compile(r"(?:^|/)(?:publicsuffixes\.gz|PublicSuffixDatabase\.list)$")
PSL_SOURCE = re.compile(r"https?://\S*public_suffix_list\.dat")

# Phrases a file must hold to count as the full text of a licence (all of them, in any order).
# Runs of white space count as one space, in the phrase and in the file.
TEXT_MARKERS = {
    "Apache-2.0": ["Apache License", "Version 2.0, January 2004", "TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION", "END OF TERMS AND CONDITIONS"],
    "MIT": ["Permission is hereby granted, free of charge", "THE SOFTWARE IS PROVIDED \"AS IS\""],
    "ISC": ["Permission to use, copy, modify, and/or distribute this software for any", "THE SOFTWARE IS PROVIDED \"AS IS\""],
    "BSD-3-Clause": ["Redistribution and use in source and binary forms", "Neither the name"],
    "BSD-2-Clause": ["Redistribution and use in source and binary forms", "THIS SOFTWARE IS PROVIDED BY"],
    "Unlicense": ["This is free and unencumbered software released into the public domain"],
    "MPL-2.0": ["Mozilla Public License Version 2.0", "1. Definitions", "10.4. Distributing Source Code Form that is Incompatible With Secondary"],
    "EPL-2.0": ["Eclipse Public License - v 2.0", "THE ACCOMPANYING PROGRAM IS PROVIDED UNDER THE TERMS OF THIS ECLIPSE"],
    "LGPL-2.1-or-later": ["GNU LESSER GENERAL PUBLIC LICENSE", "Version 2.1, February 1999", "END OF TERMS AND CONDITIONS"],
    "GPL-2.0-only": ["GNU General Public License", "Version 2, June 1991", "END OF TERMS AND CONDITIONS"],
    "Classpath-exception-2.0": ["Linking this library statically or dynamically with other modules is making a combined work"],
    "Unicode-3.0": ["UNICODE LICENSE V3", "Permission is hereby granted, free of charge, to any person obtaining a copy of data files"],
    "Bouncy Castle Licence": ["The Legion of the Bouncy Castle Inc.", "Permission is hereby granted, free of charge", "THE SOFTWARE IS PROVIDED \"AS IS\""],
}
# BSD-2-Clause is told from BSD-3-Clause by the clause it lacks; MIT from ISC by its opening words.
TEXT_EXCLUDES = {"BSD-2-Clause": ["Neither the name"]}

LICENCE_FILE = re.compile(r"(?i)^(?:META-INF/)?(?:(?:LICEN[CS]E|COPYING|UNLICENSE)(?:[._-][A-Za-z0-9.]*)?|(?:L?GPL|AL|MPL|EPL)-?[0-9][0-9.]*)$")

NO_POM = "Modules whose POM (or a parent POM) is not in the Gradle cache"
UNLICENSED = "Modules whose POM (and every parent POM in the cache) names no licence"
UNKNOWN = "Licence names this script does not know"
NO_SOURCE = "MPL-2.0 modules whose POM names no source address (scm url)"
PINS = "Kept licence texts that no longer match what the build ships"
OTHER_TARGET = "Desktop artifacts for another system or architecture than Linux x64"
# A line of a licence file that names who holds the rights.
HOLDER_LINE = re.compile(r"(?i)copyright|\(c\)|©|all rights reserved")


class Stop(Exception):
    pass


def fail_list(title: str, items: list[str]) -> None:
    raise Stop(title + ":\n" + "\n".join("  " + i for i in sorted(set(items))))


def clean_text(raw: str) -> str:
    lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    out = "\n".join(line.rstrip() for line in lines).strip("\n")
    return out.expandtabs(8)


def flat(text: str) -> str:
    """The text with every run of white space made one space: two copies of a licence that differ
    only in their spacing or line breaks count as the same text."""
    return re.sub(r"\s+", " ", text).strip()


def text_matches(sid: str, text: str) -> bool:
    t = flat(text)
    return all(flat(m) in t for m in TEXT_MARKERS[sid]) and not any(flat(x) in t for x in TEXT_EXCLUDES.get(sid, []))


def choice_stated(text: str) -> bool:
    """True when a licence file says the user picks one of the module's licences."""
    t = flat(text)
    return bool(re.search(r"SPDX-License-Identifier: \S+(?: OR \S+)+", t)) or "freely decide which license" in t.lower()


def pinned_text(key: str) -> str:
    name, sha = PINNED[key]
    data = (ROOT / "scripts" / name).read_bytes()
    if hashlib.sha256(data).hexdigest() != sha:
        raise Stop(f"scripts/{name} no longer has sha256 {sha}")
    return data.decode("utf-8")


class Notices:
    """Everything the file lists, gathered before it is written."""

    def __init__(self):
        # section title -> rows of (kind, name, licence, lines under it); kind orders the rows:
        # 0 a module, 1 code or data inside one or beside the app, 2 a package of a lock.
        self.rows: dict[str, list[tuple[int, str, str, tuple[str, ...]]]] = {}
        self.sources: list[tuple[str, str, str]] = []  # (licence id, where from, text): candidates for a licence's full text
        self.files: dict[str, list[tuple[str, str]]] = {}  # row name -> its own licence files (label, text)
        self.problems: dict[str, list[str]] = {}

    @property
    def sections(self) -> dict[str, list[tuple[str, str, tuple[str, ...]]]]:
        return {t: [r[1:] for r in sorted(rows)] for t, rows in self.rows.items()}

    def row(self, title: str, kind: int, name: str, licence: str, lines=()) -> None:
        rows = self.rows.setdefault(title, [])
        if all(r[1] != name for r in rows):
            rows.append((kind, name, licence, tuple(lines)))

    def keep_file(self, name: str, label: str, text: str) -> None:
        kept = self.files.setdefault(name, [])
        if all(flat(t) != flat(text) for _, t in kept):
            kept.append((label, text))

    def problem(self, title: str, item: str) -> None:
        self.problems.setdefault(title, []).append(item)


# ---------------------------------------------------------------- Gradle

SECTION_MARK = "### notices section: "


def gradle_report(args) -> str:
    if args.report:
        return Path(args.report).read_text(encoding="utf-8")
    # One run per section: Gradle runs tasks of several projects side by side and mixes their
    # reports when they share one run.
    parts = []
    for title, project, configuration, extra in GRADLE_SECTIONS:
        cmd = args.gradle.split() + ["--offline", "-q", "--console=plain", *extra, f"{project}:dependencies", "--configuration", configuration]
        run = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
        if run.returncode != 0:
            raise Stop(f"Gradle failed ({run.returncode}) on {project} {configuration} {' '.join(extra)}:\n{run.stderr[-4000:]}")
        parts.append(SECTION_MARK + title + "\n" + run.stdout)
    text = "\n".join(parts)
    if args.save_report:
        Path(args.save_report).write_text(text, encoding="utf-8")
    return text


DEP_LINE = re.compile(r"^[| +\\-]*[+\\]--- (.+)$")


def parse_report(text: str) -> dict[str, set[tuple[str, str, str]]]:
    """Map each section title to the set of (group, name, version) its configuration resolved."""
    configuration_of = {title: c for title, _, c, _ in GRADLE_SECTIONS}
    result: dict[str, set[tuple[str, str, str]]] = {}
    title = None
    inside = False
    for line in text.splitlines():
        if line.startswith(SECTION_MARK):
            title, inside = line[len(SECTION_MARK):].strip(), False
            continue
        if title not in configuration_of:
            continue
        if not inside:
            if line.startswith(configuration_of[title] + " - "):
                inside = True
                result[title] = set()
            continue
        if not line.strip():
            title, inside = None, False
            continue
        m = DEP_LINE.match(line)
        if not m:
            continue
        dep = m.group(1)
        if dep.startswith("project "):
            continue
        if dep.endswith(" (c)") or dep.endswith(" (n)"):
            continue
        if "FAILED" in dep:
            raise Stop(f"Gradle could not resolve {dep} in {title}")
        dep = re.sub(r" \((?:\*|c|n)\)$", "", dep)
        if " -> " in dep:
            left, resolved = dep.split(" -> ", 1)
            parts = left.split(":")
            group, name = parts[0], parts[1]
            if ":" in resolved:
                group, name, version = resolved.split(":")[:3]
            else:
                version = resolved
        else:
            group, name, version = dep.split(":")[:3]
        result[title].add((group, name, version.strip()))
    missing = [title for title, _, _, _ in GRADLE_SECTIONS if not result.get(title)]
    if missing:
        fail_list("The dependency report holds no resolved list for", missing)
    return result


class Cache:
    def __init__(self, home: Path):
        self.base = home / "caches" / "modules-2" / "files-2.1"

    def module_dir(self, group: str, name: str, version: str) -> Path:
        return self.base / group / name / version

    def files(self, group: str, name: str, version: str) -> list[Path]:
        d = self.module_dir(group, name, version)
        return sorted(p for p in d.glob("*/*") if p.is_file()) if d.is_dir() else []

    def pom(self, group: str, name: str, version: str) -> Path | None:
        for p in self.files(group, name, version):
            if p.name == f"{name}-{version}.pom":
                return p
        return None

    def archives(self, group: str, name: str, version: str) -> list[Path]:
        """The module's jar, aar or klib files (never a sources or javadoc jar)."""
        return [p for p in self.files(group, name, version)
                if p.suffix in (".jar", ".aar", ".klib") and not p.name.endswith(("-sources.jar", "-javadoc.jar"))]


def _tag(el) -> str:
    return el.tag.rsplit("}", 1)[-1]


def _child(el, name):
    for c in el:
        if _tag(c) == name:
            return c
    return None


def _text(el, name) -> str:
    c = _child(el, name)
    return (c.text or "").strip() if c is not None else ""


def _parent(root) -> tuple[str, str, str] | None:
    parent = _child(root, "parent")
    if parent is None:
        return None
    return _text(parent, "groupId"), _text(parent, "artifactId"), _text(parent, "version")


def _pom_root(cache: Cache, group: str, name: str, version: str, trail: list[str]):
    pom = cache.pom(group, name, version)
    if pom is None:
        raise Stop(f"{group}:{name}:{version} (reached by {' <- '.join(trail) or 'the classpath'})")
    return ET.parse(pom).getroot()


def pom_licences(cache: Cache, group: str, name: str, version: str, trail: list[str]) -> list[tuple[str, str]]:
    """The (name, url) licence pairs of a module's POM, or of the nearest parent that names some."""
    root = _pom_root(cache, group, name, version, trail)
    lic = _child(root, "licenses")
    pairs = []
    if lic is not None:
        for l in lic:
            if _tag(l) == "license":
                pairs.append((_text(l, "name"), _text(l, "url")))
    if pairs:
        return pairs
    parent = _parent(root)
    if parent is None:
        return []
    return pom_licences(cache, *parent, trail + [f"{group}:{name}:{version}"])


def pom_value(cache: Cache, group: str, name: str, version: str, path: tuple[str, ...], trail: list[str]) -> str:
    """A value of a module's POM (such as scm/url), or of the nearest parent that states it."""
    root = _pom_root(cache, group, name, version, trail)
    el = root
    for step in path:
        el = _child(el, step) if el is not None else None
    if el is not None and (el.text or "").strip():
        return el.text.strip()
    parent = _parent(root)
    if parent is None:
        return ""
    return pom_value(cache, *parent, path, trail + [f"{group}:{name}:{version}"])


def pom_holders(cache: Cache, group: str, name: str, version: str, trail: list[str]) -> list[str]:
    """The developers and organization a module's POM (or the nearest parent that names some)
    names, by name only."""
    root = _pom_root(cache, group, name, version, trail)
    names = []
    devs = _child(root, "developers")
    for dev in (devs if devs is not None else []):
        if _tag(dev) == "developer":
            names += [_text(dev, "name"), _text(dev, "organization")]
    org = _child(root, "organization")
    if org is not None:
        names.append(_text(org, "name"))
    names = list(dict.fromkeys(x for x in names if x))
    if names:
        return names
    parent = _parent(root)
    if parent is None:
        return []
    return pom_holders(cache, *parent, trail + [f"{group}:{name}:{version}"])


def is_bom(root) -> bool:
    """A platform POM: it pins the versions of other modules and ships nothing itself."""
    return _text(root, "packaging") == "pom" and _child(root, "dependencyManagement") is not None and _child(root, "dependencies") is None


def spdx_of(pair: tuple[str, str]) -> str | None:
    name, url = pair
    key = re.sub(r"\s+", " ", name).strip().lower()
    if key in POM_LICENCES:
        return POM_LICENCES[key]
    u = url.strip().lower().rstrip("/")
    return POM_LICENCE_URLS.get(u)


def archive_licence_texts(path: Path) -> list[tuple[str, str]]:
    """Licence files inside a jar, an aar (and the classes.jar within it) or a klib."""
    found = []
    try:
        with zipfile.ZipFile(path) as z:
            for info in sorted(z.infolist(), key=lambda i: i.filename):
                base = info.filename
                top = "/" not in base or (base.startswith("META-INF/") and base.count("/") == 1)
                if top and LICENCE_FILE.match(base.rsplit("/", 1)[-1]):
                    if info.file_size < 200_000:
                        found.append((base, z.read(info).decode("utf-8", "replace")))
                if base == "classes.jar":
                    inner = z.read(info)
                    with zipfile.ZipFile(io.BytesIO(inner)) as cj:
                        for ii in sorted(cj.infolist(), key=lambda i: i.filename):
                            if LICENCE_FILE.match(ii.filename) and ii.file_size < 200_000:
                                found.append((ii.filename, cj.read(ii).decode("utf-8", "replace")))
    except (zipfile.BadZipFile, OSError):
        pass
    return found


def add_module(n: Notices, cache: Cache, title: str, group: str, name: str, version: str) -> None:
    """One row for a resolved module, and rows for what its archives carry that its POM does not name."""
    coord = f"{group}:{name}:{version}"
    try:
        root = _pom_root(cache, group, name, version, [])
        archives = cache.archives(group, name, version)
        if is_bom(root) and not archives:
            return
        pairs = pom_licences(cache, group, name, version, [])
    except Stop as e:
        n.problem(NO_POM, str(e))
        return
    if not pairs:
        n.problem(UNLICENSED, coord)
        return
    ids = []
    for pair in pairs:
        sid = spdx_of(pair)
        pinned = POM_PINNED.get((f"{group}:{name}", pair[0], pair[1]))
        if pinned is not None:
            sid, label, key = pinned
            text = pinned_text(key)
            n.sources.append((sid, f"{coord} {label}", text))
            n.keep_file(coord, label, text)
        if sid is None:
            n.problem(UNKNOWN, f"{coord}: name={pair[0]!r} url={pair[1]!r}")
        elif sid not in ids:
            ids.append(sid)
    if not ids:
        return
    own = [t for a in archives for t in archive_licence_texts(a)]
    for label, text in own:
        n.keep_file(coord, label, text)
        for sid in ids:
            n.sources.append((sid, f"{coord} {label}", text))
    if len(ids) == 1:
        licence = ids[0]
    else:
        # Several licences: the user's choice only where the module's own licence file says so.
        licence = (" OR " if any(choice_stated(t) for _, t in own) else " AND ").join(sorted(ids))
    lines = []
    if coord not in n.files:
        # No licence file of its own: the licence's text is written with no holder's name, and the
        # holders are the ones the package itself names.
        try:
            holders = pom_holders(cache, group, name, version, [])
        except Stop as e:
            n.problem(NO_POM, str(e))
            holders = []
        if holders:
            lines.append("Copyright holders as named by the package: " + ", ".join(holders))
    if "MPL-2.0" in ids:
        try:
            url = pom_value(cache, group, name, version, ("scm", "url"), [])
        except Stop as e:
            n.problem(NO_POM, str(e))
            url = ""
        if url:
            lines.append(f"Source: {url}")
        else:
            n.problem(NO_SOURCE, coord)
    n.row(title, 0, coord, licence, lines)
    add_embedded(n, title, f"{group}:{name}", coord, archives)
    if f"{group}:{name}" == ICU_RUNTIME:
        add_icu_row(n, title, coord, coord, archives)


def add_embedded(n: Notices, title: str, module: str, coord: str, archives: list[Path]) -> None:
    for path in archives:
        try:
            with zipfile.ZipFile(path) as z:
                names = sorted(i.filename for i in z.infolist())
                for pattern, member, row_name, licence, key in EMBEDDED:
                    if not fnmatch.fnmatchcase(module, pattern):
                        continue
                    if not any(re.search(member, m) for m in names):
                        continue
                    add_pinned_row(n, title, row_name.format(coord=coord), licence, key)
                for m in names:
                    if not PSL_COPY.search(m):
                        continue
                    name = f"Public Suffix List ({m.rsplit('/', 1)[-1]}), inside {coord}"
                    notice = m.rsplit("/", 1)[0] + "/NOTICE" if "/" in m else "NOTICE"
                    text = z.read(notice).decode("utf-8", "replace") if notice in names else ""
                    source = PSL_SOURCE.search(text)
                    if source is None:
                        n.problem(NO_SOURCE, f"{name}: no NOTICE beside it names where the list comes from")
                        continue
                    n.row(title, 1, name, "MPL-2.0", [f"Source: {source.group(0)}"])
                    n.keep_file(name, "NOTICE", text)
        except (zipfile.BadZipFile, OSError):
            continue


def add_pinned_row(n: Notices, title: str, name: str, licence: str, key: str) -> None:
    """A row whose licence text is one of the texts kept in scripts/."""
    text = pinned_text(key)
    n.row(title, 1, name, licence)
    n.keep_file(name, "LICENSE", text)
    n.sources.append((licence, name, text))


_icu_seen: dict[str, bool] = {}


def holds_icu_74(archives: list[Path]) -> bool:
    """True when skiko's native library inside one of these archives names ICU's data icudt74l."""
    for path in archives:
        key = str(path)
        if key not in _icu_seen:
            _icu_seen[key] = False
            try:
                with zipfile.ZipFile(path) as z:
                    for info in z.infolist():
                        if not SKIKO_LIBRARY.match(info.filename):
                            continue
                        tail = b""
                        with z.open(info) as f:
                            while chunk := f.read(1 << 16):
                                if ICU_MARKER in tail + chunk:
                                    _icu_seen[key] = True
                                    break
                                tail = chunk[-(len(ICU_MARKER) - 1):]
                        if _icu_seen[key]:
                            break
            except (zipfile.BadZipFile, OSError):
                pass
        if _icu_seen[key]:
            return True
    return False


def add_icu_row(n: Notices, title: str, coord: str, linux_coord: str, linux_archives: list[Path]) -> None:
    """The ICU data row of a skiko runtime, pinned to the kept ICU 74 text, once the Linux runtime's
    library is seen to carry ICU 74."""
    if not holds_icu_74(linux_archives):
        n.problem(PINS, f"{linux_coord}: its native library no longer names ICU's data {ICU_MARKER.decode()}; scripts/icu-LICENSE.txt is ICU 74's")
        return
    add_pinned_row(n, title, ICU_ROW.format(coord=coord), "Unicode-3.0", "icu")


def add_windows_desktop(n: Notices, cache: Cache, linux_modules: set[tuple[str, str, str]]) -> None:
    """The Windows MSI's rows, made from the modules the Linux desktop build resolved: a module
    shared by both systems is written as it is, and each *-linux-x64 artifact as its *-windows-x64
    counterpart at the same version, with what the Linux archive carries inside it."""
    n.rows.setdefault(WINDOWS_SECTION, [])
    linux_rows = {r[1]: r[2] for r in n.rows.get(LINUX_SECTION, [])}
    for group, name, version in sorted(linux_modules):
        coord = f"{group}:{name}:{version}"
        system = SYSTEM_ARTIFACT.search(name)
        if system and system.group(0) != LINUX_SUFFIX:
            n.problem(OTHER_TARGET, f"{coord}: built for {system.group(0)[1:]}; the desktop notices are made from a Linux x64 build's classpath only, and the Windows x64 rows by name from it")
            continue
        if not name.endswith(LINUX_SUFFIX):
            add_module(n, cache, WINDOWS_SECTION, group, name, version)
            continue
        if coord not in linux_rows:
            continue  # left out of the Linux section too, which says why
        if linux_rows[coord] != WINDOWS_LICENCE:
            n.problem(PINS, f"{coord} is {linux_rows[coord]}; its Windows counterpart is written as {WINDOWS_LICENCE}")
            continue
        windows_name = name[: -len(LINUX_SUFFIX)] + WINDOWS_SUFFIX
        windows_coord = f"{group}:{windows_name}:{version}"
        linux_lines = next(r[3] for r in n.rows[LINUX_SECTION] if r[1] == coord)
        n.row(WINDOWS_SECTION, 0, windows_coord, WINDOWS_LICENCE, linux_lines)
        archives = cache.archives(group, name, version)
        add_embedded(n, WINDOWS_SECTION, f"{group}:{name}", windows_coord, archives)
        if f"{group}:{name}" == ICU_RUNTIME:
            add_icu_row(n, WINDOWS_SECTION, windows_coord, coord, archives)


def add_java_runtime(n: Notices, title: str) -> None:
    """The desktop installers carry a Java runtime made by jlink from the packaging machine's JDK."""
    name = "Java runtime (OpenJDK), made by jlink and built into the installer"
    n.row(title, 1, name, "GPL-2.0-only WITH Classpath-exception-2.0",
          ["The runtime's own legal notices ship inside the installed runtime, in its legal folder."])
    for label, key in (("LICENSE", "openjdk"), ("ASSEMBLY_EXCEPTION", "openjdk-assembly"), ("ADDITIONAL_LICENSE_INFO", "openjdk-additional")):
        text = pinned_text(key)
        n.keep_file(name, label, text)
        if key == "openjdk":
            n.sources.append(("GPL-2.0-only", name, text))
            n.sources.append(("Classpath-exception-2.0", name, text))


def add_ios_libsodium(n: Notices, title: str) -> None:
    """core's iPhone framework links libsodium, built from a pinned release tarball."""
    core = (ROOT / "core" / "build.gradle.kts").read_text(encoding="utf-8")
    if 'cinterops.create("sodium")' not in core:
        return
    script = (ROOT / "scripts" / "ci" / "build-libsodium-ios.sh").read_text(encoding="utf-8")
    version = re.search(r"^VERSION=(\S+)$", script, re.M)
    sha = re.search(r"^SHA256=(\S+)$", script, re.M)
    pinned = (version.group(1) if version else "", sha.group(1) if sha else "")
    if pinned != LIBSODIUM_RELEASE:
        n.problem(PINS, f"scripts/ci/build-libsodium-ios.sh builds libsodium {pinned[0]} ({pinned[1]}); scripts/libsodium-LICENSE.txt is from {LIBSODIUM_RELEASE[0]}")
        return
    name = f"libsodium {pinned[0]}, linked into the iPhone framework"
    text = pinned_text("libsodium")
    n.row(title, 1, name, "ISC")
    n.keep_file(name, "LICENSE", text)
    n.sources.append(("ISC", name, text))


# ---------------------------------------------------------------- npm

def npm_entries(folder: str) -> list[dict]:
    lock = json.loads((ROOT / folder / "package-lock.json").read_text(encoding="utf-8"))
    out = []
    problems = []
    for key, entry in sorted(lock.get("packages", {}).items()):
        if not key or entry.get("dev") or entry.get("link"):
            continue
        name = entry.get("name") or key.rsplit("node_modules/", 1)[-1]
        path = ROOT / folder / key
        licence = entry.get("license")
        if not licence and (path / "package.json").is_file():
            licence = json.loads((path / "package.json").read_text(encoding="utf-8")).get("license")
        if isinstance(licence, dict):
            licence = licence.get("type")
        if not licence:
            problems.append(f"{folder}: {name}@{entry.get('version')} states no licence")
            continue
        texts = []
        if path.is_dir():
            for f in sorted(path.iterdir()):
                if f.is_file() and LICENCE_FILE.match(f.name):
                    texts.append((f.name, f.read_text(encoding="utf-8", errors="replace")))
        out.append({"name": name, "version": entry["version"], "licence": licence, "texts": texts})
    if problems:
        fail_list("Packages with no licence offline", problems)
    return out


def spdx_ids(expression: str) -> list[str]:
    # A licence named in words holds spaces: it is taken whole before the rest is split.
    named = [name for name in NAMED_LICENCES if name in expression]
    for name in named:
        expression = expression.replace(name, " ")
    tokens = re.split(r"[\s()]+", expression)
    return named + [t for t in tokens if t and t.upper() not in ("OR", "AND", "WITH")]


# ---------------------------------------------------------------- PSL

def psl_notice() -> tuple[str, str]:
    raw = PSL_DAT.read_text(encoding="utf-8")
    version = next((l.split("VERSION:", 1)[1].strip() for l in raw.splitlines() if "VERSION:" in l), "unknown")
    notice = []
    for line in raw.splitlines():
        if not line.startswith("//"):
            break
        notice.append(line[2:].strip())
    return version, "\n".join(notice).strip()


# ---------------------------------------------------------------- assembly

def text_groups(generic: dict[str, tuple[str, str]], files: dict[str, list[tuple[str, str]]]) -> list[tuple[list[str], list[str], str]]:
    """Every distinct text once: (licence ids it is the text of, "name (file)" of each row whose own
    licence file it is, the text). Licence texts come first, in id order, then the rows' files."""
    groups: dict[str, tuple[list[str], list[str], str]] = {}
    for sid in sorted(generic):
        text = generic[sid][1]
        groups.setdefault(flat(text), ([], [], clean_text(text)))[0].append(sid)
    for name in sorted(files):
        for label, text in files[name]:
            entry = f"{name} ({label})"
            owners = groups.setdefault(flat(text), ([], [], clean_text(text)))[1]
            if entry not in owners:
                owners.append(entry)
    return list(groups.values())


def fallback_sources():
    """Sources for a licence text no shipped package carries: the licence files of every package
    installed in the tree's node_modules folders."""
    for folder in ("web", "extension"):
        nm = ROOT / folder / "node_modules"
        if not nm.is_dir():
            continue
        for pkg in sorted(nm.glob("*")) + sorted(nm.glob("@*/*")):
            if pkg.is_dir():
                for f in sorted(pkg.iterdir()):
                    if f.is_file() and LICENCE_FILE.match(f.name):
                        yield f"{folder}/node_modules/{pkg.relative_to(nm)}/{f.name}", f.read_text(encoding="utf-8", errors="replace")


def without_holders(sid: str, text: str) -> str:
    """The licence text from its first line on that the licence's own words need, when the lines
    before it name who holds the rights; otherwise the text as it is."""
    lines = text.replace("\r\n", "\n").split("\n")
    start = 0
    while start + 1 < len(lines) and text_matches(sid, "\n".join(lines[start + 1:])):
        start += 1
    if any(HOLDER_LINE.search(line) for line in lines[:start]):
        return "\n".join(lines[start:])
    return text


def licence_texts(n: Notices) -> tuple[dict[str, tuple[str, str]], list[str], list[str]]:
    """The full text of every licence the rows name: ({licence id: (where from, text)}, licence ids
    with no way to recognise their text, licence ids whose text is nowhere offline). A licence that
    a row with no licence file of its own names is written without the holders of the package the
    text was taken from."""
    needed = {"MPL-2.0"}
    bare = set()
    for rows in n.rows.values():
        for _, name, lic, _ in rows:
            needed.update(spdx_ids(lic))
            if name not in n.files:
                bare.update(spdx_ids(lic))
    texts: dict[str, tuple[str, str]] = {}
    no_marker = sorted(sid for sid in needed if sid not in TEXT_MARKERS)
    for sid in sorted(needed - set(no_marker)):
        for s, label, text in n.sources:
            if s == sid and text_matches(sid, text):
                texts[sid] = (label, text)
                break
        else:
            for label, text in fallback_sources():
                if text_matches(sid, text):
                    texts[sid] = (label, text)
                    break
        if sid in texts and sid in bare:
            label, text = texts[sid]
            texts[sid] = (label, without_holders(sid, text))
    missing = sorted(sid for sid in needed if sid not in texts and sid not in no_marker)
    return texts, no_marker, missing


def build(args) -> str:
    home = Path(args.gradle_home or os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
    cache = Cache(home)
    report = parse_report(gradle_report(args))

    n = Notices()
    for title, _, _, _ in GRADLE_SECTIONS:
        n.rows.setdefault(title, [])
        for group, name, version in sorted(report[title]):
            add_module(n, cache, title, group, name, version)
    add_windows_desktop(n, cache, report[LINUX_SECTION])
    for title in DESKTOP_SECTIONS:
        add_java_runtime(n, title)
    add_ios_libsodium(n, IPHONE_SECTION)

    for title, folder in NPM_SECTIONS:
        n.rows.setdefault(title, [])
        for e in npm_entries(folder):
            ident = f"{e['name']}@{e['version']}"
            n.row(title, 2, ident, e["licence"])
            if folder == "extension":
                n.row(IPHONE_SECTION, 2, ident, e["licence"])
            for label, text in e["texts"]:
                n.keep_file(ident, label, text)
                for sid in spdx_ids(e["licence"]):
                    n.sources.append((sid, ident, text))

    psl_version, psl_text = psl_notice()
    texts, no_marker, missing = licence_texts(n)
    # Every problem is gathered first, so that one run lists all of them.
    stops = sorted(n.problems.items())
    if no_marker:
        stops.append(("Licences with no known way to recognise their text", no_marker))
    if missing:
        stops.append(("Licences whose full text is nowhere offline", missing))
    if stops:
        raise Stop("\n".join(t + ":\n" + "\n".join("  " + i for i in sorted(set(items))) for t, items in stops))

    out = []
    out.append("Open-source notices of andvari")
    out.append("GENERATED by scripts/gen-notices.py from the resolved dependencies and the package locks — DO NOT EDIT.")
    out.append("")
    for title in SECTION_ORDER:
        out.append(f"== {title} ==")
        for name, licence, lines in n.sections[title]:
            out.append(f"{name}  {licence}")
            out += [f"  {line}" for line in lines]
        out.append("")
    out.append("== Public Suffix List ==")
    out.append(f"Public Suffix List {psl_version}  MPL-2.0")
    out.append(psl_text)
    out.append("Source: spec/psl/ in the public repository")
    out.append("")
    groups = text_groups(texts, n.files)
    out.append("== Licence texts ==")
    for ids, owners, text in groups:
        if ids:
            out.append(f"--- {', '.join(ids)} ---")
            if owners:
                out.append("Licence file of: " + "; ".join(owners))
            out.append(text)
            out.append("")
    out.append("== Licence files of the packages ==")
    for ids, owners, text in groups:
        if not ids:
            out.append(f"--- {'; '.join(owners)} ---")
            out.append(text)
            out.append("")
    return "\n".join(out).rstrip("\n") + "\n"


def main(argv: list[str]) -> int:
    import argparse
    ap = argparse.ArgumentParser(description="Generate assets/notices/NOTICES.txt")
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--gradle", default="./gradlew")
    ap.add_argument("--gradle-home")
    ap.add_argument("--report")
    ap.add_argument("--save-report")
    args = ap.parse_args(argv)
    try:
        text = build(args)
    except Stop as e:
        print(f"STOP: {e}", file=sys.stderr)
        return 2
    if args.check:
        current = OUT.read_bytes() if OUT.is_file() else b""
        if current != text.encode("utf-8"):
            print(f"FAIL: {OUT.relative_to(ROOT)} differs from what scripts/gen-notices.py makes; run it and commit the result", file=sys.stderr)
            return 1
        print(f"OK {OUT.relative_to(ROOT)} matches")
        return 0
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(text.encode("utf-8"))
    print(f"wrote {OUT.relative_to(ROOT)} ({len(text.encode('utf-8'))} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
