import { describe, expect, it } from "vitest";
import { decodeClientPolicy } from "./wire";

/**
 * The server's rules (`GET /client-policy`) carry the number of the server's last jump of its change counter too
 * (`lastJumpRev`, decided on 23 November 2026: a device looks for the jump before it reads the server's rules), in the
 * form a sync answer serves it: a whole number from 0 to 2^53 - 1. A server older than this serves none, and the rules
 * are read as before. Anything else is "not served", by the sync's own rule, and never refuses the answer that carries it.
 */

const KDF = { v: 1, alg: "argon2id13", ops: 3, memBytes: 67_108_864 };
const base = {
  minVersion: {}, kdfParams: KDF, autoLockSeconds: 300, clipboardClearSeconds: 30, offlineCacheAllowed: false, sessionAccessTtlSeconds: 3600, sessionRefreshTtlDays: 30,
  attachmentMaxBytes: 1_000_000, itemAttachmentsMaxBytes: 4_000_000, serverTime: 1_763_164_800_000, signup: { mode: "open", full: false, powBits: 0, ageConfirmRequired: false }, totpRequired: false,
};

describe("decodeClientPolicy reads lastJumpRev", () => {
  it("absent (a server older than this): no number, and the rules are read as without it", () => {
    const p = decodeClientPolicy(base);
    expect(p.lastJumpRev).toBeNull();
    expect(p.offlineCacheAllowed).toBe(false);
    expect(p.autoLockSeconds).toBe(300);
  });

  it("a whole number from 0 to 2^53 - 1 is the number, beside the rules", () => {
    for (const n of [0, 1, 10, 1_000_000_010, Number.MAX_SAFE_INTEGER]) {
      const p = decodeClientPolicy({ ...base, lastJumpRev: n });
      expect(p.lastJumpRev, String(n)).toBe(n);
      expect(p.offlineCacheAllowed).toBe(false);
    }
  });

  it("any other value is not served, and refuses nothing: a negative number, 2^53 or more, a fraction, a string, null, an object, an array, a boolean (the rules are read as without the field)", () => {
    const without = decodeClientPolicy(base);
    const others: unknown[] = [-1, -0.5, Number.MIN_SAFE_INTEGER, Number.MAX_SAFE_INTEGER + 1, 2 ** 53 + 2, 1e300, 1.5, 0.1, "7", "", null, {}, { rev: 7 }, [], [7], true, false];
    for (const v of others) expect(decodeClientPolicy({ ...base, lastJumpRev: v } as never), JSON.stringify(v)).toEqual(without);
  });
});
