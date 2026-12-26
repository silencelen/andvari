// The passkey window's lines that name the site (the question line, the confirm-it's-you line and the last state) draw
// the site by the address rule: its words as text, the site whole, each "." held with the character before it and each
// "-" with the character after it, a break point only after "." or "/", and the line's text the raw words. The window's
// style keeps these lines free of any cut and holds each pair on one line.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { call, kit, type FakeElement } from "./testing/pkxpromptkit.ts";

const LOOKALIKE = "andvaripass.com.evil.example";
const HYPHEN = "andvari-pass.example";
/** Each site as drawn: text as is, a held pair in [brackets], a break point as |. */
const SHAPES: Record<string, string> = {
  [LOOKALIKE]: "andvaripas[s.]|co[m.]|evi[l.]|example",
  [HYPHEN]: "andvari[-p]as[s.]|example",
};

/** [line]'s children as drawn: text nodes as their text, span.addr-hold as [text], wbr as |, anything else by tag. */
function shape(line: FakeElement): string {
  return line.children
    .map((c) => {
      if (c.tagName === "#TEXT") return c.ownText;
      if (c.tagName === "WBR") return "|";
      if (c.tagName === "SPAN" && c.hasClass("addr-hold")) return `[${c.textContent}]`;
      return `<${c.tagName}>`;
    })
    .join("");
}

function drawnByTheRule(line: FakeElement, template: string, site: string, what: string): void {
  assert.equal(line.textContent, fillApproved(template, site), `${what}: the line reads as its words with the site whole`);
  assert.equal(shape(line), fillApproved(template, SHAPES[site]!), `${what}: the words as text, the site in held pairs and break points`);
  line.children.forEach((c, i) => {
    if (c.tagName === "WBR") assert.match(line.children[i - 1]?.textContent ?? "", /[./]$/, `${what}: a break point only after "." or "/"`);
  });
  assert.ok(!line.textContent.includes("…"), `${what}: nothing cut`);
}

for (const site of [LOOKALIKE, HYPHEN]) {
  test(`the question line and the confirm-it's-you line draw ${site} by the address rule`, () => {
    const k = kit();
    void k.ask(call({ site, verify: true }));
    drawnByTheRule(k.one("pk-q"), T.PASSKEY_PROMPT_CREATE_TITLE, site, "question");
    drawnByTheRule(k.one("pk-verify"), T.PASSKEY_PROMPT_VERIFY_CREATE, site, "confirm line");
  });

  test(`the locked question and the already-has question draw ${site} by the address rule`, () => {
    const locked = kit();
    void locked.ask(call({ site, locked: true }));
    drawnByTheRule(locked.one("pk-q"), T.PASSKEY_PROMPT_UNLOCK_CREATE, site, "locked question");
    const excluded = kit();
    void excluded.ask(call({ site, excluded: true }));
    drawnByTheRule(excluded.one("pk-q"), T.PASSKEY_PROMPT_ALREADY_HAS, site, "already-has question");
  });

  test(`the last state's words draw ${site} by the address rule`, () => {
    const saved = kit();
    void saved.ask(call({ site }));
    saved.prompt.end("saved", site);
    drawnByTheRule(saved.one("pk-q"), T.PASSKEY_PROMPT_SAVED, site, "saved");
    const lost = kit();
    void lost.ask(call({ site }));
    lost.prompt.linkLost();
    drawnByTheRule(lost.one("pk-q"), T.PASSKEY_PROMPT_LINK_LOST, site, "link lost");
  });
}

test("the window's style: the site lines keep overflow-wrap with no cut, and a held pair stays on one line", () => {
  const html = readFileSync(new URL("../passkey-prompt.html", import.meta.url), "utf-8");
  const rule = (selector: RegExp): string => {
    const m = new RegExp(`${selector.source}[^{]*\\{([^}]*)\\}`).exec(html);
    assert.ok(m !== null, `a rule for ${selector.source}`);
    return m[1]!;
  };
  for (const [name, body] of [
    [".pk-q", rule(/\.pk-q\s*/)],
    [".pk-verify", rule(/\.pk-line,\s*\.pk-verify,\s*\.pk-choose\s*/)],
  ] as const) {
    assert.match(body, /overflow-wrap:\s*anywhere/, `${name} keeps overflow-wrap`);
    assert.doesNotMatch(body, /break-all|text-overflow|ellipsis|line-clamp/, `${name} has no cut`);
  }
  assert.match(html, /\.addr-hold\s*\{\s*white-space:\s*nowrap;?\s*\}/, ".addr-hold holds its pair on one line");
});
