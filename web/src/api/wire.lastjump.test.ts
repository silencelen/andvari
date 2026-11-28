import { describe, expect, it } from "vitest";
import { decodeSync } from "./wire";

/**
 * The number of the server's last jump of its change counter, served with every sync answer (decided on 24 November
 * 2026): `lastJumpRev`, a whole number from 0 to 2^53 - 1. Anything else is "not served", and never refuses the answer
 * that carries it.
 */

const U1 = "11111111-1111-4111-8111-111111111111";
const base = { rev: 40, full: false, vaults: [], grants: [], items: [], removedGrants: [] };

describe("decodeSync reads lastJumpRev", () => {
  it("absent: not served", () => {
    expect(decodeSync(base).value.lastJumpRev).toBeNull();
  });

  it("a whole number from 0 to 2^53 - 1 is the number", () => {
    expect(decodeSync({ ...base, lastJumpRev: 0 }).value.lastJumpRev).toBe(0);
    expect(decodeSync({ ...base, lastJumpRev: 1 }).value.lastJumpRev).toBe(1);
    expect(decodeSync({ ...base, lastJumpRev: 1_000_000_041 }).value.lastJumpRev).toBe(1_000_000_041);
    expect(decodeSync({ ...base, lastJumpRev: Number.MAX_SAFE_INTEGER }).value.lastJumpRev).toBe(Number.MAX_SAFE_INTEGER);
  });

  it("a number above the answer's own rev is still the number", () => {
    expect(decodeSync({ ...base, rev: 5, lastJumpRev: 9 }).value.lastJumpRev).toBe(9);
  });

  it("anything else is not served: a negative number, 2^53 or more, a fraction, a string, null, an object, an array, a boolean", () => {
    const others: unknown[] = [-1, -0.5, Number.MIN_SAFE_INTEGER, Number.MAX_SAFE_INTEGER + 1, 2 ** 53 + 2, 1e300, 1.5, 0.1, "7", "", null, {}, { rev: 7 }, [], [7], true, false];
    for (const v of others) expect(decodeSync({ ...base, lastJumpRev: v } as never).value.lastJumpRev, JSON.stringify(v)).toBeNull();
  });

  it("a value that is not served refuses nothing: the rest of the answer is read as without it", () => {
    for (const v of [-1, Number.MAX_SAFE_INTEGER + 1, 1.5, "7", null, {}, true]) {
      const d = decodeSync({ ...base, rev: 41, accountStateSeq: 3, removedGrants: [U1], lastJumpRev: v } as never);
      expect(d.value.rev, JSON.stringify(v)).toBe(41);
      expect(d.value.accountStateSeq).toBe(3);
      expect(d.value.removedGrants).toEqual([U1]);
      expect(d.refused).toEqual([]);
    }
  });

  it("a full answer carries it as a delta does", () => {
    expect(decodeSync({ ...base, full: true, lastJumpRev: 1_000_000_041 }).value.lastJumpRev).toBe(1_000_000_041);
  });

  it("read from its own key only: the account state's counter is not taken for it, nor it for that counter", () => {
    expect(decodeSync({ ...base, accountStateSeq: 9 }).value.lastJumpRev).toBeNull();
    const d = decodeSync({ ...base, lastJumpRev: 9 });
    expect(d.value.accountStateSeq).toBeNull();
    expect(d.value.lastJumpRev).toBe(9);
  });
});
