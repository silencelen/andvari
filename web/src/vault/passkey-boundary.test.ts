// The rule itself, asked directly: with no personal vault id in force, a login holding a passkey is refused a move and a
// copy into any other vault (it cannot be told whether it leaves the personal vault, so it never leaves); a login
// without one, or an item that stays where it is, is untouched. An integer written with a fraction or an exponent (as
// JSON reads it) counts as that integer, the same as the command-line tool reads it.
import { describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { docAcrossVaults, passkeyOf, PasskeyStaysPersonalError } from "./passkey-boundary";

const RECORD =
  '{"credentialId":"X1yz3kOC7zdKePj0iIWgVA","rpId":"example.com","userHandle":"UsDL98hOkjE","userName":"sam","alg":-7,"privateKey":"pk-a1","createdAt":1764979200000}';
const loginWith = (record: string): ItemDoc => JSON.parse(`{"type":"login","name":"Shed","login":{"username":"sam","passkey":${record}}}`) as ItemDoc;

describe("no personal vault id in force", () => {
  for (const none of ["", null]) {
    for (const move of [true, false]) {
      for (const to of ["vault-b", "vault-c"]) {
        it(`a ${move ? "move" : "copy"} of a login with a passkey into ${to} is refused (id ${JSON.stringify(none)})`, () => {
          let thrown: unknown = null;
          try {
            docAcrossVaults(loginWith(RECORD), "vault-a", to, none, move);
          } catch (e) {
            thrown = e;
          }
          expect(thrown).toBeInstanceOf(PasskeyStaysPersonalError);
          expect((thrown as PasskeyStaysPersonalError).move).toBe(move);
        });
      }
    }

    it(`a login without one travels as it is (id ${JSON.stringify(none)})`, () => {
      const doc = loginWith('"no record"');
      expect(docAcrossVaults(doc, "vault-a", "vault-b", none, true)).toBe(doc);
    });

    it(`an item that stays in its vault is untouched (id ${JSON.stringify(none)})`, () => {
      const doc = loginWith(RECORD);
      expect(docAcrossVaults(doc, "vault-a", "vault-a", none, false)).toBe(doc);
    });
  }
});

describe("integers as JSON reads them", () => {
  for (const [what, record] of [
    ["alg -7.0", RECORD.replace('"alg":-7', '"alg":-7.0')],
    ["alg -7e0", RECORD.replace('"alg":-7', '"alg":-7e0')],
    ["createdAt with .0", RECORD.replace("1764979200000", "1764979200000.0")],
    ["createdAt with an exponent", RECORD.replace("1764979200000", "1.7649792E12")],
  ] as const) {
    it(`${what} is a passkey`, () => {
      expect(passkeyOf(loginWith(record))).not.toBeNull();
    });
  }

  it("alg -7.5 is no passkey", () => {
    expect(passkeyOf(loginWith(RECORD.replace('"alg":-7', '"alg":-7.5')))).toBeNull();
  });
});
