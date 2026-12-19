// node --test. Who and where in the passkey prompt (passkeyprompt.ts, drawn by testing/pkxpromptkit.ts). At the password
// step: the site line, the vault line (which vault only), the two quiet lines ("Account, {email}" and
// "Server, {origin}", each label a visually hidden part before the value), then the field labelled "Master password" and
// described by ONE visually hidden element, "Account, {email}, Server, {origin}". No server name anywhere. An address is drawn by
// addressbreak.ts's rule (a <wbr> only after "/" and ".", each "." held with the character before it, each "-" with the
// one after it), and an email is shown without format, control and separator characters.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import type { PromptAccount } from "./passkeyprompt.ts";
import { call, FakeElement, kit, type Kit } from "./testing/pkxpromptkit.ts";

const SVG_NS = "http://www.w3.org/2000/svg";
const ORIGIN = "https://vault.example.com";
const NAMED: PromptAccount = { email: "lee@example.com", serverName: "Smith Vault", serverOrigin: ORIGIN };

/** The kit: its document makes SVG elements in the SVG namespace and text nodes, as a browser's does. */
const browserKit = (): Kit => kit();

/** The one element under the root with id [id]. */
function byId(k: Kit, id: string): FakeElement {
  const found = k.root.all().filter((e) => e.id === id);
  assert.equal(found.length, 1, `one element has id ${id}`);
  return found[0]!;
}

/** A line's value as drawn after its hidden label: a text node as its text, a held part as [text], a break as |. */
function drawnValue(line: FakeElement): string {
  const value = line.children.find((c) => c.hasClass("quiet-value"));
  assert.ok(value !== undefined, "the line has its value element");
  const [label, ...rest] = value.children;
  assert.ok(label!.hasClass("visually-hidden"), "the value starts with its visually hidden label");
  return rest
    .map((c) => {
      if (c.tagName === "#TEXT") return c.textContent;
      if (c.tagName === "WBR") return "|";
      assert.ok(c.tagName === "SPAN" && c.hasClass("addr-hold"), `a held part is a span.addr-hold, not ${c.tagName}.${c.className}`);
      return `[${c.textContent}]`;
    })
    .join("");
}

const verifiedSignIn = call({ kind: "signIn", candidates: [{ ref: 1, accountName: "sam@example.com" }], verify: true });

test("the password step: the site line, the vault line, the two quiet lines, the field labelled \"Master password\" and described by the account and the server", () => {
  const k = browserKit();
  void k.ask(verifiedSignIn, NAMED);
  const site = k.one("pk-line");
  const vault = k.one("pk-vault");
  const lines = k.each("quiet-line");
  const label = k.one("pk-field-label");
  const field = k.one("pk-pw");
  assert.equal(site.textContent, "Account on the site: sam@example.com", "the site line, unchanged");
  assert.equal(vault.textContent, "From your personal vault", "the vault line names only which vault");
  assert.deepEqual(
    lines.map((l) => l.textContent),
    ["Account, lee@example.com", "Server, https://vault.example.com"],
    "each line reads as its label, then its value",
  );
  assert.deepEqual(
    lines.map((l) => l.all().filter((e) => e.hasClass("visually-hidden")).map((e) => e.textContent)),
    [["Account, "], ["Server, "]],
    "the labels are visually hidden parts before the values",
  );
  assert.equal(label.textContent, "Master password");
  assert.equal(label.htmlFor, field.id, "the label is the field's");
  const desc = byId(k, field.getAttribute("aria-describedby") ?? "");
  assert.ok(desc.hasClass("visually-hidden"), "the description is one visually hidden element");
  assert.equal(desc.textContent, "Account, lee@example.com, Server, https://vault.example.com");
  const order = k.root.all();
  const at = (e: FakeElement): number => order.indexOf(e);
  const ask = k.one("pk-verify");
  assert.ok(
    at(site) < at(vault) && at(vault) < at(lines[0]!) && at(lines[0]!) < at(lines[1]!) && at(lines[1]!) < at(ask) && at(ask) < at(label) && at(label) < at(field),
    "site, vault, account, server, the ask, label, field: the vault's who and where as one group, the ask on its field",
  );
  assert.ok(!k.root.textContent.includes("Smith Vault"), "no server name anywhere in the step");
  // The site line and the server line never read as each other.
  assert.ok(!site.hasClass("quiet-line") && !lines[1]!.hasClass("pk-line"), "the site line keeps its own face");
  assert.ok(lines[1]!.hasClass("quiet-address") && !lines[0]!.hasClass("quiet-address"), "only the server line takes the fixed-width face");
});

test("a create's password step: the vault line says where the passkey is saved, the quiet lines and the field as at a sign-in", () => {
  const k = browserKit();
  void k.ask(call({ verify: true }), NAMED);
  assert.equal(k.one("pk-vault").textContent, "Will be saved in your personal vault");
  assert.deepEqual(k.each("quiet-line").map((l) => l.textContent), ["Account, lee@example.com", "Server, https://vault.example.com"]);
  assert.equal(k.one("pk-field-label").textContent, "Master password");
  assert.ok(!k.root.textContent.includes("Smith Vault"));
});

test("the icons: inline SVG in the SVG namespace, hidden from screen readers, person then server, at 13 by 13", () => {
  const k = browserKit();
  void k.ask(verifiedSignIn, NAMED);
  const icons = k.each("quiet-line").map((l) => l.children[0]!);
  for (const svg of icons) {
    assert.equal(svg.tagName, "SVG");
    assert.equal((svg as unknown as { ns: string }).ns, SVG_NS);
    assert.equal(svg.getAttribute("aria-hidden"), "true");
    assert.equal(svg.getAttribute("class"), "quiet-icon");
    assert.equal(svg.getAttribute("width"), "13");
    assert.equal(svg.getAttribute("height"), "13");
    assert.equal(svg.getAttribute("viewBox"), "0 0 24 24");
    assert.equal(svg.getAttribute("fill"), "none");
    assert.equal(svg.getAttribute("stroke"), "currentColor");
    assert.equal(svg.getAttribute("stroke-width"), "2");
    assert.equal(svg.getAttribute("stroke-linecap"), "round");
    assert.equal(svg.getAttribute("stroke-linejoin"), "round");
  }
  assert.deepEqual(icons[0]!.children.map((c) => c.tagName), ["PATH", "CIRCLE"]);
  assert.equal(icons[0]!.children[0]!.getAttribute("d"), "M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2");
  assert.deepEqual(icons[1]!.children.map((c) => c.tagName), ["RECT", "RECT", "LINE", "LINE"]);
  assert.equal(icons[1]!.children[3]!.getAttribute("y1"), "18");
});

test("a lookalike origin is drawn whole, with a break only after \"/\" and \".\", each \".\" held with the character before it", () => {
  const k = browserKit();
  void k.ask(verifiedSignIn, { email: "lee@example.com", serverName: null, serverOrigin: "https://andvaripass.com.evil.example" });
  const server = k.each("quiet-line")[1]!;
  assert.equal(drawnValue(server), "https[://]|andvaripas[s.]|co[m.]|evi[l.]|example");
  assert.equal(server.textContent, "Server, https://andvaripass.com.evil.example", "the parts add no character");
  assert.equal(byId(k, k.one("pk-pw").getAttribute("aria-describedby") ?? "").textContent, "Account, lee@example.com, Server, https://andvaripass.com.evil.example");
});

test("each \"-\" is held with the character after it", () => {
  const k = browserKit();
  void k.ask(verifiedSignIn, { email: "lee@example.com", serverName: null, serverOrigin: "https://andvari-pass.example" });
  assert.equal(drawnValue(k.each("quiet-line")[1]!), "https[://]|andvari[-p]as[s.]|example");
});

test("the email is shown and spoken without format, control and separator characters, trimmed, never cut", () => {
  const k = browserKit();
  const raw = ` lee${String.fromCodePoint(0x202e)}@exa${String.fromCodePoint(0x200b)}mple.com${String.fromCodePoint(0x0a)}`;
  void k.ask(verifiedSignIn, { email: raw, serverName: null, serverOrigin: ORIGIN });
  const account = k.each("quiet-line")[0]!;
  assert.equal(account.textContent, "Account, lee@example.com");
  assert.equal(drawnValue(account), "lee@exampl[e.]|com");
  assert.equal(byId(k, k.one("pk-pw").getAttribute("aria-describedby") ?? "").textContent, "Account, lee@example.com, Server, https://vault.example.com");
});

test("the unlock in place: the quiet lines above the field labelled \"Master password\", described by the account and the server", () => {
  const k = browserKit();
  void k.ask(call({ locked: true }), NAMED);
  assert.deepEqual(k.each("quiet-line").map((l) => l.textContent), ["Account, lee@example.com", "Server, https://vault.example.com"]);
  assert.equal(k.one("pk-field-label").textContent, "Master password");
  assert.equal(byId(k, k.one("pk-pw").getAttribute("aria-describedby") ?? "").textContent, "Account, lee@example.com, Server, https://vault.example.com");
  assert.ok(!k.root.textContent.includes("Smith Vault"));
});

test("no server known: no server line, and the description is the account alone", () => {
  const k = browserKit();
  void k.ask(verifiedSignIn, { email: "lee@example.com", serverName: "Smith Vault", serverOrigin: "" });
  assert.deepEqual(k.each("quiet-line").map((l) => l.textContent), ["Account, lee@example.com"]);
  assert.equal(byId(k, k.one("pk-pw").getAttribute("aria-describedby") ?? "").textContent, "Account, lee@example.com");
  assert.ok(!k.root.textContent.includes("Smith Vault"));
});
