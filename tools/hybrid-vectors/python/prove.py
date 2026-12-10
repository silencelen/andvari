"""Proof of the oracle of tools/hybrid-vectors, run before it writes any row.

Run only as:
  python3 -I prove.py --record <RECORD.txt> --acvp-keygen <keyGen/internalProjection.json>
      --acvp-encapdecap <encapDecap/internalProjection.json> --xchacha-draft <draft-irtf-cfrg-xchacha-03.txt>
      --rfc7748 <rfc7748.txt> --rfc5869 <rfc5869.txt> --mlkem-vectors <spec/test-vectors/ml-kem-768.json>
      --log <log file> --summary <summary json>

Every input file is data: it is parsed as JSON or plain text only. Each fetched
file's SHA-256 is first compared with the record written when it was fetched.
Every known answer is taken from the named file by section (or tgId/tcId), never
typed here. The summary names the SHA-256 of every source file of the oracle as
it was proven; oracle.py refuses to write a row unless the summary passed and
those hashes still hold.
"""

import argparse
import hashlib
import json
import os
import platform
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import cryptography  # noqa: E402
from cryptography.hazmat.backends.openssl import backend  # noqa: E402

import hkdf_x25519  # noqa: E402
import mlkem768  # noqa: E402
import xchacha  # noqa: E402

SOURCE_FILES = ("hkdf_x25519.py", "hybridseal.py", "mlkem768.py", "oracle.py", "prove.py", "xchacha.py")


def sha256_file(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def source_hashes():
    return {name: sha256_file(os.path.join(HERE, name)) for name in SOURCE_FILES}


class Proof:
    def __init__(self, log_path):
        self.log = open(log_path, "w", encoding="utf-8")
        self.passed = 0
        self.failed = 0

    def say(self, text):
        self.log.write(text + "\n")
        self.log.flush()
        print(text)

    def check(self, ok, what):
        if ok:
            self.passed += 1
        else:
            self.failed += 1
            self.say("FAIL " + what)
        return ok


def read_record(record_path):
    """Maps each relative path in RECORD.txt to its sha256 (and URL), and gives the ACVP commit."""
    with open(record_path, encoding="utf-8") as f:
        lines = [l.rstrip("\n") for l in f]
    entries = {}
    commit = None
    for i, line in enumerate(lines):
        m = re.search(r"pinned commit ([0-9a-f]{40})", line)
        if m:
            commit = m.group(1)
        s = line.strip()
        if s.endswith(".json") or s.endswith(".txt"):
            url = None
            digest = None
            for nxt in lines[i + 1:i + 4]:
                mu = re.match(r"\s*URL (\S+)", nxt)
                if mu:
                    url = mu.group(1)
                md = re.search(r"sha256 ([0-9a-f]{64})", nxt)
                if md:
                    digest = md.group(1)
            if digest:
                entries[s] = {"sha256": digest, "url": url}
    return entries, commit


def verify_against_record(p, entries, record_path, path):
    rel = os.path.relpath(os.path.abspath(path), os.path.dirname(os.path.abspath(record_path)))
    digest = sha256_file(path)
    entry = entries.get(rel)
    ok = entry is not None and entry["sha256"] == digest
    p.check(ok, "sha256 of %s (%s) against RECORD.txt" % (rel, digest))
    p.say("file %s sha256 %s %s" % (rel, digest, "matches RECORD.txt" if ok else "DOES NOT MATCH RECORD.txt"))
    if not ok:
        raise SystemExit("refusing to read %s: its SHA-256 is not the recorded one" % path)
    return rel, digest, entry["url"]


def h(s):
    return bytes.fromhex(s)


# --- ACVP ------------------------------------------------------------------

def acvp_groups(path, wanted):
    with open(path, encoding="utf-8") as f:
        doc = json.load(f)
    groups = {}
    for g in doc["testGroups"]:
        if g.get("parameterSet") == "ML-KEM-768" and g["tgId"] in wanted:
            groups[g["tgId"]] = g
    return groups


def prove_acvp(p, keygen_path, encdec_path, keygen_src, encdec_src, commit):
    proven = []
    g = acvp_groups(keygen_path, {2})[2]
    ids = []
    for t in g["tests"]:
        ek, dk = mlkem768.keygen_internal(h(t["d"]), h(t["z"]))
        p.check(ek == h(t["ek"]) and dk == h(t["dk"]), "ACVP keyGen tgId 2 tcId %d" % t["tcId"])
        ids.append(t["tcId"])
    p.say("ACVP keyGen tgId 2: %d cases, tcId %d-%d" % (len(ids), min(ids), max(ids)))
    proven.append("NIST ACVP-Server %s %s (sha256 %s): ML-KEM-keyGen-FIPS203 ML-KEM-768 tgId 2, all %d cases (tcId %d-%d): KeyGen_internal(d, z) gives ek and dk"
                  % (commit, keygen_src[0], keygen_src[1], len(ids), min(ids), max(ids)))

    groups = acvp_groups(encdec_path, {2, 5, 9, 10})
    ids = []
    for t in groups[2]["tests"]:
        k, c = mlkem768.encaps_internal(h(t["ek"]), h(t["m"]))
        p.check(c == h(t["c"]) and k == h(t["k"]), "ACVP encapsulation tgId 2 tcId %d" % t["tcId"])
        p.check(mlkem768.decaps_internal(h(t["dk"]), h(t["c"])) == h(t["k"]), "ACVP tgId 2 tcId %d decapsulates" % t["tcId"])
        ids.append(t["tcId"])
    p.say("ACVP encapsulation tgId 2: %d cases, tcId %d-%d" % (len(ids), min(ids), max(ids)))
    proven.append("NIST ACVP-Server %s %s (sha256 %s): ML-KEM-encapDecap-FIPS203 ML-KEM-768 tgId 2 (encapsulation), all %d cases (tcId %d-%d): Encaps_internal(ek, m) gives c and k, and Decaps_internal(dk, c) gives k"
                  % (commit, encdec_src[0], encdec_src[1], len(ids), min(ids), max(ids)))

    ids = []
    for t in groups[5]["tests"]:
        k, rejected = mlkem768.decaps_internal_detail(h(t["dk"]), h(t["c"]))
        p.check(k == h(t["k"]), "ACVP decapsulation tgId 5 tcId %d: k" % t["tcId"])
        p.check(rejected == (not t["testPassed"]), "ACVP decapsulation tgId 5 tcId %d: implicit rejection exactly when testPassed is false" % t["tcId"])
        ids.append(t["tcId"])
    p.say("ACVP decapsulation tgId 5: %d cases, tcId %d-%d" % (len(ids), min(ids), max(ids)))
    proven.append("NIST ACVP-Server %s %s (sha256 %s): ML-KEM-768 tgId 5 (decapsulation), all %d cases (tcId %d-%d): Decaps_internal gives k, by implicit rejection exactly for the modified ciphertexts"
                  % (commit, encdec_src[0], encdec_src[1], len(ids), min(ids), max(ids)))

    ids = []
    for t in groups[9]["tests"]:
        p.check(mlkem768.dk_passes_checks(h(t["dk"])) == t["testPassed"], "ACVP decapsulationKeyCheck tgId 9 tcId %d" % t["tcId"])
        ids.append(t["tcId"])
    p.say("ACVP decapsulationKeyCheck tgId 9: %d cases, tcId %d-%d" % (len(ids), min(ids), max(ids)))
    proven.append("NIST ACVP-Server %s %s (sha256 %s): ML-KEM-768 tgId 9 (decapsulationKeyCheck), all %d cases (tcId %d-%d): the FIPS 203 section 7.3 dk check"
                  % (commit, encdec_src[0], encdec_src[1], len(ids), min(ids), max(ids)))

    ids = []
    for t in groups[10]["tests"]:
        p.check(mlkem768.ek_passes_checks(h(t["ek"])) == t["testPassed"], "ACVP encapsulationKeyCheck tgId 10 tcId %d" % t["tcId"])
        ids.append(t["tcId"])
    p.say("ACVP encapsulationKeyCheck tgId 10: %d cases, tcId %d-%d" % (len(ids), min(ids), max(ids)))
    proven.append("NIST ACVP-Server %s %s (sha256 %s): ML-KEM-768 tgId 10 (encapsulationKeyCheck), all %d cases (tcId %d-%d): the FIPS 203 section 7.2 ek check"
                  % (commit, encdec_src[0], encdec_src[1], len(ids), min(ids), max(ids)))
    return proven


# --- ml-kem-768.json ---------------------------------------------------------

def refused(fn):
    try:
        fn()
    except mlkem768.MlKemInputRefused:
        return True
    return False


def prove_mlkem_file(p, path):
    digest = sha256_file(path)
    with open(path, encoding="utf-8") as f:
        v = json.load(f)
    cases = {c["name"]: c for c in v["cases"]}
    n_rej = 0
    for c in v["cases"]:
        seed = h(c["seed"])
        ek, dk = mlkem768.keygen_from_seed(seed)
        p.check(ek == h(c["ek"]) and dk == h(c["dk"]), "ml-kem-768.json case %s: keys" % c["name"])
        p.check(dk[-32:] == seed[32:], "ml-kem-768.json case %s: dk ends with z" % c["name"])
        ss, ct = mlkem768.encaps_internal(ek, h(c["m"]))
        p.check(ct == h(c["ct"]) and ss == h(c["ss"]), "ml-kem-768.json case %s: encapsulation" % c["name"])
        p.check(mlkem768.decaps_internal(dk, ct) == ss, "ml-kem-768.json case %s: decapsulation" % c["name"])
        for r in c["rejections"]:
            got, rejected = mlkem768.decaps_internal_detail(dk, h(r["ct"]))
            p.check(rejected and got == h(r["ss"]), "ml-kem-768.json case %s rejection %s" % (c["name"], r["name"]))
            p.check(h(r["ss"]) == hashlib.shake_256(seed[32:] + h(r["ct"])).digest(32),
                    "ml-kem-768.json case %s rejection %s: SHAKE256(z || ct)" % (c["name"], r["name"]))
            n_rej += 1
    p.say("ml-kem-768.json: %d cases, %d implicit-rejection rows" % (len(v["cases"]), n_rej))

    n_ref = 0
    for r in v["refusals"]["mlkem"]:
        if r["op"] == "keygen":
            ok = refused(lambda: mlkem768.keygen_from_seed(h(r["seed"])))
        elif r["op"] == "encaps":
            c = cases[r["case"]]
            ek = h(r["ek"]) if "ek" in r else h(c["ek"])
            m = h(r["m"]) if "m" in r else h(c["m"])
            ok = refused(lambda: mlkem768.encaps_internal(ek, m))
        elif r["op"] == "decaps":
            c = cases[r["case"]]
            dk = h(r["dk"]) if "dk" in r else h(c["dk"])
            ct = h(r["ct"]) if "ct" in r else h(c["ct"])
            ok = refused(lambda: mlkem768.decaps_internal(dk, ct))
        else:
            ok = False
        p.check(ok and r["expect"] == "refused", "ml-kem-768.json refusal %s" % r["name"])
        n_ref += 1
    for r in v["refusals"]["x25519"]:
        try:
            hkdf_x25519.x25519(h(r["sk"]), h(r["pk"]))
            ok = False
        except hkdf_x25519.X25519AllZero:
            ok = True
        p.check(ok and r["expect"] == "refused", "ml-kem-768.json x25519 refusal %s" % r["name"])
        n_ref += 1
    p.say("ml-kem-768.json: %d refusal rows" % n_ref)

    x = v["x25519"]["rfc7748"]
    p.check(hkdf_x25519.x25519(h(x["aSk"]), hkdf_x25519.BASE_POINT) == h(x["aPk"])
            and hkdf_x25519.x25519(h(x["bSk"]), hkdf_x25519.BASE_POINT) == h(x["bPk"])
            and hkdf_x25519.x25519(h(x["aSk"]), h(x["bPk"])) == h(x["k"]), "ml-kem-768.json x25519.rfc7748")
    for r in v["x25519"]["rows"]:
        seed = h(cases[r["name"]]["seed"])
        a_sk, b_sk = seed[:32], seed[32:]
        a_pk = hkdf_x25519.x25519(a_sk, hkdf_x25519.BASE_POINT)
        b_pk = hkdf_x25519.x25519(b_sk, hkdf_x25519.BASE_POINT)
        p.check(a_pk == h(r["aPk"]) and b_pk == h(r["bPk"]) and hkdf_x25519.x25519(a_sk, b_pk) == h(r["k"])
                and hkdf_x25519.x25519(b_sk, a_pk) == h(r["k"]), "ml-kem-768.json x25519 row %s" % r["name"])
    p.say("ml-kem-768.json: x25519 rfc7748 and %d rows" % len(v["x25519"]["rows"]))

    row = [r for r in v["accumulated"]["rows"] if r["iterations"] == 100][0]
    n = 100
    stream = hashlib.shake_128(b"").digest(n * (64 + 32 + mlkem768.CT_BYTES))
    pos = 0
    acc = bytearray()

    def read(k):
        nonlocal pos
        out = stream[pos:pos + k]
        pos += k
        return out

    for _ in range(n):
        seed = read(64)
        ek, dk = mlkem768.keygen_from_seed(seed)
        acc += ek
        m = read(32)
        ss, ct = mlkem768.encaps_internal(ek, m)
        acc += ct
        acc += ss
        p.check(mlkem768.decaps_internal(dk, ct) == ss, "accumulated: Decaps(dk, ct) equals ss")
        ct1 = read(mlkem768.CT_BYTES)
        acc += mlkem768.decaps_internal(dk, ct1)
    got = hashlib.shake_128(bytes(acc)).digest(32).hex()
    p.check(got == row["hash"], "ml-kem-768.json accumulated 100: %s" % got)
    p.say("ml-kem-768.json accumulated 100 iterations: %s (file %s)" % (got, row["hash"]))
    return ["spec/test-vectors/ml-kem-768.json (sha256 %s): all %d cases (keys from d || z, dk ends with z, encapsulation with m, decapsulation), all %d implicit-rejection rows (each also SHAKE256(z || ct)), all %d refusal rows (13 ML-KEM input checks, 7 X25519 points of small order), x25519 rfc7748 and %d rows, and the 100-iteration C2SP accumulated hash %s (Go crypto/mlkem TestAccumulated); the 10,000-iteration row was not run"
            % (digest, len(v["cases"]), n_rej, n_ref, len(v["x25519"]["rows"]), row["hash"])]


# --- IETF texts --------------------------------------------------------------

def read_lines(path):
    with open(path, encoding="utf-8") as f:
        return [l.rstrip("\n").replace("\f", "") for l in f]


def section(lines, heading, next_heading):
    start = next(i for i, l in enumerate(lines) if l.startswith(heading))
    end = next(i for i in range(start + 1, len(lines)) if lines[i].startswith(next_heading))
    return lines[start:end]


HEX_LINE = re.compile(r"^[0-9a-f]+$")


def value_after(lines, i):
    """The hex value on the lines after line i: skips blank lines, then joins
    consecutive lines of hex digits up to the next blank line."""
    j = i + 1
    while lines[j].strip() == "":
        j += 1
    out = ""
    while j < len(lines) and HEX_LINE.match(lines[j].strip()):
        out += lines[j].strip()
        j += 1
    return out


def labelled(lines, label, occurrence=0):
    hits = [i for i, l in enumerate(lines) if l.strip() == label]
    return value_after(lines, hits[occurrence])


def hex_run(text, start, stop_char):
    out = ""
    for ch in text[start:]:
        if ch == stop_char:
            break
        if ch in "0123456789abcdef:":
            out += ch
        elif ch.isspace():
            continue
        else:
            break
    return bytes(int(b, 16) for b in out.strip(":").split(":"))


def prove_xchacha(p, path, digest):
    lines = read_lines(path)
    sec = section(lines, "2.2.1.  Test Vector for the HChaCha20 Block Function", "2.3.  XChaCha20")
    text = "\n".join(sec)
    key = hex_run(text, text.index("Key = ") + len("Key = "), ".")
    nonce = hex_run(text, text.index("Nonce = (") + len("Nonce = ("), ")")
    words_after = []
    a = next(i for i, l in enumerate(sec) if "After running 20 rounds" in l)
    b = next(i for i, l in enumerate(sec) if "HChaCha state after 20 rounds" in l)
    for l in sec[a:b]:
        if re.fullmatch(r"\s*([0-9a-f]{8}\s+){3}[0-9a-f]{8}\s*", l):
            words_after += [int(w, 16) for w in l.split()]
    a = next(i for i, l in enumerate(sec) if "HChaCha20 will then return" in l)
    b = next(i for i, l in enumerate(sec) if "Resultant HChaCha20 subkey" in l)
    subkey = h("".join("".join(l.split()) for l in sec[a:b] if re.fullmatch(r"\s*([0-9a-f]{8}\s+){3}[0-9a-f]{8}\s*", l)))
    p.check(len(key) == 32 and len(nonce) == 16 and len(words_after) == 16 and len(subkey) == 32, "draft-irtf-cfrg-xchacha-03 section 2.2.1 parsed")
    p.check(xchacha.hchacha20_state(key, nonce) == words_after, "draft-irtf-cfrg-xchacha-03 section 2.2.1: state after 20 rounds")
    p.check(xchacha.hchacha20(key, nonce) == subkey, "draft-irtf-cfrg-xchacha-03 section 2.2.1: HChaCha20 subkey")
    p.say("draft-irtf-cfrg-xchacha-03 2.2.1: HChaCha20 subkey %s" % subkey.hex())

    sec = section(lines, "A.3.1.  AEAD_XCHACHA20_POLY1305", "A.3.2.  XChaCha20")
    pt = h(labelled(sec, "Plaintext:"))
    aad = h(labelled(sec, "AAD:"))
    k = h(labelled(sec, "Key:"))
    iv = h(labelled(sec, "IV:"))
    fixed = h(labelled(sec, "32-bit fixed-common part:"))
    ct = h(labelled(sec, "Ciphertext:"))
    tag = h(labelled(sec, "Tag:"))
    p.check(len(k) == 32 and len(iv) == 24 and len(tag) == 16 and len(ct) == len(pt) and fixed == bytes(4),
            "draft-irtf-cfrg-xchacha-03 section A.3.1 parsed")
    p.check(xchacha.encrypt(k, iv, aad, pt) == ct + tag, "draft-irtf-cfrg-xchacha-03 section A.3.1: seal")
    p.check(xchacha.decrypt(k, iv, aad, ct + tag) == pt, "draft-irtf-cfrg-xchacha-03 section A.3.1: open")
    bad = bytearray(ct + tag)
    bad[-1] ^= 1
    p.check(xchacha.decrypt(k, iv, aad, bytes(bad)) is None, "draft-irtf-cfrg-xchacha-03 section A.3.1: a flipped tag bit is refused")
    p.say("draft-irtf-cfrg-xchacha-03 A.3.1: %d-byte plaintext, tag %s" % (len(pt), tag.hex()))
    return ["draft-irtf-cfrg-xchacha-03 (%s) section 2.2.1: HChaCha20 (the state after 20 rounds and the subkey) and section A.3.1: AEAD_XChaCha20_Poly1305 (ciphertext and tag, and the open)" % digest]


def prove_rfc7748(p, path, digest):
    lines = read_lines(path)
    sec = section(lines, "5.2.  Test Vectors", "6.  Diffie-Hellman")
    first_x448 = next(i for i, l in enumerate(sec) if l.strip() == "X448:")
    part = sec[:first_x448]
    n = 0
    for occ in range(2):
        scalar = h(labelled(part, "Input scalar:", occ))
        u = h(labelled(part, "Input u-coordinate:", occ))
        out = h(labelled(part, "Output u-coordinate:", occ))
        p.check(hkdf_x25519.x25519(scalar, u) == out, "RFC 7748 section 5.2 X25519 vector %d" % (occ + 1))
        n += 1
    second = next(i for i in range(first_x448 + 1, len(sec)) if sec[i].strip() == "X25519:")
    end = next(i for i in range(second + 1, len(sec)) if sec[i].strip() == "X448:")
    iters = sec[second:end]
    want = {1: h(labelled(iters, "After one iteration:")), 1000: h(labelled(iters, "After 1,000 iterations:")),
            1000000: h(labelled(iters, "After 1,000,000 iterations:"))}
    k = hkdf_x25519.BASE_POINT
    u = hkdf_x25519.BASE_POINT
    t0 = time.time()
    for i in range(1, 1000001):
        k, u = hkdf_x25519.x25519(k, u), k
        if i in want:
            p.check(k == want[i], "RFC 7748 section 5.2 X25519 after %d iterations" % i)
            n += 1
    p.say("RFC 7748 5.2: 2 vectors and the iterations 1, 1,000 and 1,000,000 (%.0f s)" % (time.time() - t0))

    sec = section(lines, "6.1.  Curve25519", "6.2.  Curve448")
    a = h(labelled(sec, "Alice's private key, a:"))
    ka = h(labelled(sec, "Alice's public key, X25519(a, 9):"))
    b = h(labelled(sec, "Bob's private key, b:"))
    kb = h(labelled(sec, "Bob's public key, X25519(b, 9):"))
    kk = h(labelled(sec, "Their shared secret, K:"))
    p.check(hkdf_x25519.x25519(a, hkdf_x25519.BASE_POINT) == ka and hkdf_x25519.x25519(b, hkdf_x25519.BASE_POINT) == kb
            and hkdf_x25519.x25519(a, kb) == kk and hkdf_x25519.x25519(b, ka) == kk, "RFC 7748 section 6.1")
    p.say("RFC 7748 6.1: shared secret %s" % kk.hex())
    return ["RFC 7748 (%s) section 5.2: both X25519 vectors and the 1, 1,000 and 1,000,000 iteration results; section 6.1: both public keys and the shared secret" % digest]


def rfc5869_value(sec, label):
    i = next(i for i, l in enumerate(sec) if l.strip().startswith(label))
    text = sec[i].split("=", 1)[1]
    if label == "L ":
        return int(text.strip())
    j = i + 1
    while "octets)" not in text:
        text += " " + sec[j]
        j += 1
    m = re.fullmatch(r"\s*(?:0x([0-9a-f\s]+))?\((\d+) octets\)\s*", text)
    hexpart = re.sub(r"\s", "", m.group(1) or "")
    value = h(hexpart)
    if len(value) != int(m.group(2)):
        raise SystemExit("RFC 5869 parse: %s length" % label)
    return value


def prove_rfc5869(p, path, digest):
    lines = read_lines(path)
    heads = [("A.1.  Test Case 1", "A.2.  Test Case 2"), ("A.2.  Test Case 2", "A.3.  Test Case 3"), ("A.3.  Test Case 3", "A.4.  Test Case 4")]
    for start, stop in heads:
        sec = section(lines, start, stop)
        p.check(any(l.strip() == "Hash = SHA-256" for l in sec), "RFC 5869 %s is SHA-256" % start[:3])
        ikm = rfc5869_value(sec, "IKM ")
        salt = rfc5869_value(sec, "salt ")
        info = rfc5869_value(sec, "info ")
        length = rfc5869_value(sec, "L ")
        prk = rfc5869_value(sec, "PRK ")
        okm = rfc5869_value(sec, "OKM ")
        p.check(hkdf_x25519.hkdf_extract(salt, ikm) == prk, "RFC 5869 %s PRK" % start[:3])
        p.check(hkdf_x25519.hkdf_sha256(ikm, salt, info, length) == okm, "RFC 5869 %s OKM" % start[:3])
        p.say("RFC 5869 %s: L %d, OKM %s" % (start[:3], length, okm.hex()))
    return ["RFC 5869 (%s) appendix A.1, A.2 and A.3: PRK and OKM of HKDF-SHA-256" % digest]


def main():
    ap = argparse.ArgumentParser()
    for name in ("record", "acvp-keygen", "acvp-encapdecap", "xchacha-draft", "rfc7748", "rfc5869", "mlkem-vectors", "log", "summary"):
        ap.add_argument("--" + name, required=True)
    a = ap.parse_args()
    p = Proof(a.log)
    sources = source_hashes()
    p.say("oracle sources: " + ", ".join("%s %s" % kv for kv in sorted(sources.items())))
    p.say("python %s, pyca/cryptography %s, %s" % (platform.python_version(), cryptography.__version__, backend.openssl_version_text()))

    entries, commit = read_record(a.record)
    keygen_src = verify_against_record(p, entries, a.record, a.acvp_keygen)
    encdec_src = verify_against_record(p, entries, a.record, a.acvp_encapdecap)
    xchacha_src = verify_against_record(p, entries, a.record, a.xchacha_draft)
    rfc7748_src = verify_against_record(p, entries, a.record, a.rfc7748)
    rfc5869_src = verify_against_record(p, entries, a.record, a.rfc5869)

    proven = []
    t0 = time.time()
    proven += prove_acvp(p, a.acvp_keygen, a.acvp_encapdecap, (keygen_src[2], keygen_src[1]), (encdec_src[2], encdec_src[1]), commit)
    proven += prove_mlkem_file(p, a.mlkem_vectors)
    proven += prove_xchacha(p, a.xchacha_draft, "%s, sha256 %s" % (xchacha_src[2], xchacha_src[1]))
    proven += prove_rfc7748(p, a.rfc7748, "%s, sha256 %s" % (rfc7748_src[2], rfc7748_src[1]))
    proven += prove_rfc5869(p, a.rfc5869, "%s, sha256 %s" % (rfc5869_src[2], rfc5869_src[1]))
    p.say("checks passed %d, failed %d (%.0f s)" % (p.passed, p.failed, time.time() - t0))
    if source_hashes() != sources:
        p.check(False, "the oracle's source files changed during the proof")
    all_passed = p.failed == 0
    summary = {"allPassed": all_passed, "checksPassed": p.passed, "checksFailed": p.failed,
               "sources": sources, "python": platform.python_version(),
               "cryptography": cryptography.__version__, "openssl": backend.openssl_version_text(),
               "provenOn": proven}
    with open(a.summary, "w", encoding="utf-8") as f:
        json.dump(summary, f, indent=2, ensure_ascii=False)
        f.write("\n")
    p.say("PROOF: " + ("GREEN" if all_passed else "RED"))
    sys.exit(0 if all_passed else 1)


if __name__ == "__main__":
    main()
