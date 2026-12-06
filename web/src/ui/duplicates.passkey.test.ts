import { describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import type { VaultItem } from "../vault/store";
import * as copy from "./copy";
import { type RoleFor, duplicateClusters, planKeep } from "./duplicates";

/**
 * A login's passkey in the duplicate clean-ups: a merge or a "Keep this one" never drops the one passkey of a group (the
 * kept login carries it, as it carries the one one-time code), and a group whose logins hold different passkeys is not
 * merged, because one of them would be lost. A passkey is a well-typed `login.passkey` record; any other value there is
 * an unknown key and stays with its login.
 */

const KEY = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e";
const record = (credentialId: string) => ({
  credentialId,
  rpId: "example.com",
  userHandle: "UsDL98hOkjE",
  userName: "u@example.com",
  alg: -7,
  privateKey: KEY,
  createdAt: 1764979200000,
  "x-passkey": { kept: [1, "two", null] },
});
const PK_A = record("X1yz3kOC7zdKePj0iIWgVA");
const PK_B = record("Q2bc4lPD8aeLfQk1jJXhWB");

let seq = 0;
const login = (itemId: string, passkey?: unknown, over: Partial<NonNullable<ItemDoc["login"]>> = {}, updatedAt = ++seq): VaultItem => ({
  itemId,
  vaultId: "v1",
  rev: 1,
  updatedAt,
  formatVersion: 1,
  doc: {
    type: "login",
    name: itemId,
    login: { username: "u@example.com", password: "hunter2", uris: ["https://example.com"], ...over, ...(passkey === undefined ? {} : { passkey }) } as NonNullable<ItemDoc["login"]>,
  },
});
const noRole: RoleFor = () => null;
const passkeyIn = (doc: ItemDoc | undefined): unknown => (doc?.login as Record<string, unknown> | undefined)?.passkey;
const MERGE_PASSKEYS_DIFFER = (copy as Record<string, unknown>).MERGE_PASSKEYS_DIFFER;

describe("merge of an exact group, with passkeys", () => {
  it("one login holds a passkey: that login is kept, newer copies without one go, and the merged login carries the passkey whole", () => {
    const [c] = duplicateClusters([login("holder", PK_A, {}, 1), login("newer", undefined, {}, 50), login("newest", undefined, {}, 99)], noRole);
    expect(c!.mergeRefusal).toBeUndefined();
    expect(c!.merge!.survivorId).toBe("holder");
    expect(c!.merge!.loserIds).toEqual(["newest", "newer"]);
    expect(passkeyIn(c!.merge!.doc)).toEqual(PK_A);
  });

  it("two logins hold different passkeys: no merge, the standing line says why", () => {
    const [c] = duplicateClusters([login("a", PK_A), login("b", PK_B), login("c")], noRole);
    expect(MERGE_PASSKEYS_DIFFER).toEqual(expect.any(String));
    expect(c!.merge).toBeUndefined();
    expect(c!.mergeRefusal).toBe(MERGE_PASSKEYS_DIFFER);
  });

  it("two logins hold the same passkey: merged, and the kept login carries it", () => {
    const [c] = duplicateClusters([login("a", PK_A, {}, 5), login("b", structuredClone(PK_A), {}, 9)], noRole);
    expect(c!.mergeRefusal).toBeUndefined();
    expect(passkeyIn(c!.merge!.doc)).toEqual(PK_A);
  });

  it("an odd value where a passkey goes is no passkey: it decides nothing and stays with its login", () => {
    const [c] = duplicateClusters([login("odd", "X1yz3kOC7zdKePj0iIWgVA", {}, 1), login("newer", undefined, {}, 50)], noRole);
    expect(c!.mergeRefusal).toBeUndefined();
    expect(c!.merge!.survivorId).toBe("newer");
    expect(passkeyIn(c!.merge!.doc)).toBeUndefined();
    const [d] = duplicateClusters([login("odd", 7, {}, 1), login("real", PK_A, {}, 2)], noRole);
    expect(d!.mergeRefusal).toBeUndefined();
    expect(d!.merge!.survivorId).toBe("real");
  });
});

describe('"Keep this one" with passkeys', () => {
  const ids = ["kept", "x", "y"];

  it("the kept login holds none and exactly one other does: the kept login carries it", () => {
    const items = [login("kept", undefined, { password: "pw-new" }), login("x", PK_A, { password: "pw-old" }), login("y")];
    const { keep, keepRefusal } = planKeep(items, ids, "kept", noRole, 7);
    expect(keepRefusal).toBeUndefined();
    expect(keep!.survivorId).toBe("kept");
    expect(passkeyIn(keep!.doc)).toEqual(PK_A);
    expect(keep!.doc.login!.password).toBe("pw-new");
  });

  it("the kept login holds one: the others go to the trash with theirs, the kept one keeps its own", () => {
    const items = [login("kept", PK_A), login("x", PK_B), login("y")];
    const { keep, keepRefusal } = planKeep(items, ids, "kept", noRole, 7);
    expect(keepRefusal).toBeUndefined();
    expect(keep!.loserIds.sort()).toEqual(["x", "y"]);
    expect(passkeyIn(keep!.doc)).toEqual(PK_A);
  });

  it("the kept login holds none and two others hold different ones: refused with the same line", () => {
    const items = [login("kept"), login("x", PK_A), login("y", PK_B)];
    const { keep, keepRefusal } = planKeep(items, ids, "kept", noRole, 7);
    expect(MERGE_PASSKEYS_DIFFER).toEqual(expect.any(String));
    expect(keep).toBeUndefined();
    expect(keepRefusal).toBe(MERGE_PASSKEYS_DIFFER);
  });

  it("an odd value in another login is no passkey: nothing is carried", () => {
    const items = [login("kept"), login("x", [1, 2]), login("y")];
    const { keep } = planKeep(items, ids, "kept", noRole, 7);
    expect(passkeyIn(keep!.doc)).toBeUndefined();
  });
});
