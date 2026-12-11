import { beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { deriveAuthKey, generate, openUvk } from "./member-recovery";
import { randomBytes } from "./provider";
import { initSodium } from "./sodium";

/**
 * Making a kit's recovery piece leaves no key behind that it does not hand over: its wrap key and the raw auth key
 * bytes are zeros on every exit, the successful one included, and when the auth key cannot be derived the recovery
 * secret is zeros too. Opening the UVK from a recovery copy leaves its wrap key zeros whether the copy opens or not.
 */

const rec = vi.hoisted(() => ({
  secrets: [] as Uint8Array[],
  wrapKeys: [] as Uint8Array[],
  authKeys: [] as Uint8Array[],
  authFails: false,
  reset() {
    this.secrets.length = 0;
    this.wrapKeys.length = 0;
    this.authKeys.length = 0;
    this.authFails = false;
  },
}));

vi.mock("./provider", async (importOriginal) => {
  const real = await importOriginal<typeof import("./provider")>();
  return {
    ...real,
    randomBytes: (n: number) => {
      const out = real.randomBytes(n);
      if (n === 32) rec.secrets.push(out);
      return out;
    },
  };
});

vi.mock("./hkdf", async (importOriginal) => {
  const real = await importOriginal<typeof import("./hkdf")>();
  return {
    ...real,
    hkdfSha256: async (...args: Parameters<typeof real.hkdfSha256>) => {
      const info = new TextDecoder().decode(args[2]);
      if (rec.authFails && info === "andvari/v1/recovery-auth") throw new Error("test: the auth key derivation failed");
      const out = await real.hkdfSha256(...args);
      if (info === "andvari/v1/recovery-wrap") rec.wrapKeys.push(out);
      if (info === "andvari/v1/recovery-auth") rec.authKeys.push(out);
      return out;
    },
  };
});

const zeros = (a: Uint8Array) => a.length > 0 && a.every((x) => x === 0);
const USER_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

beforeAll(async () => {
  await initSodium();
});

beforeEach(() => rec.reset());

describe("making a recovery piece", () => {
  it("the auth key derivation rejects: the recovery secret and the wrap key are zeros", async () => {
    const uvk = randomBytes(32);
    rec.secrets.length = 0;
    rec.authFails = true;
    await expect(generate(USER_ID, uvk)).rejects.toThrow(/^test: /);
    expect(rec.secrets.length).toBe(1);
    expect(zeros(rec.secrets[0]!), "recoverySecret").toBe(true);
    expect(rec.wrapKeys.length).toBe(1);
    expect(zeros(rec.wrapKeys[0]!), "wrapKey").toBe(true);
  });

  it("on success the wrap key is zeros and the recovery secret is handed over live and opens the UVK", async () => {
    const uvk = randomBytes(32);
    rec.secrets.length = 0;
    const piece = await generate(USER_ID, uvk);
    expect(rec.wrapKeys.length).toBe(1);
    expect(zeros(rec.wrapKeys[0]!), "wrapKey").toBe(true);
    expect(rec.secrets[0]).toBe(piece.recoverySecret);
    expect(zeros(piece.recoverySecret)).toBe(false);
    expect(await openUvk(piece.recoverySecret, piece.recoveryWrappedUvk, USER_ID)).toEqual(uvk);
  });

  it("on success the raw auth key bytes are zeros and the piece carries the auth key the secret derives", async () => {
    const uvk = randomBytes(32);
    const piece = await generate(USER_ID, uvk);
    expect(rec.authKeys.length).toBe(1);
    expect(zeros(rec.authKeys[0]!), "recoveryAuthKey bytes").toBe(true);
    expect(piece.recoveryAuthKey).toBe(await deriveAuthKey(piece.recoverySecret));
  });
});

describe("opening the UVK from a recovery copy", () => {
  it("on success the wrap key is zeros and the UVK comes back", async () => {
    const uvk = randomBytes(32);
    const piece = await generate(USER_ID, uvk);
    rec.wrapKeys.length = 0;
    expect(await openUvk(piece.recoverySecret, piece.recoveryWrappedUvk, USER_ID)).toEqual(uvk);
    expect(rec.wrapKeys.length).toBe(1);
    expect(zeros(rec.wrapKeys[0]!), "wrapKey").toBe(true);
  });

  it("a copy sealed for another account does not open, and the wrap key is zeros", async () => {
    const piece = await generate(USER_ID, randomBytes(32));
    rec.wrapKeys.length = 0;
    await expect(openUvk(piece.recoverySecret, piece.recoveryWrappedUvk, "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")).rejects.toThrow();
    expect(rec.wrapKeys.length).toBe(1);
    expect(zeros(rec.wrapKeys[0]!), "wrapKey").toBe(true);
  });
});
