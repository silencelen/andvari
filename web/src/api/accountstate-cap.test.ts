import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { DEFAULT_LIMITS, SEALED_MAX } from "../vault/accountdoc";
import type { ApiClient } from "./client";
import { WireShapeError } from "./decode";
import { ACCOUNT_STATE_SEALED_MAX, decodeAccountState } from "./wire";
import { UnreadableAnswerError, WireApi } from "./wireclient";

/**
 * The account-state cap on the web, read and written (spec 03 §3 `ACCOUNT_STATE_SEALED_MAX`): a sealed state of
 * exactly the cap is read; one character over is refused by the wire decode, before anything opens or parses the
 * state; and the cap the web writes under is the one the spec and the native core name, so the web never refuses a
 * state a native client wrote, nor writes one a native client refuses.
 */

const repo = fileURLToPath(new URL("../../../", import.meta.url));

/** The single number a file names for the cap, digits only. */
function capNamedIn(path: string, pattern: RegExp): number {
  const text = readFileSync(join(repo, path), "utf-8");
  const found = [...text.matchAll(pattern)].map((m) => Number(m[1]!.replace(/[,_]/g, "")));
  expect(found, `${path} names the cap once`).toHaveLength(1);
  return found[0]!;
}

const SPEC_CAP = capNamedIn("spec/03-wire-protocol.md", /`ACCOUNT_STATE_SEALED_MAX = ([\d,]+)`/g);
const CORE_CAP = capNamedIn("core/src/commonMain/kotlin/io/silencelen/andvari/core/client/state/AccountRecords.kt", /const val SEALED_MAX = ([\d_]+)/g);
const FOUR_MIB = 4_194_304;

/** A transport that answers every request with [text] as JSON. */
function answering(text: string): ApiClient {
  return { sendRequest: async () => ({ text, contentType: "application/json" }) } as unknown as ApiClient;
}

describe("account-state cap", () => {
  it("the spec and the native core name the same cap, 4 MiB of base64", () => {
    expect(SPEC_CAP).toBe(FOUR_MIB);
    expect(CORE_CAP).toBe(SPEC_CAP);
  });

  it("a sealed state of exactly the cap is read", async () => {
    const atCap = "A".repeat(FOUR_MIB);
    expect(decodeAccountState("account/state", { sealedState: atCap, seq: 7 })).toEqual({ sealedState: atCap, seq: 7 });
    const read = await new WireApi(answering(JSON.stringify({ sealedState: atCap, seq: 7 }))).accountState();
    expect(read.sealedState?.length).toBe(FOUR_MIB);
    expect(read.seq).toBe(7);
  });

  it("one character over the cap is refused by the wire decode, before the state is opened or parsed", async () => {
    // The same well-formed base64 as the read above, one character longer: only the length differs.
    const over = "A".repeat(FOUR_MIB + 1);
    expect(() => decodeAccountState("account/state", { sealedState: over, seq: 7 })).toThrow(WireShapeError);
    expect(() => decodeAccountState("account/recovery", { sealedState: over, seq: 7 })).toThrow(WireShapeError);
    await expect(new WireApi(answering(JSON.stringify({ sealedState: over, seq: 7 }))).accountState()).rejects.toBeInstanceOf(UnreadableAnswerError);
  });

  it("the web reads and writes under that one cap", () => {
    expect(ACCOUNT_STATE_SEALED_MAX).toBe(SPEC_CAP);
    expect(SEALED_MAX).toBe(ACCOUNT_STATE_SEALED_MAX);
    expect(DEFAULT_LIMITS.sealedChars).toBe(ACCOUNT_STATE_SEALED_MAX);
  });
});
