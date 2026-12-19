// node --test. Who and where in the popup's own sign-in (popup.ts drawn by testing/popupkit.ts): the password field's label
// is "Master password" always; the server it signs in to is ONE quiet line above the email field, its origin as the
// browser serialises it (never a name the server gives itself), read as "Server, {origin}"; the password field is
// described by one visually hidden element, "Server, {origin}" while the email is empty and
// "Account, {email}, Server, {origin}" as it is typed. With no server known: no line and no description.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

type El = Record<string, unknown>;
const fire = (e: El, type: string) => (e.fire as (t: string) => Promise<unknown>)(type);
/** Every text in [e] and what was put in it, joined as drawn (no separator: the parts add no character). */
const flat = (e: El): string => String(e.textContent ?? "") + ((e.children as El[] | undefined) ?? []).map(flat).join("");
const attr = (e: El, n: string): unknown => (e.getAttribute as (n: string) => unknown)(n);

const server = (url: string, status: Record<string, unknown> = {}): Answer => (msg) => {
  switch (msg.type) {
    case "serverInfo":
      return { url, name: "Smith Vault", trustedStore: true, block: null };
    case "status":
      return { ...lockedStatus, ...status };
    default:
      return undefined;
  }
};

test("the sign-in: the server line alone above the email field, the label \"Master password\", the description the server alone, then the account and the server as the email is typed", async () => {
  const p = await drawPopup(server("https://vault.example.com/"));
  try {
    await p.settle(150);
    const lines = p.byId("master-quiet");
    assert.equal(lines.hidden, false, "the server line is shown");
    const drawn = lines.children as El[];
    assert.equal(drawn.length, 1, "the server line alone: the email is its own field");
    assert.equal(flat(drawn[0]!), "Server, https://vault.example.com", "the origin as the browser serialises it, no path");
    assert.equal(p.byId("password-label").textContent, "Master password");
    const field = p.byId("password");
    assert.equal(attr(field, "aria-describedby"), "password-desc");
    const desc = p.byId("password-desc");
    assert.equal(desc.textContent, "Server, https://vault.example.com", "the server alone while no email is typed");
    const email = p.byId("email");
    email.value = `lee${String.fromCodePoint(0x200b)}@example.com`;
    await fire(email, "input");
    assert.equal(desc.textContent, "Account, lee@example.com, Server, https://vault.example.com", "the account and the server as the email is typed, cleaned");
    assert.equal(p.byId("password-label").textContent, "Master password", "the label never takes the email");
    email.value = "";
    await fire(email, "input");
    assert.equal(desc.textContent, "Server, https://vault.example.com", "back to the server alone when the email is emptied");
    for (const e of [lines, desc, p.byId("password-label")]) assert.ok(!flat(e).includes("Smith Vault"), "no server name");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a locked account whose email the worker holds: the email is in its field, the server line alone, the description the account and the server", async () => {
  const p = await drawPopup(server("https://vault.example.com", { email: "lee@example.com" }));
  try {
    await p.settle(150);
    assert.equal(p.byId("email").value, "lee@example.com");
    assert.equal((p.byId("master-quiet").children as El[]).length, 1);
    assert.equal(p.byId("password-desc").textContent, "Account, lee@example.com, Server, https://vault.example.com");
    assert.equal(p.byId("password-label").textContent, "Master password");
  } finally {
    p.dispose();
  }
});

test("no server known: no server line, no description, the label \"Master password\"", async () => {
  const p = await drawPopup(server(""));
  try {
    await p.settle(150);
    assert.equal(p.byId("master-quiet").hidden, true);
    assert.equal(attr(p.byId("password"), "aria-describedby"), null);
    assert.equal(p.byId("password-label").textContent, "Master password");
  } finally {
    p.dispose();
  }
});
