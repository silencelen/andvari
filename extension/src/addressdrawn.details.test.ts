// node --test. The Safari build's Details box (popup.ts fillServerDetails) draws each line that ends in an address
// (the worker's server, a page's origin, a payment frame's origin, the app's server) with the address whole, by the
// address rule (trustgate.ts addressNodes): text, held pairs and break points, the words before it as text. The text
// read from the box is its lines joined by line breaks, character for character.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";
import ts from "typescript";
import { FakeDocument, type FakeElement } from "./testing/pkxpromptkit.ts";
import { addressNodes } from "./trustgate.ts";

const SERVER = "https://andvaripass.com.evil.example";
const PAGE = "https://andvari-pass.example";
const FRAME = "https://pay.andvaripass.com.evil.example";
const APP = "https://vault.andvari-pass.example";

/** popup.ts's fillServerDetails, run as it is written, with the real address rule and the popup's other calls stood
 *  in for; the box it draws into. */
async function drawnDetails(): Promise<FakeElement> {
  const sf = ts.createSourceFile("popup.ts", readFileSync(new URL("./popup.ts", import.meta.url), "utf8"), ts.ScriptTarget.Latest, true);
  const fn = sf.statements.find((s): s is ts.FunctionDeclaration => ts.isFunctionDeclaration(s) && s.name?.text === "fillServerDetails");
  assert.ok(fn !== undefined, "popup.ts has fillServerDetails");
  const js = ts.transpileModule(fn.getText(sf), { compilerOptions: { target: ts.ScriptTarget.ES2022 } }).outputText;
  const doc = new FakeDocument();
  const self: Record<string, unknown> = {
    document: doc,
    addressNodes,
    ask: async () => ({ stage: "ready", store: true, url: SERVER, native: "ok", pageOrigin: PAGE, providerFrame: FRAME }),
    backgroundBootLines: async () => [],
    askAppServerDetailed: async () => ({ call: "ok", answer: { kind: "set", url: APP } }),
    nativeSender: () => ({}),
    IOS_APP_BUNDLE_ID: "app",
  };
  vm.runInNewContext(js, self);
  const body = doc.createElement("div");
  await (self.fillServerDetails as (b: unknown, silent: boolean) => Promise<void>)(body, false);
  return body;
}

test("the Details box draws each address whole by the address rule, and its text is the lines as written", async () => {
  const body = await drawnDetails();
  const lines = body.textContent.split("\n");
  for (const want of [`Worker's server: ${SERVER}`, `Page origin: ${PAGE}`, `Payment frame origin: ${FRAME}`, `App ask (popup): ok; answer: ${APP}`]) {
    assert.ok(lines.includes(want), `a line reads exactly "${want}"`);
  }
  assert.ok(!body.textContent.includes("…"), "never cut");
  const kids = body.children;
  const held = kids.filter((k) => k.tagName === "SPAN");
  assert.ok(held.length > 0 && held.every((k) => k.className === "addr-hold"), "the addresses carry held pairs");
  assert.ok(held.every((k) => /^(?:[^.-]\.|-[^.-]|:\/\/)$/u.test(k.textContent)), "a held pair: a \".\" with the character before it, a \"-\" with the one after it, or \"://\"");
  kids.forEach((k, i) => {
    if (k.tagName === "WBR") assert.match(kids[i - 1]?.textContent ?? "", /[./]$/, "a break point only after \".\" or \"/\"");
  });
  assert.ok(kids.filter((k) => k.tagName === "WBR").length >= 12, "every address has its break points");
});
