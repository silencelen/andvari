// Cross-engine ML-KEM-768 and X25519 grading for the JavaScript engines, outside every product
// build. The engines are not dependencies of this folder: each one is named by the folder it is
// installed in, through an environment variable, so nothing is fetched and no lock file changes.
//
//   PQV_LIBSODIUM          libsodium-wrappers-sumo 0.8.x (ML-KEM-768 and X25519)
//   PQV_LIBSODIUM_SHIPPED  libsodium-wrappers-sumo 0.7.x as the web app shipped it before 0.8.4 (X25519 only)
//   PQV_NOBLE_PQ           @noble/post-quantum (ML-KEM-768)
//   PQV_NOBLE_CURVES       @noble/curves (X25519), the extension's pair for @noble/post-quantum
//
// Each folder is the package's own folder (the one holding its package.json), with its own
// dependencies resolvable from there. Run: node --test tools/pq-vectors/node/
// or print the result lines alone: node tools/pq-vectors/node/engines.mjs [vector file]

import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
export const DEFAULT_FILE = resolve(here, '../../../spec/test-vectors/ml-kem-768.json');

const SEED = 64;
const MSG = 32;
const CT = 1088;
const DK = 2400;

export const hex = (b) => Buffer.from(b).toString('hex');
export const unhex = (s) => new Uint8Array(Buffer.from(s, 'hex'));

export function readVectors(file = DEFAULT_FILE) {
  return JSON.parse(readFileSync(file, 'utf8'));
}

function packageVersion(dir) {
  return JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8')).version;
}

/** J(z || ct) of FIPS 203: the value an invalid ciphertext must decapsulate to. */
export function implicitRejection(seed, ct) {
  return createHash('shake256', { outputLength: 32 }).update(seed.subarray(32, 64)).update(ct).digest();
}

/**
 * The accumulated test: a SHAKE128 stream of the empty input feeds the inputs, a SHAKE128
 * accumulator takes ek, ct, ss and the decapsulation of a foreign ciphertext, per iteration.
 * node:crypto (OpenSSL) supplies both SHAKEs, so the engine under test computes only ML-KEM.
 */
export function accumulated(kem, n) {
  const step = SEED + MSG + CT;
  const stream = createHash('shake128', { outputLength: n * step }).digest();
  const o = createHash('shake128', { outputLength: 32 });
  for (let i = 0; i < n; i++) {
    const at = i * step;
    const seed = new Uint8Array(stream.subarray(at, at + SEED));
    const m = new Uint8Array(stream.subarray(at + SEED, at + SEED + MSG));
    const ct1 = new Uint8Array(stream.subarray(at + SEED + MSG, at + step));
    const keys = kem.keygen(seed);
    o.update(keys.ek);
    const { ct, ss } = kem.encaps(keys.ek, m);
    o.update(ct);
    o.update(ss);
    if (hex(kem.decaps(ct, keys.dk)) !== hex(ss)) throw new Error(`decaps differs at iteration ${i}`);
    o.update(kem.decaps(ct1, keys.dk));
  }
  return o.digest('hex');
}

class Tally {
  ok = 0;
  total = 0;
  misses = [];
  eq(what, got, want) {
    this.total++;
    if (hex(got) === want) this.ok++;
    else this.misses.push(what);
  }
  refusal(what, wasRefused) {
    this.total++;
    if (wasRefused) this.ok++;
    else this.misses.push(`${what} (accepted)`);
  }
}

/** True when the engine refused: it threw, or gave no value. */
function refused(attempt) {
  try {
    const out = attempt();
    return out == null;
  } catch {
    return true;
  }
}

/** Grades one engine against the vector file; returns the tally. */
export function grade(engine, v) {
  const t = new Tally();
  if (engine.kem) {
    const kem = engine.kem;
    for (const row of v.accumulated.rows) t.eq(`accumulated ${row.iterations}`, unhex(accumulated(kem, row.iterations)), row.hash);
    for (const c of v.cases) {
      const seed = unhex(c.seed);
      const own = kem.keygen(seed);
      t.eq(`${c.name} ek`, own.ek, c.ek);
      if (kem.dkIsFips) {
        t.eq(`${c.name} dk`, own.dk, c.dk);
        // Seed order: dk ends with z, the second half of the seed.
        t.eq(`${c.name} dk ends with z`, own.dk.subarray(DK - 32), c.seed.slice(64));
      }
      // The file's keys, not the engine's own: this also proves keys written by another
      // engine are read the same way.
      const dk = kem.dkIsFips ? unhex(c.dk) : own.dk;
      const { ct, ss } = kem.encaps(unhex(c.ek), unhex(c.m));
      t.eq(`${c.name} ct`, ct, c.ct);
      t.eq(`${c.name} ss`, ss, c.ss);
      t.eq(`${c.name} decaps`, kem.decaps(unhex(c.ct), dk), c.ss);
      for (const r of c.rejections) {
        const rct = unhex(r.ct);
        t.eq(`${c.name} ${r.name}`, kem.decaps(rct, dk), r.ss);
        t.eq(`${c.name} ${r.name} = J(z || ct)`, implicitRejection(seed, rct), r.ss);
      }
    }
  }
  const raw = new Tally();
  const checked = new Tally();
  if (engine.kem) {
    kemRefusals(engine.kem, v, raw);
    kemRefusals(withInputChecks(engine.kem), v, checked);
  }
  if (engine.x25519) {
    for (const r of v.refusals.x25519) {
      t.refusal(`refusal x25519 ${r.name}`, refused(() => engine.x25519.mult(unhex(r.sk), unhex(r.pk))));
    }
  }
  if (engine.x25519) {
    const { base, mult } = engine.x25519;
    const x = v.x25519;
    const rfc = x.rfc7748;
    t.eq('x25519 rfc7748 aPk', base(unhex(rfc.aSk)), rfc.aPk);
    t.eq('x25519 rfc7748 bPk', base(unhex(rfc.bSk)), rfc.bPk);
    t.eq('x25519 rfc7748 k by a', mult(unhex(rfc.aSk), unhex(rfc.bPk)), rfc.k);
    t.eq('x25519 rfc7748 k by b', mult(unhex(rfc.bSk), unhex(rfc.aPk)), rfc.k);
    const seeds = new Map(v.cases.map((c) => [c.name, unhex(c.seed)]));
    for (const r of x.rows) {
      const seed = seeds.get(r.name);
      const a = seed.subarray(0, 32);
      const b = seed.subarray(32, 64);
      t.eq(`x25519 ${r.name} aPk`, base(a), r.aPk);
      t.eq(`x25519 ${r.name} bPk`, base(b), r.bPk);
      t.eq(`x25519 ${r.name} k by a`, mult(a, unhex(r.bPk)), r.k);
      t.eq(`x25519 ${r.name} k by b`, mult(b, unhex(r.aPk)), r.k);
    }
  }
  return { values: t, raw, checked };
}

function kemRefusals(kem, v, t) {
  const cases = new Map(v.cases.map((c) => [c.name, c]));
  for (const r of v.refusals.mlkem) {
    const c = cases.get(r.case);
    let attempt;
    if (r.op === 'keygen') attempt = () => kem.keygen(unhex(r.seed));
    else if (r.op === 'encaps') attempt = () => kem.encaps(unhex(r.ek ?? c.ek), unhex(r.m ?? c.m));
    else if (r.op === 'decaps') attempt = () => kem.decaps(unhex(r.ct ?? c.ct), unhex(r.dk ?? c.dk));
    else throw new Error(`unknown op ${r.op}`);
    t.refusal(`refusal ${r.name}`, refused(attempt));
  }
}

const Q = 3329;
const EK = 1184;

/** The FIPS 203 modulus check (section 7.2): every 12-bit coefficient of t-hat is below q. */
export function ekModulusOk(ek) {
  for (let i = 0; i + 3 <= EK - 32; i += 3) {
    const c0 = ek[i] | ((ek[i + 1] & 0x0f) << 8);
    const c1 = (ek[i + 1] >> 4) | (ek[i + 2] << 4);
    if (c0 >= Q || c1 >= Q) return false;
  }
  return true;
}

/**
 * The input checks of FIPS 203 sections 7.1 to 7.3, done before the engine is called: the
 * lengths, the ek modulus check and the dk hash check (H(ek) inside dk). An engine that does
 * not make one of them itself gets it from its caller; the result lines name which.
 */
export function withInputChecks(kem) {
  return {
    ...kem,
    keygen: (seed) => {
      if (seed.length !== SEED) throw new Error('seed length');
      return kem.keygen(seed);
    },
    encaps: (ek, m) => {
      if (ek.length !== EK || !ekModulusOk(ek)) throw new Error('ek refused');
      if (m.length !== MSG) throw new Error('m length');
      return kem.encaps(ek, m);
    },
    decaps: (ct, dk) => {
      if (ct.length !== CT) throw new Error('ct length');
      if (dk.length !== DK) throw new Error('dk length');
      const h = createHash('sha3-256').update(dk.subarray(1152, 1152 + EK)).digest();
      if (hex(h) !== hex(dk.subarray(1152 + EK, 1152 + EK + 32))) throw new Error('dk hash check');
      return kem.decaps(ct, dk);
    },
  };
}

/**
 * The engine's own line (every value, and the refusals it makes itself), then, for an ML-KEM
 * engine, the line with the input checks in front of it, and the refusals it leaves to them.
 */
export function resultLines(engine, g) {
  const own = g.values.ok + g.raw.ok;
  const total = g.values.total + g.raw.total;
  const lines = [`${engine.name} ${engine.version}: ${own}/${total} identical`];
  for (const m of g.values.misses) lines.push(`  differs: ${m}`);
  if (engine.kem) {
    lines.push(`${engine.name} ${engine.version} with the input checks: ${g.values.ok + g.checked.ok}/${total} identical`);
    for (const m of g.raw.misses) lines.push(`  left to the input checks: ${m}`);
    for (const m of g.checked.misses) lines.push(`  differs even with the input checks: ${m}`);
  }
  return lines;
}

/** Every value identical and every refusal made, with the input checks where the engine has none. */
export function passes(g) {
  return g.values.ok === g.values.total && g.checked.ok === g.checked.total;
}

async function loadLibsodium(dir) {
  const sodium = createRequire(import.meta.url)(resolve(dir));
  await sodium.ready;
  return sodium;
}

function sodiumX25519(sodium) {
  return {
    base: (sk) => sodium.crypto_scalarmult_base(sk),
    mult: (sk, pk) => sodium.crypto_scalarmult(sk, pk),
  };
}

/** The engines named by the environment; a missing variable leaves that engine out. */
export async function loadEngines(env = process.env) {
  const engines = [];
  const missing = [];
  if (env.PQV_LIBSODIUM) {
    const sodium = await loadLibsodium(env.PQV_LIBSODIUM);
    const dkIsFips = sodium.crypto_kem_mlkem768_SECRETKEYBYTES === DK;
    engines.push({
      name: 'libsodium.js',
      version: `${packageVersion(env.PQV_LIBSODIUM)} (libsodium ${sodium.sodium_version_string()})`,
      kem: {
        dkIsFips,
        keygen: (seed) => {
          const k = sodium.crypto_kem_mlkem768_seed_keypair(seed);
          return { ek: k.publicKey, dk: k.privateKey };
        },
        encaps: (ek, m) => {
          const r = sodium.crypto_kem_mlkem768_enc_deterministic(ek, m);
          return { ct: r.ciphertext, ss: r.sharedSecret };
        },
        decaps: (ct, dk) => sodium.crypto_kem_mlkem768_dec(ct, dk),
      },
      x25519: sodiumX25519(sodium),
    });
  } else missing.push('PQV_LIBSODIUM');
  if (env.PQV_LIBSODIUM_SHIPPED) {
    const sodium = await loadLibsodium(env.PQV_LIBSODIUM_SHIPPED);
    engines.push({
      name: 'libsodium.js',
      version: `${packageVersion(env.PQV_LIBSODIUM_SHIPPED)} (libsodium ${sodium.sodium_version_string()}, X25519 only)`,
      x25519: sodiumX25519(sodium),
    });
  } else missing.push('PQV_LIBSODIUM_SHIPPED');
  if (env.PQV_NOBLE_PQ) {
    const { ml_kem768 } = await import(pathToFileURL(join(resolve(env.PQV_NOBLE_PQ), 'ml-kem.js')).href);
    engines.push({
      name: '@noble/post-quantum',
      version: packageVersion(env.PQV_NOBLE_PQ),
      kem: {
        dkIsFips: true,
        keygen: (seed) => {
          const k = ml_kem768.keygen(seed);
          return { ek: k.publicKey, dk: k.secretKey };
        },
        encaps: (ek, m) => {
          const r = ml_kem768.encapsulate(ek, m);
          return { ct: r.cipherText, ss: r.sharedSecret };
        },
        decaps: (ct, dk) => ml_kem768.decapsulate(ct, dk),
      },
    });
  } else missing.push('PQV_NOBLE_PQ');
  if (env.PQV_NOBLE_CURVES) {
    const { x25519 } = await import(pathToFileURL(join(resolve(env.PQV_NOBLE_CURVES), 'ed25519.js')).href);
    engines.push({
      name: '@noble/curves',
      version: `${packageVersion(env.PQV_NOBLE_CURVES)} (X25519 only)`,
      x25519: {
        base: (sk) => x25519.getPublicKey(sk),
        mult: (sk, pk) => x25519.getSharedSecret(sk, pk),
      },
    });
  } else missing.push('PQV_NOBLE_CURVES');
  return { engines, missing };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const v = readVectors(process.argv[2] ?? DEFAULT_FILE);
  const { engines, missing } = await loadEngines();
  let failed = false;
  for (const e of engines) {
    const g = grade(e, v);
    for (const line of resultLines(e, g)) console.log(line);
    if (!passes(g)) failed = true;
  }
  for (const m of missing) console.log(`not graded: ${m} is not set`);
  process.exitCode = failed ? 1 : 0;
}
