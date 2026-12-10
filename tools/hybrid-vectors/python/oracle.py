"""The independent oracle of the hybrid seal (spec 01 section 6.8): writes
spec/test-vectors/hybrid-seal.json.

Run only as:
  python3 -I oracle.py --proof-summary <summary json written by prove.py>
      --mlkem-vectors <spec/test-vectors/ml-kem-768.json> --out <spec/test-vectors/hybrid-seal.json>

It uses the Python standard library and pyca/cryptography only: no libsodium,
no noble, no Bouncy Castle and nothing of the Kotlin reference. It writes no row
unless prove.py passed on exactly these source files. Every input is derived
from a fixed text, so the file comes out the same, byte for byte, on every run.
Before it writes, it opens every open row with its own opener and compares the
outcome with the row's expectation.
"""

import argparse
import hashlib
import json
import os
import platform
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import cryptography  # noqa: E402
from cryptography.hazmat.backends.openssl import backend  # noqa: E402

import hkdf_x25519  # noqa: E402
import hybridseal  # noqa: E402
import mlkem768  # noqa: E402
import prove  # noqa: E402
import xchacha  # noqa: E402

SOURCE_DIR = "tools/hybrid-vectors/python/"
PREFIX = b"andvari/v2 hybrid-seal vectors|"
SIZES = ("typical", "empty", "largest")
TYPICAL_BYTES = 48
# The largest plaintext each purpose allows (spec 01 section 6.9): grant and
# device-link-outer by their caps; the recovery copy and the answer at an
# address of 254 octets (E = 339).
LARGEST = {"grant": 1526, "recovery-copy": 746, "recovery-answer": 816, "device-link-outer": 1001}
LARGEST_BLOB = {"grant": 2663, "recovery-copy": 1883, "recovery-answer": 1953, "device-link-outer": 2138}
RECIPIENTS = ("r0", "r1")
IDS_TRIED = (0x00, 0x01, 0x03, 0x80, 0xFF)
FIXED_INFO_BYTES = 1215


def derive(kind, name, length=None):
    data = PREFIX + kind.encode("ascii") + b"|" + name.encode("ascii")
    if kind == "kemSeed":
        return hashlib.sha512(data).digest()
    if kind == "plaintext":
        return hashlib.shake_256(data).digest(length) if length else b""
    return hashlib.sha256(data).digest()


def hx(b):
    return b.hex()


def flip(blob, index):
    b = bytearray(blob)
    b[index] ^= 0x01
    return bytes(b)


def need(ok, what):
    if not ok:
        raise SystemExit("oracle self-check failed: " + what)


def first_byte_verdict(b):
    if len(b) == 0:
        return "needs_newer_andvari"
    if b[0] == hybridseal.OLD_ID:
        return "old_seal"
    if b[0] == hybridseal.ID:
        return "unopenable"
    return "needs_newer_andvari"


def main():
    ap = argparse.ArgumentParser()
    for name in ("proof-summary", "mlkem-vectors", "out"):
        ap.add_argument("--" + name, required=True)
    a = ap.parse_args()

    sources = prove.source_hashes()
    with open(a.proof_summary, encoding="utf-8") as f:
        proof = json.load(f)
    need(proof.get("allPassed") is True and proof.get("checksFailed") == 0, "the proof did not pass")
    need(proof.get("sources") == sources, "the proof was made on other source files than these")
    need(proof.get("python") == platform.python_version() and proof.get("cryptography") == cryptography.__version__
         and proof.get("openssl") == backend.openssl_version_text(), "the proof ran under other versions")

    with open(a.mlkem_vectors, encoding="utf-8") as f:
        small_order = [bytes.fromhex(r["pk"]) for r in json.load(f)["refusals"]["x25519"]]
    need(len(small_order) == 7, "seven points of small order")

    # Recipients.
    recipients = {}
    for r in RECIPIENTS:
        sk_x = derive("skX", r)
        kem_seed = derive("kemSeed", r)
        ek, dk = mlkem768.keygen_from_seed(kem_seed)
        recipients[r] = {"name": r, "skX": sk_x, "pkX": hkdf_x25519.x25519(sk_x, hkdf_x25519.BASE_POINT),
                         "kemSeed": kem_seed, "ek": ek, "dk": dk, "ekSha256": hybridseal.sha256(ek)}

    # Seal rows.
    seals = []
    index = 0
    for purpose in hybridseal.PURPOSES:
        for size in SIZES:
            name = "%s %s" % (purpose, size)
            rc = recipients[RECIPIENTS[index % len(RECIPIENTS)]]
            index += 1
            length = {"typical": TYPICAL_BYTES, "empty": 0, "largest": LARGEST[purpose]}[size]
            plaintext = derive("plaintext", name, length)
            need(plaintext == b"" or any(plaintext), name + ": plaintext not all zero")
            eph_secret = derive("eph", name)
            m = derive("m", name)
            d = hybridseal.seal_detail(purpose, rc["pkX"], rc["ek"], rc["ekSha256"], plaintext, eph_secret, m)
            need(len(d["blob"]) == len(plaintext) + hybridseal.OVERHEAD, name + ": blob length")
            need(len(d["info"]) == FIXED_INFO_BYTES + len(purpose), name + ": info length")
            need(d["ikm"] == d["ssK"] + d["ssX"] and d["key"] + d["nonce"] == d["okm"], name + ": ikm and okm")
            if size == "largest":
                need(len(d["blob"]) == LARGEST_BLOB[purpose], name + ": the largest blob of spec 01 section 6.9")
            seals.append({"name": name, "purpose": purpose, "size": size, "recipient": rc["name"],
                          "ephPriv": eph_secret, "m": m, "plaintext": plaintext, **d})
    by_name = {s["name"]: s for s in seals}

    # Open rows.
    opens = []

    def add(name, case, row, purpose, blob, expect, keys=None):
        rname = row["recipient"]
        k = keys or {"skX": rname, "pkX": rname, "dk": rname, "ek": rname}
        o = {"name": name, "case": case, "from": row["name"], "purpose": purpose,
             "keys": {x: k[x] for x in ("skX", "pkX", "dk", "ek")}, "blob": blob, "expect": expect}
        if expect == "opens":
            o["plaintext"] = row["plaintext"]
        opens.append(o)

    def other_purpose(p):
        ps = hybridseal.PURPOSES
        return ps[(ps.index(p) + 1) % len(ps)]

    def other_recipient(row):
        return next(r for r in RECIPIENTS if r != row["recipient"])

    def rebuilt(row, ad=None, info_purpose=None):
        rc = recipients[row["recipient"]]
        if info_purpose is None:
            key, nonce = row["key"], row["nonce"]
        else:
            info = hybridseal.info_bytes(row["ct"], row["eph"], rc["ek"], rc["pkX"], info_purpose)
            _, key, nonce = hybridseal.key_and_nonce(row["ikm"], info)
        ad = hybridseal.ad_bytes(row["purpose"]) if ad is None else ad
        return bytes([hybridseal.ID]) + row["eph"] + row["ct"] + xchacha.encrypt(key, nonce, ad, row["plaintext"])

    ct_at = 1 + hybridseal.EPH_BYTES
    aead_at = ct_at + mlkem768.CT_BYTES

    for s in seals:
        add(s["name"] + " opens", "opens", s, s["purpose"], s["blob"], "opens")
    for p in hybridseal.PURPOSES:
        t = by_name[p + " typical"]
        q = other_purpose(p)
        add(t["name"] + " opened as " + q, "other-purpose", t, q, t["blob"], "unopenable")
        add(t["name"] + " tag bit flipped", "flip-tag", t, p, flip(t["blob"], len(t["blob"]) - 1), "unopenable")
        add(t["name"] + " first ct byte flipped", "flip-ct-first", t, p, flip(t["blob"], ct_at), "unopenable")
        add(t["name"] + " AEAD under AD 01 purpose", "ad-id-01", t, p,
            rebuilt(t, ad=hybridseal.ad_bytes(p, hybridseal.OLD_ID)), "unopenable")

    g = by_name["grant typical"]
    p = g["purpose"]
    q = other_purpose(p)
    for i in IDS_TRIED:
        b = bytes([i]) + g["blob"][1:]
        add("%s id %02x" % (g["name"], i), "id", g, p, b, "old_seal" if i == hybridseal.OLD_ID else "needs_newer_andvari")
    add(g["name"] + " empty blob", "empty", g, p, b"", "needs_newer_andvari")
    add(g["name"] + " without its id", "without-id", g, p, g["blob"][1:], first_byte_verdict(g["blob"][1:]))
    add(g["name"] + " last byte removed", "truncated", g, p, g["blob"][:-1], "unopenable")
    add(g["name"] + " one zero byte appended", "extended", g, p, g["blob"] + b"\x00", "unopenable")
    e = by_name["grant empty"]
    add(e["name"] + " first 1136 bytes", "below-minimum", e, p, e["blob"][:hybridseal.MIN_BLOB_BYTES - 1], "unopenable")
    add(g["name"] + " eph bit flipped", "flip-eph", g, p, flip(g["blob"], 1), "unopenable")
    add(g["name"] + " last ct byte flipped", "flip-ct-last", g, p, flip(g["blob"], aead_at - 1), "unopenable")
    add(g["name"] + " AEAD body bit flipped", "flip-aead-body", g, p, flip(g["blob"], aead_at), "unopenable")
    for n, point in enumerate(small_order):
        add("%s eph of small order %d" % (g["name"], n), "small-order-eph", g, p,
            bytes([hybridseal.ID]) + point + g["blob"][ct_at:], "unopenable")
    add(g["name"] + " AEAD under AD purpose only", "ad-without-id", g, p, rebuilt(g, ad=p.encode("ascii")), "unopenable")
    add(g["name"] + " AEAD under AD 02 " + q, "ad-other-purpose", g, p, rebuilt(g, ad=hybridseal.ad_bytes(q)), "unopenable")
    add(g["name"] + " key and nonce from the info of " + q, "info-other-purpose", g, p, rebuilt(g, info_purpose=q), "unopenable")
    o = other_recipient(g)
    r = g["recipient"]
    add(g["name"] + " opened by " + o, "other-recipient", g, p, g["blob"], "unopenable",
        {"skX": o, "pkX": o, "dk": o, "ek": o})
    add(g["name"] + " skX of " + o, "x25519-only-other", g, p, g["blob"], "unopenable",
        {"skX": o, "pkX": r, "dk": r, "ek": r})
    add(g["name"] + " dk of " + o, "mlkem-only-other", g, p, g["blob"], "unopenable",
        {"skX": r, "pkX": r, "dk": o, "ek": r})
    f = by_name["grant largest"]
    add(g["name"] + " ct of " + f["name"], "foreign-ct", g, p,
        g["blob"][:ct_at] + f["ct"] + g["blob"][aead_at:], "unopenable")

    # Self-check: the oracle's own opener gives each row's outcome.
    need(len({o["name"] for o in opens}) == len(opens), "open row names are unique")
    for o in opens:
        k = o["keys"]
        verdict, pt = hybridseal.open_blob(o["purpose"], recipients[k["skX"]]["skX"], recipients[k["pkX"]]["pkX"],
                                           recipients[k["dk"]]["dk"], recipients[k["ek"]]["ek"], o["blob"])
        need(verdict == o["expect"], "%s: %s, expected %s" % (o["name"], verdict, o["expect"]))
        if verdict == "opens":
            need(pt == o["plaintext"], o["name"] + ": plaintext")

    names = {"mlkem": "mlkem768.py", "xchacha": "xchacha.py", "kdf": "hkdf_x25519.py"}
    openssl = backend.openssl_version_text()
    out = {
        "about": ("The hybrid seal of spec 01 section 6.8 (id 0x02, X25519 + ML-KEM-768) with a fixed ephemeral X25519 "
                  "secret and a fixed ML-KEM message (a test seam only: no shipped sealer takes either), with every "
                  "intermediate, for each purpose and a typical (48-byte), an empty and the largest plaintext the purpose "
                  "allows; and open rows for each refusal, each with the outcome every reader must give. Written by the "
                  "independent oracle in tools/hybrid-vectors/python (oracle.py), never from an engine under test. "
                  "Inputs are derived so the file can be written again bit for bit, with P = ASCII(\"andvari/v2 "
                  "hybrid-seal vectors|\"): ephPriv = SHA-256(P || \"eph|\" || name), m = SHA-256(P || \"m|\" || name), "
                  "skX = SHA-256(P || \"skX|\" || recipient), kemSeed = SHA-512(P || \"kemSeed|\" || recipient), "
                  "plaintext = SHAKE-256(P || \"plaintext|\" || name, length); the open rows are made from the seal rows "
                  "as their case names. Every binary value is lowercase hex; info is the hex of the raw info bytes."),
        "spec": "spec 01 §6.7, §6.8",
        "label": hybridseal.LABEL.decode("ascii"),
        "oracle": {
            "description": ("Python 3 standard library and pyca/cryptography only (no libsodium or PyNaCl, no noble, no "
                            "Bouncy Castle, nothing of the Kotlin reference): ML-KEM-768 is a pure-Python port of FIPS 203 "
                            "(KeyGen_internal, Encaps_internal with a given m, Decaps_internal with implicit rejection, the "
                            "section 7.2 and 7.3 input checks) on hashlib's SHA3 and SHAKE; XChaCha20-Poly1305 is its own "
                            "HChaCha20 with pyca's ChaCha20Poly1305; X25519 is pyca's; HKDF-SHA-256 is built on hmac and "
                            "hashlib. Before any row is written, prove.py reproduced every known answer listed in provenOn "
                            "(%d checks, 0 failed) on these same source files, and the oracle opened every open row itself "
                            "and found each row's outcome." % proof["checksPassed"]),
            "python": "CPython " + platform.python_version(),
            "cryptography": cryptography.__version__,
            "openssl": openssl,
            "mlkem": "pure-Python FIPS 203 ML-KEM-768, %s%s (sha256 %s)" % (SOURCE_DIR, names["mlkem"], sources[names["mlkem"]]),
            "xchacha": "HChaCha20 of %s%s (sha256 %s) + ChaCha20Poly1305 (RFC 8439) of pyca/cryptography %s (%s), nonce 00000000 || nonce[16..24)"
                       % (SOURCE_DIR, names["xchacha"], sources[names["xchacha"]], cryptography.__version__, openssl),
            "x25519": "X25519PrivateKey and X25519PublicKey of pyca/cryptography %s (%s), through %s%s (sha256 %s)"
                      % (cryptography.__version__, openssl, SOURCE_DIR, names["kdf"], sources[names["kdf"]]),
            "hkdf": "HKDF-SHA-256 of %s%s (sha256 %s), on Python's hmac and hashlib" % (SOURCE_DIR, names["kdf"], sources[names["kdf"]]),
            "sources": {SOURCE_DIR + n: sources[n] for n in sorted(sources)},
            "provenOn": proof["provenOn"],
        },
        "recipients": [
            {k: (hx(v) if isinstance(v, bytes) else v) for k, v in recipients[r].items()} for r in RECIPIENTS
        ],
        "seal": [],
        "open": [],
    }
    for s in seals:
        row = {}
        for key in ("name", "purpose", "size", "recipient", "ephPriv", "eph", "m", "plaintext", "ssK", "ct", "ssX",
                    "ikm", "info"):
            row[key] = hx(s[key]) if isinstance(s[key], bytes) else s[key]
        row["infoLength"] = len(s["info"])
        for key in ("okm", "key", "nonce", "ad", "aead", "blob"):
            row[key] = hx(s[key])
        row["blobLength"] = len(s["blob"])
        out["seal"].append(row)
    for o in opens:
        row = {k: (hx(v) if isinstance(v, bytes) else v) for k, v in o.items()}
        out["open"].append(row)

    with open(a.out, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
        f.write("\n")
    print("wrote %s: %d recipients, %d seal rows, %d open rows" % (a.out, len(recipients), len(seals), len(opens)))


if __name__ == "__main__":
    main()
