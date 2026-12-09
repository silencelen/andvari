import { describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import * as ext from "../../../extension/src/itemclosed";
import * as web from "./itemclosed";

/**
 * The extension's worker keeps its items in the same closed form as the web vault. It cannot import the web module, so
 * it holds its own copy (extension/src/itemclosed.ts); these cases close the same documents with both and ask for the
 * same result, so the two field lists cannot drift apart.
 */
const docs: Record<string, unknown> = {
  "a login with every field": {
    type: "login",
    name: "bank",
    notes: "note text",
    favorite: true,
    dupeAck: "ack-1",
    check: { at: 10, result: "ok", okAt: 9, until: 20, extra: "dropped" },
    logHead: { vaultId: "v1", seq: 3, hash: "h" },
    extraTop: "unknown",
    login: {
      username: "alice",
      password: "pw-a1",
      totp: "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP",
      uris: ["https://bank.example", 7, "androidapp://x"],
      passwordHistory: [{ password: "pw-b1", retiredAt: 1 }],
      extraLogin: "unknown",
      passkey: { credentialId: "c", rpId: "bank.example", rpName: "Bank", userHandle: "u", userName: "alice", userDisplayName: "Alice", alg: -7, createdAt: 5, privateKey: "pk", extraPasskey: "x" },
    },
    attachments: [{ id: "a1", name: "scan.pdf", size: 12, fileKey: "fk", extraAttachment: "x" }],
  },
  "a login with nothing set": { type: "login", name: "empty", login: {} },
  "a login that is not an object": { type: "login", name: "odd", login: "x" },
  "a card with every field": {
    type: "card",
    name: "everyday",
    card: { number: "4539 5787 6362 1486", expMonth: "4", expYear: "2031", securityCode: "739", cardholderName: "Holder", postalCode: "12345", brand: "visa", extraCard: "x" },
  },
  "a card with no number": { type: "card", name: "blank", card: { expMonth: "4" } },
  "a card of an unknown brand": { type: "card", name: "other", card: { number: "9999 0000 1111" } },
  "a card that is null": { type: "card", name: "null", card: null },
  "a secure note": { type: "note", name: "n", notes: "body", check: null },
};

describe("the extension's closed form is the web vault's", () => {
  it("has the same mark and the same notes rule", () => {
    expect(ext.CLOSED_MARK).toBe(web.CLOSED_MARK);
    expect(ext.NOTES_KEPT_FOR_SEARCH).toBe(web.NOTES_KEPT_FOR_SEARCH);
  });

  for (const [what, doc] of Object.entries(docs)) {
    it(`closes ${what} to the same document`, () => {
      const fromWeb = web.closeItemDoc(structuredClone(doc) as ItemDoc);
      const fromExt = ext.closeItemDoc(structuredClone(doc) as ext.ClosableDoc);
      expect(fromExt).toStrictEqual(fromWeb);
      expect(ext.isClosedDoc(fromExt)).toBe(true);
      expect(ext.closedFacts(fromExt)).toStrictEqual(web.closedFacts(fromWeb));
      expect(ext.closeItemDoc(fromExt)).toBe(fromExt);
      expect(ext.hasTotp(fromExt)).toBe(web.hasTotp(fromWeb));
    });
  }

  it("makes the same mark of a value under the same key", async () => {
    const key = await web.newMarkKey();
    expect(await ext.markOf(key, "pw-a1")).toBe(await web.markOf(key, "pw-a1"));
    const own = await ext.newMarkKey();
    expect(own.extractable).toBe(false);
    expect(own.usages).toStrictEqual(["sign"]);
  });
});
