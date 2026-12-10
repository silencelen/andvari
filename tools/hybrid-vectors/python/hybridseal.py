"""The hybrid seal of spec 01 section 6.8 (id 0x02, X25519 + ML-KEM-768), as the
oracle of tools/hybrid-vectors computes it, with every intermediate kept.

The ephemeral X25519 secret and the ML-KEM message are inputs here because the
vectors fix them; a shipped sealer draws both itself (spec 01 section 6.8).
"""

import hashlib

import hkdf_x25519
import mlkem768
import xchacha

ID = 0x02
OLD_ID = 0x01
LABEL = b"andvari/v2|seal|x25519mlkem768"
PURPOSES = ("grant", "recovery-copy", "recovery-answer", "device-link-outer")
EPH_BYTES = 32
OVERHEAD = 1 + EPH_BYTES + mlkem768.CT_BYTES + xchacha.TAG_BYTES   # 1137
MIN_BLOB_BYTES = OVERHEAD
OKM_BYTES = 56


class SealRefused(Exception):
    pass


def sha256(b):
    return hashlib.sha256(b).digest()


def info_bytes(ct, eph, ek, pk_x, purpose):
    return LABEL + b"\x00" + ct + eph + sha256(ek) + pk_x + purpose.encode("ascii")


def ad_bytes(purpose, alg_id=ID):
    return bytes([alg_id]) + purpose.encode("ascii")


def key_and_nonce(ikm, info):
    okm = hkdf_x25519.hkdf_sha256(ikm, b"", info, OKM_BYTES)
    return okm, okm[:32], okm[32:56]


def seal_detail(purpose, pk_x, ek, ek_sha256, plaintext, eph_secret, m):
    if purpose not in PURPOSES:
        raise SealRefused("purpose outside the table")
    if not mlkem768.ek_passes_checks(ek):
        raise SealRefused("ek fails FIPS 203 section 7.2")
    if sha256(ek) != ek_sha256:
        raise SealRefused("ek does not match its anchor")
    ss_k, ct = mlkem768.encaps_internal(ek, m)
    eph = hkdf_x25519.x25519(eph_secret, hkdf_x25519.BASE_POINT)
    try:
        ss_x = hkdf_x25519.x25519(eph_secret, pk_x)
    except hkdf_x25519.X25519AllZero:
        raise SealRefused("recipient X25519 key of small order") from None
    ikm = ss_k + ss_x
    info = info_bytes(ct, eph, ek, pk_x, purpose)
    okm, key, nonce = key_and_nonce(ikm, info)
    ad = ad_bytes(purpose)
    aead = xchacha.encrypt(key, nonce, ad, plaintext)
    blob = bytes([ID]) + eph + ct + aead
    return {
        "eph": eph, "ssK": ss_k, "ct": ct, "ssX": ss_x, "ikm": ikm, "info": info,
        "okm": okm, "key": key, "nonce": nonce, "ad": ad, "aead": aead, "blob": blob,
    }


def open_blob(purpose, sk_x, pk_x, dk, ek, blob):
    """Returns ("opens", plaintext) or (verdict, None), the first failure deciding,
    in the order of spec 01 section 6.8."""
    if purpose not in PURPOSES:
        raise ValueError("purpose outside the table")
    if len(blob) == 0:
        return "needs_newer_andvari", None
    if blob[0] == OLD_ID:
        return "old_seal", None
    if blob[0] != ID:
        return "needs_newer_andvari", None
    if len(blob) < MIN_BLOB_BYTES:
        return "unopenable", None
    eph = blob[1:1 + EPH_BYTES]
    ct = blob[1 + EPH_BYTES:1 + EPH_BYTES + mlkem768.CT_BYTES]
    aead = blob[1 + EPH_BYTES + mlkem768.CT_BYTES:]
    try:
        ss_k = mlkem768.decaps_internal(dk, ct)
    except mlkem768.MlKemInputRefused:
        return "unopenable", None
    try:
        ss_x = hkdf_x25519.x25519(sk_x, eph)
    except hkdf_x25519.X25519AllZero:
        return "unopenable", None
    _, key, nonce = key_and_nonce(ss_k + ss_x, info_bytes(ct, eph, ek, pk_x, purpose))
    plaintext = xchacha.decrypt(key, nonce, ad_bytes(purpose), aead)
    if plaintext is None:
        return "unopenable", None
    return "opens", plaintext
