"""ML-KEM-768 (FIPS 203), written from the standard in plain Python.

Only the oracle of tools/hybrid-vectors uses this file. It exists because the
ML-KEM of pyca/cryptography has no encapsulation with a given message m, which
the vectors need. It is slow and makes no attempt at constant time: it is a
reference for writing test vectors, never for real keys.

Algorithms (FIPS 203 numbering): ByteEncode/ByteDecode (4.2.1), Compress and
Decompress (4.2.1), SampleNTT (Alg. 7), SamplePolyCBD (Alg. 8), NTT and its
inverse (Alg. 9, 10), MultiplyNTTs (Alg. 11, 12), K-PKE (Alg. 13-15),
ML-KEM internals (Alg. 16-18), and the input checks of sections 7.2 and 7.3.
The hash functions are hashlib's sha3_256, sha3_512, shake_128 and shake_256.
"""

import hashlib

N = 256
Q = 3329
K = 3
ETA1 = 2
ETA2 = 2
DU = 10
DV = 4

EK_BYTES = 384 * K + 32          # 1184
DK_BYTES = 768 * K + 96          # 2400
CT_BYTES = 32 * (DU * K + DV)    # 1088
SEED_BYTES = 64
MESSAGE_BYTES = 32


class MlKemInputRefused(Exception):
    """An input that the checks of FIPS 203 sections 7.1 to 7.3 refuse."""


def _bitrev7(i):
    r = 0
    for _ in range(7):
        r = (r << 1) | (i & 1)
        i >>= 1
    return r


ZETAS = [pow(17, _bitrev7(i), Q) for i in range(128)]
GAMMAS = [pow(17, 2 * _bitrev7(i) + 1, Q) for i in range(128)]


def H(s):
    return hashlib.sha3_256(s).digest()


def J(s):
    return hashlib.shake_256(s).digest(32)


def G(s):
    d = hashlib.sha3_512(s).digest()
    return d[:32], d[32:]


def PRF(eta, s, b):
    return hashlib.shake_256(s + bytes([b])).digest(64 * eta)


def byte_encode(f, d):
    bits = []
    for a in f:
        for j in range(d):
            bits.append((a >> j) & 1)
    out = bytearray(len(bits) // 8)
    for i, bit in enumerate(bits):
        out[i // 8] |= bit << (i % 8)
    return bytes(out)


def byte_decode(b, d):
    m = Q if d == 12 else (1 << d)
    bits = [(b[i // 8] >> (i % 8)) & 1 for i in range(len(b) * 8)]
    f = []
    for i in range(N):
        a = 0
        for j in range(d):
            a |= bits[i * d + j] << j
        f.append(a % m)
    return f


def compress(x, d):
    return ((x << d) + Q // 2) // Q % (1 << d)


def decompress(y, d):
    return (y * Q + (1 << (d - 1))) >> d


def sample_ntt(b):
    length = 1008
    while True:
        stream = hashlib.shake_128(b).digest(length)
        a = []
        i = 0
        while len(a) < N and i + 3 <= len(stream):
            c0, c1, c2 = stream[i], stream[i + 1], stream[i + 2]
            d1 = c0 + 256 * (c1 % 16)
            d2 = (c1 // 16) + 16 * c2
            if d1 < Q:
                a.append(d1)
            if d2 < Q and len(a) < N:
                a.append(d2)
            i += 3
        if len(a) == N:
            return a
        length *= 2


def sample_cbd(b, eta):
    bits = [(b[i // 8] >> (i % 8)) & 1 for i in range(len(b) * 8)]
    f = []
    for i in range(N):
        x = sum(bits[2 * i * eta + j] for j in range(eta))
        y = sum(bits[2 * i * eta + eta + j] for j in range(eta))
        f.append((x - y) % Q)
    return f


def ntt(f):
    f = list(f)
    k = 1
    length = 128
    while length >= 2:
        for start in range(0, N, 2 * length):
            zeta = ZETAS[k]
            k += 1
            for j in range(start, start + length):
                t = zeta * f[j + length] % Q
                f[j + length] = (f[j] - t) % Q
                f[j] = (f[j] + t) % Q
        length //= 2
    return f


def ntt_inv(f):
    f = list(f)
    k = 127
    length = 2
    while length <= 128:
        for start in range(0, N, 2 * length):
            zeta = ZETAS[k]
            k -= 1
            for j in range(start, start + length):
                t = f[j]
                f[j] = (t + f[j + length]) % Q
                f[j + length] = zeta * (f[j + length] - t) % Q
        length *= 2
    return [x * 3303 % Q for x in f]


def multiply_ntts(f, g):
    h = [0] * N
    for i in range(128):
        a0, a1 = f[2 * i], f[2 * i + 1]
        b0, b1 = g[2 * i], g[2 * i + 1]
        h[2 * i] = (a0 * b0 + a1 * b1 * GAMMAS[i]) % Q
        h[2 * i + 1] = (a0 * b1 + a1 * b0) % Q
    return h


def _add(f, g):
    return [(x + y) % Q for x, y in zip(f, g)]


def _sub(f, g):
    return [(x - y) % Q for x, y in zip(f, g)]


def _matrix(rho):
    return [[sample_ntt(rho + bytes([j, i])) for j in range(K)] for i in range(K)]


def kpke_keygen(d):
    rho, sigma = G(d + bytes([K]))
    a_hat = _matrix(rho)
    n = 0
    s = []
    for _ in range(K):
        s.append(sample_cbd(PRF(ETA1, sigma, n), ETA1))
        n += 1
    e = []
    for _ in range(K):
        e.append(sample_cbd(PRF(ETA1, sigma, n), ETA1))
        n += 1
    s_hat = [ntt(p) for p in s]
    e_hat = [ntt(p) for p in e]
    t_hat = []
    for i in range(K):
        acc = [0] * N
        for j in range(K):
            acc = _add(acc, multiply_ntts(a_hat[i][j], s_hat[j]))
        t_hat.append(_add(acc, e_hat[i]))
    ek = b"".join(byte_encode(p, 12) for p in t_hat) + rho
    dk = b"".join(byte_encode(p, 12) for p in s_hat)
    return ek, dk


def kpke_encrypt(ek, m, r):
    t_hat = [byte_decode(ek[384 * i:384 * (i + 1)], 12) for i in range(K)]
    rho = ek[384 * K:384 * K + 32]
    a_hat = _matrix(rho)
    n = 0
    y = []
    for _ in range(K):
        y.append(sample_cbd(PRF(ETA1, r, n), ETA1))
        n += 1
    e1 = []
    for _ in range(K):
        e1.append(sample_cbd(PRF(ETA2, r, n), ETA2))
        n += 1
    e2 = sample_cbd(PRF(ETA2, r, n), ETA2)
    y_hat = [ntt(p) for p in y]
    u = []
    for i in range(K):
        acc = [0] * N
        for j in range(K):
            acc = _add(acc, multiply_ntts(a_hat[j][i], y_hat[j]))
        u.append(_add(ntt_inv(acc), e1[i]))
    mu = [decompress(b, 1) for b in byte_decode(m, 1)]
    acc = [0] * N
    for i in range(K):
        acc = _add(acc, multiply_ntts(t_hat[i], y_hat[i]))
    v = _add(_add(ntt_inv(acc), e2), mu)
    c1 = b"".join(byte_encode([compress(x, DU) for x in p], DU) for p in u)
    c2 = byte_encode([compress(x, DV) for x in v], DV)
    return c1 + c2


def kpke_decrypt(dk, c):
    c1 = c[:32 * DU * K]
    c2 = c[32 * DU * K:]
    u = [[decompress(x, DU) for x in byte_decode(c1[32 * DU * i:32 * DU * (i + 1)], DU)] for i in range(K)]
    v = [decompress(x, DV) for x in byte_decode(c2, DV)]
    s_hat = [byte_decode(dk[384 * i:384 * (i + 1)], 12) for i in range(K)]
    acc = [0] * N
    for i in range(K):
        acc = _add(acc, multiply_ntts(s_hat[i], ntt(u[i])))
    w = _sub(v, ntt_inv(acc))
    return byte_encode([compress(x, 1) for x in w], 1)


# --- FIPS 203 input checks (sections 7.1, 7.2, 7.3) -------------------------

def ek_passes_checks(ek):
    """Section 7.2: the length, and the modulus check (every 12-bit coefficient below q)."""
    if len(ek) != EK_BYTES:
        return False
    for i in range(K):
        part = ek[384 * i:384 * (i + 1)]
        if byte_encode(byte_decode(part, 12), 12) != part:
            return False
    return True


def dk_passes_checks(dk):
    """Section 7.3: the length, and the hash check H(ek) == the stored h."""
    if len(dk) != DK_BYTES:
        return False
    return H(dk[384 * K:768 * K + 32]) == dk[768 * K + 32:768 * K + 64]


# --- ML-KEM internals (Alg. 16-18) with the input checks in front -----------

def keygen_internal(d, z):
    if len(d) != 32 or len(z) != 32:
        raise MlKemInputRefused("seed length")
    ek, dk_pke = kpke_keygen(d)
    dk = dk_pke + ek + H(ek) + z
    return ek, dk


def keygen_from_seed(seed):
    """The 64-byte seed d || z (spec 01 section 5.6)."""
    if len(seed) != SEED_BYTES:
        raise MlKemInputRefused("seed length")
    return keygen_internal(seed[:32], seed[32:])


def encaps_internal(ek, m):
    """Returns (K, c). Refuses an ek failing section 7.2, or an m that is not 32 bytes."""
    if not ek_passes_checks(ek):
        raise MlKemInputRefused("ek")
    if len(m) != MESSAGE_BYTES:
        raise MlKemInputRefused("m length")
    key, r = G(m + H(ek))
    c = kpke_encrypt(ek, m, r)
    return key, c


def decaps_internal_detail(dk, c):
    """Returns (K, rejected): rejected is True when implicit rejection gave K."""
    if len(c) != CT_BYTES:
        raise MlKemInputRefused("ct length")
    if not dk_passes_checks(dk):
        raise MlKemInputRefused("dk")
    dk_pke = dk[:384 * K]
    ek_pke = dk[384 * K:768 * K + 32]
    h = dk[768 * K + 32:768 * K + 64]
    z = dk[768 * K + 64:768 * K + 96]
    m2 = kpke_decrypt(dk_pke, c)
    key2, r2 = G(m2 + h)
    k_bar = J(z + c)
    c2 = kpke_encrypt(ek_pke, m2, r2)
    if c != c2:
        return k_bar, True
    return key2, False


def decaps_internal(dk, c):
    return decaps_internal_detail(dk, c)[0]
