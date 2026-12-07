#!/usr/bin/env python3
"""Make the Android app's list of browsers that may name a web origin for a passkey request.

Reads a copy of Google's published list of privileged apps (SOURCE_URL below), fetched by a
person and handed to this script as a file; this script never fetches anything. It keeps only
the signatures marked "build": "release" (the test certificates are dropped), drops every
package left with none, and writes one asset in the shape androidx.credentials'
CallingAppInfo.getOrigin(String) takes, with a "source" header naming the list, the day the
copy was fetched and the copy's sha256 (the URL stays here and in the pin test: the app's own
files name no server but its own):

    app-android/src/main/assets/passkeys/browsers.json

The app reads that asset and nothing else; the list changes only with a release of the app.
Never edit the asset by hand: re-run this script on a new copy, then update the pinned hash in
PasskeyBrowserListPinTest (the script prints it).

    python3 -I scripts/gen-passkey-browsers.py <copy of apps.json> <fetched, YYYY-MM-DD>
    python3 -I scripts/gen-passkey-browsers.py <copy of apps.json> <fetched, YYYY-MM-DD> --check
"""

from __future__ import annotations

import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app-android/src/main/assets/passkeys/browsers.json"
SOURCE_URL = "https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json"
FINGERPRINT = re.compile(r"^[0-9A-F]{2}(:[0-9A-F]{2}){31}$")
DAY = re.compile(r"^\d{4}-\d{2}-\d{2}$")


def fail(message: str) -> None:
    print(f"gen-passkey-browsers: {message}", file=sys.stderr)
    sys.exit(1)


def build(source_bytes: bytes, fetched: str) -> bytes:
    source = json.loads(source_bytes.decode("utf-8"))
    apps = source.get("apps") if isinstance(source, dict) else None
    if not isinstance(apps, list) or not apps:
        fail("the source holds no apps array")
    kept = []
    for app in apps:
        if not isinstance(app, dict) or app.get("type") != "android":
            fail(f"an entry is not an android app: {app!r}")
        info = app.get("info")
        if not isinstance(info, dict):
            fail(f"an entry has no info object: {app!r}")
        package = info.get("package_name")
        signatures = info.get("signatures")
        if not isinstance(package, str) or not package or not isinstance(signatures, list):
            fail(f"an entry has no package name or signatures: {app!r}")
        release = []
        for signature in signatures:
            if not isinstance(signature, dict):
                fail(f"a signature of {package} is not an object")
            fingerprint = signature.get("cert_fingerprint_sha256")
            if not isinstance(fingerprint, str) or not FINGERPRINT.match(fingerprint):
                fail(f"a fingerprint of {package} is not 32 upper-case hex pairs: {fingerprint!r}")
            if signature.get("build") == "release":
                release.append({"build": "release", "cert_fingerprint_sha256": fingerprint})
        if release:
            kept.append({"type": "android", "info": {"package_name": package, "signatures": release}})
    if not kept:
        fail("no package keeps a release signature")
    out = {
        "source": {
            "list": "Google's published list of privileged apps for passkeys",
            "fetched": fetched,
            "sha256": hashlib.sha256(source_bytes).hexdigest(),
            "kept": "release signatures only; packages left with none are dropped",
        },
        "apps": kept,
    }
    return (json.dumps(out, indent=2, ensure_ascii=True) + "\n").encode("ascii")


def main(argv: list[str]) -> None:
    if len(argv) not in (3, 4) or (len(argv) == 4 and argv[3] != "--check"):
        fail("usage: gen-passkey-browsers.py <copy of apps.json> <fetched, YYYY-MM-DD> [--check]")
    source_bytes = Path(argv[1]).read_bytes()
    fetched = argv[2]
    if not DAY.match(fetched):
        fail(f"the fetched day is not YYYY-MM-DD: {fetched!r}")
    made = build(source_bytes, fetched)
    parsed = json.loads(made)
    packages = len(parsed["apps"])
    signatures = sum(len(app["info"]["signatures"]) for app in parsed["apps"])
    if len(argv) == 4:
        if not OUT.is_file() or OUT.read_bytes() != made:
            fail(f"{OUT} is not this script's output for that source")
        print(f"ok: {packages} packages, {signatures} release signatures, sha256 {hashlib.sha256(made).hexdigest()}")
        return
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_bytes(made)
    print(f"wrote {OUT.relative_to(ROOT)}: {packages} packages, {signatures} release signatures, "
          f"sha256 {hashlib.sha256(made).hexdigest()}")


if __name__ == "__main__":
    main(sys.argv)
