import { describe, expect, expectTypeOf, it } from "vitest";
import type { ApiClient } from "../api/client";
import type { SyncResponse } from "../api/types";
import { Account } from "./account";
import { memoryClientState } from "./accountstatesync";
import { NullCache } from "./idbcache";
import { type AskAnswer, type AskGate, type AskState, type ItemWire, type SecretField, type SecretUse, VaultStore } from "./store";

/**
 * The ask before showing or copying a secret, as the web vault's screens will draw it: its types, and the store's
 * stubs, which change nothing until the gate is wired (reveal and copy work as before).
 */
const OWNER = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";

function store(): VaultStore {
  const account = Account.fromOpened(
    { userId: OWNER, uvk: new Uint8Array(32).fill(1), identity: { publicKey: new Uint8Array(32), privateKey: new Uint8Array(32) }, signing: { publicKey: new Uint8Array(32), privateKey: new Uint8Array(64) }, genesis: null as never, personalVaultId: null, personalVk: null } as never,
    null,
  );
  const wire = { sync: async () => ({ rev: 1, full: true, vaults: [], grants: [], items: [], removedGrants: [] }) as unknown as SyncResponse } as unknown as ItemWire;
  return new VaultStore({} as ApiClient, account, new NullCache(), memoryClientState(), wire);
}

describe("the ask before showing or copying: types", () => {
  it("has the shapes the screens draw", () => {
    expectTypeOf<SecretUse>().toEqualTypeOf<"show" | "copy">();
    expectTypeOf<AskState>().toEqualTypeOf<{ use: SecretUse | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null } | null>();
    expectTypeOf<SecretField>().toEqualTypeOf<"password" | "notes" | "totp" | "cardNumber" | "cardCode">();
    expectTypeOf<AskGate["requestSecret"]>().toEqualTypeOf<(itemId: string, field: SecretField, use: SecretUse) => Promise<string | null>>();
    expectTypeOf<AskAnswer>().toEqualTypeOf<"ok" | "wrong" | "wait">();
    expectTypeOf<VaultStore["askGate"]>().toEqualTypeOf<AskGate>();
    expectTypeOf<AskGate["answerAsk"]>().toEqualTypeOf<(password: string) => Promise<AskAnswer>>();
    expectTypeOf<AskGate["cancelAsk"]>().toEqualTypeOf<() => void>();
    expectTypeOf<AskGate["setAskAgain"]>().toEqualTypeOf<(on: boolean) => Promise<void>>();
  });
});

describe("the ask before showing or copying: the store's stubs", () => {
  it("starts with no ask and the setting on", () => {
    const s = store().askGate;
    expect(s.ask).toBeNull();
    expect(s.askAgainOn).toBe(true);
  });

  it("opens nothing on an answer, and the cancel and the setting change nothing", async () => {
    const s = store().askGate;
    await expect(s.requestSecret("item-1", "password", "show")).resolves.toBeNull();
    expect(s.ask).toBeNull();
    await expect(s.answerAsk("pw-a1")).resolves.toBe("wrong");
    s.cancelAsk();
    expect(s.ask).toBeNull();
    await expect(s.setAskAgain(false)).resolves.toBeUndefined();
    expect(s.askAgainOn).toBe(true);
    await expect(s.setAskAgain(true)).resolves.toBeUndefined();
    expect(s.askAgainOn).toBe(true);
    expect(s.ask).toBeNull();
  });
});
