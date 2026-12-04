import { pointAcceptable } from "./statement.ts";

/**
 * The X25519 (Montgomery u) image of an Ed25519 public key, the map the vault log's signer binding uses
 * (design 2026-11-15-onboarding-trust §2.1: `ed25519_pk_to_curve25519(signerPub) == key`). The Kotlin and web
 * engines call libsodium's `crypto_sign_ed25519_pk_to_curve25519` for it; this is the extension's own copy with no
 * libsodium, and it accepts exactly what that function accepts. A wrong accept would bind a log entry to a member
 * key it does not belong to, so every refusal of libsodium (ed25519/ref10/keypair.c) is kept, in its order:
 *
 *  1. `ge25519_has_small_order`: the encoding's y, the top bit masked, is one of the seven blocklisted values
 *     (0, 1, the two order-8 y, p - 1, p, p + 1). That refuses every point of order 1, 2, 4 and 8 with either top
 *     bit, the identity among them, and the sign bit set on x = 0.
 *  2. `ge25519_frombytes_negate_vartime`: y must be the y of a curve point (x^2 = (y^2 - 1) / (d y^2 + 1) has a
 *     root). libsodium reads y modulo p; this copy refuses y >= p outright. That gives the same answers: such an
 *     encoding is p + k with k <= 18, p and p + 1 are on the blocklist, and none of y = 2..18 is a point libsodium
 *     accepts (each is off the curve or outside the prime-order subgroup), which the test checks against libsodium.
 *  3. `ge25519_is_on_main_subgroup`: [L]A must be the identity, so a key with a small-order part (A + T) is refused.
 *
 * Then u = (1 + y) / (1 - y) mod p, 32 bytes little-endian. The sign of x does not enter: A and -A share an image,
 * so a binding through this map is always followed by the signature check.
 *
 * Public keys only: nothing here is secret, so the arithmetic is plain BigInt and not constant-time.
 */
export function x25519Image(edPub: Uint8Array): Uint8Array | null {
  if (edPub.length !== 32 || !pointAcceptable(edPub)) return null; // rule 1, and y < p
  let y = 0n;
  for (let i = 31; i >= 0; i--) y = (y << 8n) | BigInt(i === 31 ? edPub[i]! & 0x7f : edPub[i]!);
  const x = recoverX(y);
  if (x === null) return null; // rule 2
  if (!onMainSubgroup(x, y)) return null; // rule 3
  let u = mod((1n + y) * inverse(1n - y)); // 1 - y != 0: y = 1 is on the blocklist
  const out = new Uint8Array(32);
  for (let i = 0; i < 32; i++, u >>= 8n) out[i] = Number(u & 0xffn);
  return out;
}

const P = 2n ** 255n - 19n;
const L = 2n ** 252n + 27742317777372353535851937790883648493n;
const mod = (a: bigint): bigint => ((a % P) + P) % P;

function power(base: bigint, exp: bigint): bigint {
  let r = 1n;
  let b = mod(base);
  for (let e = exp; e > 0n; e >>= 1n, b = (b * b) % P) if (e & 1n) r = (r * b) % P;
  return r;
}
const inverse = (a: bigint): bigint => power(a, P - 2n);
const D = mod(-121665n * inverse(121666n));
const D2 = mod(2n * D);
const SQRT_M1 = power(2n, (P - 1n) / 4n);

/** An x with x^2 = (y^2 - 1) / (d y^2 + 1), or null when there is none (y is not on the curve). */
function recoverX(y: bigint): bigint | null {
  const u = mod(y * y - 1n);
  const v = mod(D * y * y + 1n);
  const v3 = (v * v * v) % P;
  let x = (u * v3 % P) * power(u * v3 % P * v3 % P * v % P, (P - 5n) / 8n) % P; // u v^3 (u v^7)^((p-5)/8)
  const vxx = (v * x % P) * x % P;
  if (vxx === u) return x;
  if (vxx === mod(-u)) {
    x = (x * SQRT_M1) % P;
    return x;
  }
  return null;
}

/** A point in extended coordinates (X : Y : Z : T), x = X/Z, y = Y/Z, xy = T/Z. */
type Ext = readonly [bigint, bigint, bigint, bigint];

/** Complete addition on -x^2 + y^2 = 1 + d x^2 y^2 (Hisil, Wong, Carter, Dawson 2008, a = -1): doubling too. */
function addExt([x1, y1, z1, t1]: Ext, [x2, y2, z2, t2]: Ext): Ext {
  const a = ((y1 - x1) * (y2 - x2)) % P;
  const b = ((y1 + x1) * (y2 + x2)) % P;
  const c = (((D2 * t1) % P) * t2) % P;
  const d = (2n * z1 * z2) % P;
  const e = b - a;
  const f = d - c;
  const g = d + c;
  const h = b + a;
  return [mod(e * f), mod(g * h), mod(f * g), mod(e * h)];
}

/** [L](x, y) is the identity: the point lies in the prime-order subgroup. */
function onMainSubgroup(x: bigint, y: bigint): boolean {
  let r: Ext = [0n, 1n, 1n, 0n];
  let q: Ext = [x, y, 1n, mod(x * y)];
  for (let k = L; k > 0n; k >>= 1n) {
    if (k & 1n) r = addExt(r, q);
    q = addExt(q, q);
  }
  return mod(r[0]) === 0n && mod(r[1] - r[2]) === 0n;
}
