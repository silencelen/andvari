"""HKDF-SHA-256 (RFC 5869, from hmac and hashlib) and X25519 (RFC 7748, from
pyca/cryptography) for the oracle of tools/hybrid-vectors."""

import hashlib
import hmac

from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey

BASE_POINT = bytes([9]) + bytes(31)


def hkdf_extract(salt, ikm):
    if not salt:
        salt = bytes(32)
    return hmac.new(salt, ikm, hashlib.sha256).digest()


def hkdf_expand(prk, info, length):
    if length > 255 * 32:
        raise ValueError("HKDF-SHA-256 gives at most 8160 bytes")
    out = b""
    t = b""
    i = 1
    while len(out) < length:
        t = hmac.new(prk, t + info + bytes([i]), hashlib.sha256).digest()
        out += t
        i += 1
    return out[:length]


def hkdf_sha256(ikm, salt, info, length):
    return hkdf_expand(hkdf_extract(salt, ikm), info, length)


class X25519AllZero(Exception):
    """The result is all zero: the point has small order (RFC 7748 section 6.1)."""


def x25519(scalar, u):
    """X25519(scalar, u) of RFC 7748 section 5: the scalar is clamped and the
    top bit of u is masked by the function itself. An all-zero result raises."""
    if len(scalar) != 32 or len(u) != 32:
        raise ValueError("X25519 takes 32-byte inputs")
    sk = X25519PrivateKey.from_private_bytes(scalar)
    if u == BASE_POINT:
        return sk.public_key().public_bytes_raw()
    try:
        out = sk.exchange(X25519PublicKey.from_public_bytes(u))
    except ValueError as e:
        # OpenSSL refuses the exchange when the shared value is all zero.
        raise X25519AllZero(str(e)) from None
    if out == bytes(32):
        raise X25519AllZero("all-zero result")
    return out
