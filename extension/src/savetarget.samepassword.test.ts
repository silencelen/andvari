// node --test. The save decision at a press (resolveSaveAction, the one decision both the banner's press and the
// unlock's landing of a locked Save go through) never turns an unchanged password into an update: a login whose stored
// password equals the caught one is nothing to save, whether the banner named that login (an Update offer) or the match
// was found at the press (same site, same username). A changed password still updates, and a new username still makes
// a new login, even when it reuses a stored password.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { resolveSaveAction } from "./savetarget.ts";

const PERSONAL = "personal-vault";
const login = (itemId: string, username: string, password: string, vaultId = PERSONAL) => ({ itemId, vaultId, doc: { login: { username, password } } });

test("an Update offer whose login already holds the caught password: nothing to save", () => {
  const alice = login("a", "alice@example.com", "P_A");
  assert.deepEqual(resolveSaveAction(alice, [alice], "alice@example.com", "P_A", PERSONAL), { kind: "suppress" });
});

test("an Update offer for a password-only page whose login already holds the caught password: nothing to save", () => {
  const alice = login("a", "alice@example.com", "P_A");
  assert.deepEqual(resolveSaveAction(alice, [alice], "", "P_A", PERSONAL), { kind: "suppress" });
});

test("same site and same username found at the press, the stored password equal to the caught one: nothing to save", () => {
  const alice = login("a", "alice@example.com", "P_A");
  const bob = login("b", "bob@example.com", "P_B");
  assert.deepEqual(resolveSaveAction(undefined, [bob, alice], "alice@example.com", "P_A", PERSONAL), { kind: "suppress" });
  assert.deepEqual(resolveSaveAction(undefined, [alice], "alice@example.com", "P_A"), { kind: "suppress" }, "a caller that names no personal vault");
});

test("control: a changed password updates the login, named by the banner or found at the press", () => {
  const alice = login("a", "alice@example.com", "P_A");
  assert.deepEqual(resolveSaveAction(alice, [alice], "alice@example.com", "P_NEW", PERSONAL), { kind: "update", target: alice });
  assert.deepEqual(resolveSaveAction(undefined, [alice], "alice@example.com", "P_NEW", PERSONAL), { kind: "update", target: alice });
});

test("control: a new username reusing a stored password is a new login, never dropped", () => {
  const alice = login("a", "alice@example.com", "P");
  assert.deepEqual(resolveSaveAction(undefined, [alice], "bob@example.com", "P", PERSONAL), { kind: "create" });
});
