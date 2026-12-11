import { vi } from "vitest";
import { type RigAccount, Statement, USER, b64, frame, q } from "./accountf3rig.testkit";
import { sodium } from "./sodium";

/*
 * Support for the tests of the version-3 genesis on the web (spec 01 §5.1 "Version-3 templates for F3", §5.4). It names
 * no API of the change.
 *
 * - `OpenRecorder` watches the libsodium calls an account's open makes and keeps every array a secret of the account
 *   passed through: the opened envelope (the identity seed), the X25519 and Ed25519 seeds and private keys, the 64-byte
 *   ML-KEM seed and the ML-KEM dk the open derives, and every ek it derived. A test then asks which of them are not all
 *   zero. It is a plain `vi.spyOn` over libsodium's own names; do not install it beside `SodiumSpy`.
 * - The frame readers below split a frame by spec 01 §5.1's layout (magic 4, purpose 1, signer 32, signature 64, then
 *   the statement), not by the product's splitter.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */

type Fn = (...args: unknown[]) => unknown;

/** An array the recorder saw, and what it held. */
export interface Seen {
  readonly what: string;
  readonly array: Uint8Array;
}

const allZero = (a: Uint8Array): boolean => a.every((b) => b === 0);

export class OpenRecorder {
  readonly seen: Seen[] = [];
  /** The public halves of the ML-KEM key pairs the open derived, as the engine handed them out. */
  readonly kemKeygens: Uint8Array[] = [];
  private readonly restorers: Array<{ mockRestore(): void }> = [];

  constructor() {
    const s = sodium() as unknown as Record<string, Fn>;
    const keep = (what: string, x: unknown): void => {
      if (x instanceof Uint8Array) this.seen.push({ what, array: x });
    };
    const hook = (name: string, after: (args: unknown[], out: unknown) => void): void => {
      const original = s[name];
      if (typeof original !== "function") throw new Error(`test: libsodium has no ${name}`);
      this.restorers.push(
        vi.spyOn(s, name).mockImplementation((...args: unknown[]) => {
          const out = original.apply(s, args);
          after(args, out);
          return out;
        }),
      );
    };
    hook("crypto_aead_xchacha20poly1305_ietf_decrypt", (_a, out) => keep("opened envelope", out));
    hook("crypto_box_seed_keypair", (a, out) => {
      keep("X25519 seed", a[0]);
      keep("X25519 private key", (out as { privateKey?: unknown } | null)?.privateKey);
    });
    hook("crypto_sign_seed_keypair", (a, out) => {
      keep("Ed25519 seed", a[0]);
      keep("Ed25519 private key", (out as { privateKey?: unknown } | null)?.privateKey);
    });
    hook("crypto_kem_mlkem768_seed_keypair", (a, out) => {
      keep("ML-KEM seed", a[0]);
      const pair = out as { publicKey?: unknown; privateKey?: unknown } | null;
      keep("ML-KEM dk", pair?.privateKey);
      if (pair?.publicKey instanceof Uint8Array) this.kemKeygens.push(pair.publicKey.slice());
    });
  }

  /** What the open was seen to hold that is not all zero now. */
  notWiped(): string[] {
    return this.seen.filter((s) => !allZero(s.array)).map((s) => s.what);
  }

  restore(): void {
    for (const r of this.restorers.splice(0)) r.mockRestore();
  }

  /** Runs [call] with a recorder installed, and gives both. The recorder is removed whatever happens. */
  static async around<T>(call: () => Promise<T>): Promise<{ result: T; rec: OpenRecorder }> {
    const rec = new OpenRecorder();
    try {
      return { result: await call(), rec };
    } finally {
      rec.restore();
    }
  }
}

export const isAllZero = allZero;

export const NEEDS_NEWER = "needs_newer_andvari";

/** The 4-byte magic, the purpose, the signer (32) and the signature (64) come before the statement. */
const STATEMENT_AT = 4 + 1 + 32 + 64;

/** The statement of [f] as text, or null for a frame too short to hold one. */
export function statementOf(f: Uint8Array): string | null {
  return f.length > STATEMENT_AT ? new TextDecoder("utf-8", { fatal: true }).decode(f.subarray(STATEMENT_AT)) : null;
}

/** The purpose byte and the signer of [f]. */
export const purposeOf = (f: Uint8Array): number => f[4]!;
export const signerOf = (f: Uint8Array): Uint8Array => f.slice(5, 37);

/** [a]'s version-3 statement for [userId], naming [kemKey] (by default its own), with the rig's instance, vault and time. */
export const v3Of = (a: RigAccount, kemKey = a.kemKey, userId = USER): Statement => Statement.v3(userId, a.identityB64, kemKey);

/** [statement] framed and signed by [signer], as unpadded base64url (how a server serves it). */
export const servedFrame = (signer: RigAccount, statement: Statement | string): string =>
  b64(frame(signer, typeof statement === "string" ? statement : statement.render()));

export { q };
