import { vi } from "vitest";
import { sodium } from "./sodium";

/*
 * A spy over the platform the web's crypto runs on: the libsodium instance every web crypto call goes through
 * (`sodium()`), and WebCrypto's HMAC, which the shared HKDF uses. It counts what reaches the platform and records every
 * secret array that passes through it, so a test can prove a refusal came BEFORE an engine call and that a seal or an
 * open wiped what spec 01 §6.8 lists. It names no API of the post-quantum change: it watches libsodium's own names.
 *
 * - The ML-KEM engine is every libsodium function whose name starts with `crypto_kem_`. The spy can stand in for it:
 *   an engine that checks nothing ("accepting"), one that throws an Error or a value that is not one, or one that
 *   answers with arrays of the wrong size.
 * - X25519 is `crypto_scalarmult` and `crypto_scalarmult_base` (and their `_curve25519` names); the AEAD is every
 *   `crypto_aead_*` encrypt or decrypt; the X25519-only sealed box is `crypto_box_seal` / `crypto_box_seal_open`.
 * - The random source is `randombytes_buf`. A test may answer it with given values (`withRandom`), which is how the
 *   ML-KEM message and the ephemeral secret are fixed for the vectors without any shipped interface taking them.
 * - `ikm = ssK ‖ ssX` is seen where the HKDF extract hands it to WebCrypto's HMAC (64 bytes of data).
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

type Fn = (...args: unknown[]) => unknown;

export type EngineMode = "real" | "accepting" | "throwing" | "throwing-a-non-error" | "wrong-sizes";

let active: SodiumSpy | null = null;

const EK_BYTES = 1184;
const DK_BYTES = 2400;
const CT_BYTES = 1088;

function isBasePoint(pk: Uint8Array): boolean {
  return pk.length === 32 && pk[0] === 9 && pk.subarray(1).every((b) => b === 0);
}

function isEncapsulation(x: unknown): x is { ciphertext: Uint8Array; sharedSecret: Uint8Array } {
  return typeof x === "object" && x !== null && (x as { sharedSecret?: unknown }).sharedSecret instanceof Uint8Array;
}

export class SodiumSpy {
  readonly engineMode: EngineMode;
  /** Calls of any `crypto_kem_*` function, and their names in order. */
  engineCalls = 0;
  readonly engineCallNames: string[] = [];
  x25519Calls = 0;
  aeadEncrypts = 0;
  aeadDecrypts = 0;
  sealTos = 0;
  sealOpens = 0;
  /** The size of every draw from the random source, in order. */
  readonly randomDraws: number[] = [];
  /** Every secret this spy handed out or saw handed out, by what it was. Each must be all zero after a seal or an open. */
  readonly secrets: Array<[string, Uint8Array]> = [];
  /** The seed arrays handed to the engine's key generation (the arrays themselves), and a copy of each as it was then. */
  readonly kemSeeds: Uint8Array[] = [];
  readonly kemSeedsAtCall: Uint8Array[] = [];
  /** The values handed out from a `withRandom` queue (the arrays themselves). */
  readonly handed: Uint8Array[] = [];

  private readonly queue: Uint8Array[] = [];
  private queueing = false;
  private fault: Error | null = null;
  private readonly restorers: Array<{ mockRestore(): void }> = [];
  private readonly signCalls: { mock: { calls: unknown[][] } };

  constructor(engineMode: EngineMode = "real") {
    if (active !== null) throw new Error("test: a SodiumSpy is already installed");
    this.engineMode = engineMode;
    const s = sodium() as unknown as Record<string, Fn>;
    for (const name of Object.keys(s)) {
      const original = s[name];
      if (typeof original !== "function") continue;
      let handler: ((args: unknown[]) => unknown) | null = null;
      if (name.startsWith("crypto_kem_")) handler = (args) => this.engine(name, original, s, args);
      else if (/^crypto_scalarmult(_curve25519)?(_base)?$/.test(name)) handler = (args) => this.x25519(name, original, s, args);
      else if (/^crypto_aead_.*(encrypt|decrypt)/.test(name)) handler = (args) => this.aead(name, original, s, args);
      else if (name === "crypto_box_seal") handler = (args) => {
        this.sealTos++;
        return original.apply(s, args);
      };
      else if (name === "crypto_box_seal_open") handler = (args) => {
        this.sealOpens++;
        return original.apply(s, args);
      };
      else if (name === "randombytes_buf") handler = (args) => this.random(original, s, args);
      if (handler === null) continue;
      const h = handler;
      this.restorers.push(vi.spyOn(s, name).mockImplementation((...args: unknown[]) => h(args)));
    }
    const sign = vi.spyOn(globalThis.crypto.subtle, "sign");
    this.restorers.push(sign);
    this.signCalls = sign as unknown as { mock: { calls: unknown[][] } };
    active = this;
  }

  /** Removes every spy. The counts and records stay readable. */
  restore(): void {
    for (const r of this.restorers.splice(0)) r.mockRestore();
    if (active === this) active = null;
  }

  /** Every recorded secret, the HKDF input key material seen at WebCrypto's HMAC included. */
  allSecrets(): Array<[string, Uint8Array]> {
    const out = [...this.secrets];
    for (const call of this.signCalls.mock.calls) {
      const data = call[2];
      if (data instanceof Uint8Array && data.length === 64) out.push(["HKDF ikm", data]);
    }
    return out;
  }

  /** The names of recorded secrets that are not all zero. */
  unwiped(): string[] {
    return this.allSecrets().filter(([, a]) => a.some((b) => b !== 0)).map(([n]) => n);
  }

  /**
   * Runs `call` with the random source answering `values` in order (each a copy, recorded as a secret and in
   * `handed`), over the installed spy or a fresh real one. A draw of another size, or a draw past the values, is a
   * fault of the test's assumption and fails the test. Gives the result and how many values were left undrawn.
   */
  static async withRandom<T>(values: Uint8Array[], call: () => Promise<T>): Promise<{ result: T; unused: number }> {
    const own = active === null ? new SodiumSpy("real") : null;
    const spy = active!;
    spy.queue.length = 0;
    spy.queue.push(...values);
    spy.queueing = true;
    spy.fault = null;
    try {
      const result = await call();
      if (spy.fault !== null) throw spy.fault;
      return { result, unused: spy.queue.length };
    } finally {
      spy.queueing = false;
      spy.queue.length = 0;
      own?.restore();
    }
  }

  private engine(name: string, original: Fn, s: unknown, args: unknown[]): unknown {
    this.engineCalls++;
    this.engineCallNames.push(name);
    if (/seed_keypair$/.test(name) && args[0] instanceof Uint8Array) {
      this.kemSeeds.push(args[0]);
      this.kemSeedsAtCall.push(args[0].slice());
    }
    switch (this.engineMode) {
      case "throwing":
        throw new Error("engine");
      case "throwing-a-non-error":
        throw "engine";
      case "accepting":
        if (/_dec$/.test(name)) return new Uint8Array(32).fill(1);
        if (/_enc(_deterministic)?$/.test(name)) return { ciphertext: new Uint8Array(CT_BYTES), sharedSecret: new Uint8Array(32).fill(1) };
        if (/keypair$/.test(name)) return { publicKey: new Uint8Array(EK_BYTES), privateKey: new Uint8Array(DK_BYTES), keyType: "mlkem768" };
        break;
      case "wrong-sizes":
        if (/_dec$/.test(name)) return new Uint8Array(31).fill(1);
        if (/_enc(_deterministic)?$/.test(name)) return { ciphertext: new Uint8Array(CT_BYTES - 1), sharedSecret: new Uint8Array(33).fill(1) };
        if (/keypair$/.test(name)) return { publicKey: new Uint8Array(EK_BYTES - 1), privateKey: new Uint8Array(DK_BYTES), keyType: "mlkem768" };
        break;
      case "real":
        break;
    }
    const out = original.apply(s, args);
    if (/_dec$/.test(name) && out instanceof Uint8Array) this.secrets.push(["ML-KEM ssK (decaps)", out]);
    else if (/_enc(_deterministic)?$/.test(name) && isEncapsulation(out)) this.secrets.push(["ML-KEM ssK (encaps)", out.sharedSecret]);
    return out;
  }

  private x25519(name: string, original: Fn, s: unknown, args: unknown[]): unknown {
    this.x25519Calls++;
    const out = original.apply(s, args);
    const pk = args[1];
    // A multiplication by the base point gives a public key (eph): not a secret. Every other output is a shared secret.
    const base = name.endsWith("_base") || (pk instanceof Uint8Array && isBasePoint(pk));
    if (!base && out instanceof Uint8Array) this.secrets.push(["X25519 output", out]);
    return out;
  }

  private aead(name: string, original: Fn, s: unknown, args: unknown[]): unknown {
    const sealing = name.includes("encrypt");
    if (sealing) this.aeadEncrypts++;
    else this.aeadDecrypts++;
    // libsodium's AEAD functions take the key last.
    const key = [...args].reverse().find((a): a is Uint8Array => a instanceof Uint8Array && a.length === 32);
    if (key !== undefined) this.secrets.push([sealing ? "AEAD key (seal)" : "AEAD key (open)", key]);
    return original.apply(s, args);
  }

  private random(original: Fn, s: unknown, args: unknown[]): unknown {
    const n = Number(args[0]);
    this.randomDraws.push(n);
    if (this.queueing) {
      const next = this.queue.shift();
      if (next === undefined) {
        this.fault ??= new Error(`test: a draw of ${n} bytes past the ${this.handed.length} values the test gave`);
        throw this.fault;
      }
      if (next.length !== n) {
        this.fault ??= new Error(`test: a draw of ${n} bytes where the test gave ${next.length}`);
        throw this.fault;
      }
      const copy = next.slice();
      this.handed.push(copy);
      this.secrets.push([`randomBytes(${n})`, copy]);
      return copy;
    }
    const out = original.apply(s, args);
    if (out instanceof Uint8Array) this.secrets.push([`randomBytes(${n})`, out]);
    return out;
  }
}

/** Runs `body` with a spy installed in `mode`, and removes it after, whatever happens. */
export async function withSpy<T>(mode: EngineMode, body: (spy: SodiumSpy) => Promise<T>): Promise<T> {
  const spy = new SodiumSpy(mode);
  try {
    return await body(spy);
  } finally {
    spy.restore();
  }
}
