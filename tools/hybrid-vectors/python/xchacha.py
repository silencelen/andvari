"""HChaCha20 and AEAD_XChaCha20_Poly1305 for the oracle of tools/hybrid-vectors.

HChaCha20 is written here from draft-irtf-cfrg-xchacha-03 section 2.2. The
AEAD is the draft's construction: subkey = HChaCha20(key, nonce[0..16)),
then ChaCha20-Poly1305 (RFC 8439, from pyca/cryptography) under the subkey
with the nonce 00000000 || nonce[16..24). Output: ciphertext followed by the
16-byte tag.
"""

import struct

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import ChaCha20Poly1305

KEY_BYTES = 32
NONCE_BYTES = 24
TAG_BYTES = 16

_SIGMA = (0x61707865, 0x3320646E, 0x79622D32, 0x6B206574)
_MASK = 0xFFFFFFFF


def _rotl(v, c):
    return ((v << c) & _MASK) | (v >> (32 - c))


def _quarter(s, a, b, c, d):
    s[a] = (s[a] + s[b]) & _MASK
    s[d] = _rotl(s[d] ^ s[a], 16)
    s[c] = (s[c] + s[d]) & _MASK
    s[b] = _rotl(s[b] ^ s[c], 12)
    s[a] = (s[a] + s[b]) & _MASK
    s[d] = _rotl(s[d] ^ s[a], 8)
    s[c] = (s[c] + s[d]) & _MASK
    s[b] = _rotl(s[b] ^ s[c], 7)


def hchacha20_state(key, nonce16):
    """The 16 words after 20 rounds, with no final addition (draft section 2.2)."""
    if len(key) != 32 or len(nonce16) != 16:
        raise ValueError("HChaCha20 takes a 32-byte key and a 16-byte nonce")
    s = list(_SIGMA) + list(struct.unpack("<8I", key)) + list(struct.unpack("<4I", nonce16))
    for _ in range(10):
        _quarter(s, 0, 4, 8, 12)
        _quarter(s, 1, 5, 9, 13)
        _quarter(s, 2, 6, 10, 14)
        _quarter(s, 3, 7, 11, 15)
        _quarter(s, 0, 5, 10, 15)
        _quarter(s, 1, 6, 11, 12)
        _quarter(s, 2, 7, 8, 13)
        _quarter(s, 3, 4, 9, 14)
    return s


def hchacha20(key, nonce16):
    s = hchacha20_state(key, nonce16)
    return struct.pack("<8I", *(s[0:4] + s[12:16]))


def _inner(key, nonce):
    if len(key) != KEY_BYTES or len(nonce) != NONCE_BYTES:
        raise ValueError("XChaCha20-Poly1305 takes a 32-byte key and a 24-byte nonce")
    subkey = hchacha20(key, nonce[:16])
    return ChaCha20Poly1305(subkey), b"\x00\x00\x00\x00" + nonce[16:24]


def encrypt(key, nonce, ad, plaintext):
    aead, n12 = _inner(key, nonce)
    return aead.encrypt(n12, plaintext, ad)


def decrypt(key, nonce, ad, ciphertext_and_tag):
    """Returns the plaintext, or None when the tag does not verify."""
    aead, n12 = _inner(key, nonce)
    try:
        return aead.decrypt(n12, ciphertext_and_tag, ad)
    except InvalidTag:
        return None
