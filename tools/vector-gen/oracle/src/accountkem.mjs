// The account's ML-KEM-768 key from its identity seed (spec 01 §5.6), for the kemKey of the
// version-3 genesis: kemSeed = HKDF-SHA-256(identitySeed, salt empty, info
// "andvari/v2|account-mlkem768", 64 bytes), then FIPS 203 ML-KEM.KeyGen_internal(d, z) with
// d || z = kemSeed. The key generation is the pure-Python FIPS 203 in tools/hybrid-vectors/python
// (no package, no andvari code), run once per seed; the genesis names hexLower(SHA-256(ek)).

import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { hkdf } from '@noble/hashes/hkdf.js';
import { sha256 as nobleSha256 } from '@noble/hashes/sha2.js';
import { hex, unhex, utf8 } from './bytes.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const pythonDir = path.resolve(here, '../../../hybrid-vectors/python');
const KEYGEN = [
  'import sys',
  'sys.path.insert(0, sys.argv[1])',
  'import mlkem768',
  'ek, dk = mlkem768.keygen_from_seed(bytes.fromhex(sys.argv[2]))',
  'print(ek.hex())',
].join('\n');

/** spec 01 §5.6: the 64-byte ML-KEM seed of an identity seed. */
export function kemSeedOf(identitySeed) {
  return hkdf(nobleSha256, identitySeed, new Uint8Array(0), utf8('andvari/v2|account-mlkem768'), 64);
}

const made = new Map();

/** The account's ML-KEM-768 encapsulation key (1184 bytes). */
export function ekOfSeed(identitySeed) {
  const kemSeed = hex(kemSeedOf(identitySeed));
  if (!made.has(kemSeed)) {
    const run = spawnSync('python3', ['-I', '-c', KEYGEN, pythonDir, kemSeed], { encoding: 'utf8' });
    if (run.status !== 0) throw new Error('accountkem: the FIPS 203 key generation failed: ' + run.stderr);
    const ek = unhex(run.stdout.trim());
    if (ek === null || ek.length !== 1184) throw new Error('accountkem: an ek that is not 1184 bytes');
    made.set(kemSeed, ek);
  }
  return made.get(kemSeed);
}

const EK_CHECK = [
  'import sys',
  'sys.path.insert(0, sys.argv[1])',
  'import mlkem768',
  'print("yes" if mlkem768.ek_passes_checks(bytes.fromhex(sys.argv[2])) else "no")',
].join('\n');

const checked = new Map();

/**
 * FIPS 203 §7.2 on an encapsulation key: 1,184 bytes, and every 12-bit coefficient below q (the modulus check),
 * by the same pure-Python FIPS 203. A carried link key that fails it is kem_mismatch (spec 01 §5.6, spec 03 §15).
 */
export function ekPasses(ek) {
  if (!(ek instanceof Uint8Array) || ek.length !== 1184) return false;
  const key = hex(ek);
  if (!checked.has(key)) {
    const run = spawnSync('python3', ['-I', '-c', EK_CHECK, pythonDir, key], { encoding: 'utf8' });
    if (run.status !== 0) throw new Error('accountkem: the FIPS 203 key check failed: ' + run.stderr);
    const out = run.stdout.trim();
    if (out !== 'yes' && out !== 'no') throw new Error('accountkem: the FIPS 203 key check gave ' + out);
    checked.set(key, out === 'yes');
  }
  return checked.get(key);
}

/** What the version-3 genesis names as kemKey: hexLower(SHA-256(ek)). */
export function kemKeyOfSeed(identitySeed) {
  return hex(nobleSha256(ekOfSeed(identitySeed)));
}
