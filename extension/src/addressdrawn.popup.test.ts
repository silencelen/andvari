// node --test. The popup and the options page draw a server's origin, and the popup the hosts of its question before a
// fill on another site, by addressbreak.ts's rule (trustgate.ts addressNodes / addressSentence): whole, never cut, a
// "text" part as a text node, a "hold" part as span.addr-hold, a "break" part as a <wbr>, so a line ends only after a
// "/" or a ".", each "." held with the character before it and each "-" with the one after it, and the words around an
// address stay text. The header's origin is hidden exactly where the screen shows the full origin itself (the sign-in
// and the lock, on every road that shows the master form), and shown on every other screen; the words for no server
// always show.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { PUBLIC_INSTANCE } from "./publicinstance.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

type El = Record<string, unknown>;
const read = (p: string): string => readFileSync(new URL(p, import.meta.url), "utf-8");
const kids = (e: El): El[] => (e.children as El[] | undefined) ?? [];
const attr = (e: El, name: string): string | null => (e.getAttribute as (n: string) => string | null)(name);
const fire = (e: El, type: string, props: Record<string, unknown> = {}) => (e.fire as (t: string, p: Record<string, unknown>) => Promise<unknown>)(type, props);
const find = (e: El, ok: (x: El) => boolean): El | undefined => {
  if (ok(e)) return e;
  for (const k of kids(e)) {
    const hit = find(k, ok);
    if (hit) return hit;
  }
  return undefined;
};

const LOOKALIKE = "https://andvaripass.com.evil.example";
const LOOKALIKE_DRAWN = "https[://]|andvaripas[s.]|co[m.]|evi[l.]|example";
const HYPHEN = "https://andvari-pass.example";
const HYPHEN_DRAWN = "https[://]|andvari[-p]as[s.]|example";
const PLAIN_HYPHEN = "http://andvari-pass.example";
const PLAIN_HYPHEN_DRAWN = "http[://]|andvari[-p]as[s.]|example";

/** What the stand-in page put in [e], as drawn: a held part as [text], a break (an empty element) as |, text as it is. */
function drawnOf(e: El): string {
  return kids(e)
    .map((c) => {
      if (c.className === "addr-hold") return `[${String(c.textContent)}]`;
      assert.equal(c.className, "", `a part is text, a held span or a break, not .${String(c.className)}`);
      return c.textContent === "" ? "|" : String(c.textContent);
    })
    .join("");
}
/** The characters [e] shows: its own text and every part's, joined with nothing between (the parts add none). */
const shown = (e: El): string => String(e.textContent ?? "") + kids(e).map(shown).join("");
/** Each break in [e] comes right after a "/" or a "." (never before one, never after a "-"). */
function breaksOnlyAfterSlashOrDot(e: El): void {
  const parts = kids(e);
  parts.forEach((c, i) => {
    if (c.className !== "addr-hold" && c.textContent === "") {
      const before = String(parts[i - 1]?.textContent ?? "");
      assert.ok(before.endsWith("/") || before.endsWith("."), `a break after ${JSON.stringify(before)}`);
    }
  });
}

const at = (url: string, status: Record<string, unknown> = {}): Answer => (msg) => {
  if (msg.type === "serverInfo") return { url, name: "Smith Vault", trustedStore: true, block: null };
  if (msg.type === "status") return { ...lockedStatus, ...status };
  return undefined;
};

/** The unlocked list's reads, answered as an unlocked popup with one login asks them. */
const LOGIN = { itemId: "l1", name: "Bank", username: "alice", uris: ["https://bank.example"], siteMatch: false, hasTotp: false, readOnly: false };
function unlockedReads(msg: { type: string; [k: string]: unknown }): unknown {
  switch (msg.type) {
    case "matches":
      return { locked: false, matches: [] };
    case "allItems":
      return { locked: false, items: [LOGIN] };
    case "cardItems":
      return { locked: false, items: [] };
    case "cardFillOffers":
      return { fillable: false, origin: null, frames: [], pageFormOnly: false };
    default:
      return undefined;
  }
}
const unlockedAt = (url: string): Answer => (msg) => {
  if (msg.type === "serverInfo") return { url, name: "Smith Vault", trustedStore: true, block: null };
  if (msg.type === "status") return { ...lockedStatus, unlocked: true, count: 1, email: "alice@example.com" };
  return unlockedReads(msg);
};

for (const [origin, drawn] of [
  [LOOKALIKE, LOOKALIKE_DRAWN],
  [HYPHEN, HYPHEN_DRAWN],
] as const) {
  test(`the header draws ${origin} whole by the address rule, title and name the full origin`, async () => {
    const p = await drawPopup(at(origin));
    try {
      await p.settle(150);
      const head = p.byId("server-origin");
      assert.equal(drawnOf(head), drawn);
      assert.equal(shown(head), origin, "the parts add no character and cut none");
      assert.ok(!shown(head).includes("…"), "no ellipsis anywhere");
      assert.equal(head.title, origin);
      assert.equal((head.getAttribute as (n: string) => unknown)("aria-label"), `Connected server: ${origin}`);
      assert.equal((head.getAttribute as (n: string) => unknown)("role"), "note");
    } finally {
      p.dispose();
    }
  });
}

test("the sign-in shows the full origin in its server line, so the header's origin is hidden there", async () => {
  const p = await drawPopup(at(LOOKALIKE));
  try {
    await p.settle(150);
    assert.equal(p.byId("master-quiet").hidden, false, "the sign-in's server line is shown");
    assert.equal(p.byId("server-origin").hidden, true, "the header's origin is hidden on the sign-in");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the lock with the email known shows the full origin in its server line, so the header's origin is hidden there", async () => {
  const p = await drawPopup(at(HYPHEN, { email: "lee@example.com" }));
  try {
    await p.settle(150);
    assert.equal(p.byId("master-quiet").hidden, false);
    assert.equal(p.byId("server-origin").hidden, true);
  } finally {
    p.dispose();
  }
});

test("a sign-in whose server line shows another origin than the header's keeps the header's origin", async () => {
  // The form's line and the header come from two asks of the worker in one render: the first ask is answered with one
  // origin and every later one with another, so whichever is asked first, the two differ.
  let asks = 0;
  const p = await drawPopup((msg) => {
    if (msg.type === "serverInfo") return { url: asks++ === 0 ? LOOKALIKE : HYPHEN, name: "Smith Vault", trustedStore: true, block: null };
    if (msg.type === "status") return lockedStatus;
    return undefined;
  });
  try {
    await p.settle(150);
    const quiet = p.byId("master-quiet");
    const head = p.byId("server-origin");
    assert.equal(quiet.hidden, false, "the sign-in's server line is shown");
    const inHead = shown(head);
    const other = inHead === LOOKALIKE ? HYPHEN : LOOKALIKE;
    assert.ok(inHead === LOOKALIKE || inHead === HYPHEN, "the header holds an origin");
    assert.ok(shown(quiet).includes(other) && !shown(quiet).includes(inHead), "the line shows the other origin");
    assert.equal(head.hidden, false, "the header keeps its origin: the screen does not show that same origin");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the unlocked list: the header's origin is shown, whole", async () => {
  const p = await drawPopup(unlockedAt(LOOKALIKE));
  try {
    await p.settle(150);
    assert.equal(p.byId("locked").hidden, true, "the unlocked list is the screen");
    const head = p.byId("server-origin");
    assert.equal(head.hidden, false, "shown on a screen that does not show the origin itself");
    assert.equal(drawnOf(head), LOOKALIKE_DRAWN);
    assert.equal(shown(head), LOOKALIKE);
  } finally {
    p.dispose();
  }
});

test("no server known: the sign-in has no server line, and the header's words show", async () => {
  const p = await drawPopup(at(""));
  try {
    await p.settle(150);
    assert.equal(p.byId("master-quiet").hidden, true);
    const head = p.byId("server-origin");
    assert.equal(head.hidden, false, "the words for no server always show");
    assert.notEqual(String(head.textContent), "", "the header says why there is no origin");
  } finally {
    p.dispose();
  }
});

test("the options page draws the origin in force by the address rule, whole", async () => {
  const p = await drawPopup((msg) => (msg.type === "serverInfo" ? { url: LOOKALIKE, name: "Smith Vault", trustedStore: true, block: null } : undefined), "../options.ts");
  try {
    await p.settle(150);
    const now = p.byId("origin-now");
    assert.equal(drawnOf(now), LOOKALIKE_DRAWN);
    assert.equal(shown(now), LOOKALIKE);
  } finally {
    p.dispose();
  }
});

test("the options page's gate draws its origin by the address rule, and nothing else writes it", async () => {
  const ts = read("./options.ts");
  assert.ok(ts.includes("gateOrigin.replaceChildren(...addressNodes(document, view.origin));"));
  assert.ok(!ts.includes("gateOrigin.textContent ="), "no second writer of the shown origin");
  const { addressNodes, trustGateView } = await import("./trustgate.ts");
  const doc = {
    createElement: (t: string) => ({ tagName: t.toUpperCase(), className: "", textContent: "" }),
    createTextNode: (t: string) => ({ tagName: "#TEXT", className: "", textContent: t }),
  } as unknown as Document;
  for (const [origin, drawn] of [
    [LOOKALIKE, LOOKALIKE_DRAWN],
    [HYPHEN, HYPHEN_DRAWN],
  ] as const) {
    const view = trustGateView(origin, { name: "x", operatorShortFp: "", switching: false });
    const nodes = addressNodes(doc, view.origin) as unknown as El[];
    for (const n of nodes) assert.ok(n.tagName === "#TEXT" || n.tagName === "WBR" || (n.tagName === "SPAN" && n.className === "addr-hold"), String(n.tagName));
    assert.equal(drawnOf({ children: nodes }), drawn);
  }
});

// The confirm-server panel: the stopped server's origin, and the public server's on the first popup.
for (const [origin, drawn] of [
  [LOOKALIKE, LOOKALIKE_DRAWN],
  [HYPHEN, HYPHEN_DRAWN],
] as const) {
  test(`the confirm-server panel draws the stopped server ${origin} whole by the address rule`, async () => {
    const block = { kind: "fork", origin };
    const p = await drawPopup((msg) => {
      if (msg.type === "serverInfo") return { url: origin, trustedStore: true, block };
      if (msg.type === "status") return lockedStatus;
      return undefined;
    });
    try {
      await p.settle(150);
      const box = p.byId("confirm-server-origin");
      assert.equal(box.hidden, false, "the panel names the origin");
      assert.equal(drawnOf(box), drawn);
      breaksOnlyAfterSlashOrDot(box);
      assert.equal(shown(box), origin, "the parts add no character and cut none");
      assert.equal(p.byId("server-origin").hidden, false, "the header's words for a stopped server show");
    } finally {
      p.dispose();
    }
  });
}

test("the first popup's confirm-server panel draws the public server's origin whole by the address rule", async () => {
  const p = await drawPopup((msg) => {
    if (msg.type === "serverInfo") return { url: "", trustedStore: true, block: { kind: "no_server" } };
    if (msg.type === "status") return lockedStatus;
    return undefined;
  });
  try {
    await p.settle(150);
    const box = p.byId("confirm-server-origin");
    assert.equal(box.hidden, false);
    assert.ok(kids(box).length > 1, "drawn as parts, not one string");
    drawnOf(box);
    breaksOnlyAfterSlashOrDot(box);
    assert.equal(shown(box), PUBLIC_INSTANCE.origin);
  } finally {
    p.dispose();
  }
});

// The question before a fill on another site: its sentence, the line naming the page's site, and the Fill press.
async function otherSiteAsked(question: { savedFor: string; page: string; domain: string | null; confirm: string }) {
  const p = await drawPopup((msg) => {
    if (msg.type === "fillFromPopup") return msg["confirmedOtherSite"] === undefined ? { needsConfirm: question } : { ok: true };
    return unlockedAt("https://vault.example")(msg);
  });
  await p.settle(200);
  const row = find(p.byId("all-list"), (e) => e.className === "item");
  assert.ok(row, "the login is listed");
  await fire(row, "click");
  await p.settle(40);
  const opener = find(p.byId("detail-body"), (e) => e.className === "primary detail-fill");
  assert.ok(opener, "the login's view has Fill");
  (opener.focus as () => void)();
  await fire(opener, "click");
  await p.settle(40);
  const boxes = p.created().filter((e) => attr(e, "role") === "alertdialog");
  assert.equal(boxes.length, 1, "one question is drawn");
  const box = boxes[0]!;
  const sentence = find(box, (e) => e.id === "other-site-question");
  const lines = kids(box).filter((k) => k !== sentence && find(k, (e) => e.className === "addr-hold") !== undefined && k.type !== "button");
  const fill = find(box, (e) => e.type === "button" && e.className === "primary");
  assert.ok(sentence && fill, "the question and its Fill press");
  return { p, sentence: sentence!, site: lines[0], fill: fill! };
}

test("the other-site question draws a lookalike page and a hyphen host whole, each by the address rule, words as text", async () => {
  const question = { savedFor: HYPHEN, page: LOOKALIKE, domain: "evil.example", confirm: "yes-l1" };
  const { p, sentence, site, fill } = await otherSiteAsked(question);
  try {
    assert.equal(drawnOf(sentence), fillApproved(T.FILL_OTHER_SITE, HYPHEN_DRAWN, LOOKALIKE_DRAWN));
    assert.equal(shown(sentence), fillApproved(T.FILL_OTHER_SITE, HYPHEN, LOOKALIKE), "the sentence reads as the raw values");
    breaksOnlyAfterSlashOrDot(sentence);
    assert.ok(site, "the line naming the page's site");
    assert.equal(drawnOf(site!), fillApproved(T.FILL_OTHER_SITE_DOMAIN, "evi[l.]|example"));
    assert.equal(shown(site!), fillApproved(T.FILL_OTHER_SITE_DOMAIN, "evil.example"));
    breaksOnlyAfterSlashOrDot(site!);
    assert.equal(drawnOf(fill), fillApproved(T.FILL_ON, LOOKALIKE_DRAWN));
    assert.equal(shown(fill), fillApproved(T.FILL_ON, LOOKALIKE));
    breaksOnlyAfterSlashOrDot(fill);
    assert.ok(![sentence, site!, fill].some((e) => shown(e).includes("…")), "nothing cut");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the other-site question on a plain-http page draws its origin by the address rule and keeps the not-secure words as text", async () => {
  const page = fillApproved(T.FILL_PAGE_NOT_SECURE, PLAIN_HYPHEN);
  const marker = T.FILL_PAGE_NOT_SECURE.slice(T.FILL_PAGE_NOT_SECURE.indexOf("{0}") + 3);
  const { p, sentence, site, fill } = await otherSiteAsked({ savedFor: HYPHEN, page, domain: null, confirm: "yes-l1" });
  try {
    assert.equal(site, undefined, "no site line without a domain");
    assert.equal(drawnOf(sentence), fillApproved(T.FILL_OTHER_SITE, HYPHEN_DRAWN, fillApproved(T.FILL_PAGE_NOT_SECURE, PLAIN_HYPHEN_DRAWN)));
    assert.equal(shown(sentence), fillApproved(T.FILL_OTHER_SITE, HYPHEN, page));
    assert.ok(kids(sentence).some((c) => String(c.textContent).startsWith(marker)), "the not-secure words are a text part of their own");
    breaksOnlyAfterSlashOrDot(sentence);
    assert.equal(drawnOf(fill), fillApproved(T.FILL_ON, fillApproved(T.FILL_PAGE_NOT_SECURE, PLAIN_HYPHEN_DRAWN)));
    assert.equal(shown(fill), fillApproved(T.FILL_ON, page));
    assert.ok(kids(fill).some((c) => String(c.textContent).startsWith(marker)), "the not-secure words are a text part of their own");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the header follows the master form shown by the PIN screen's master-password press, and shows again when it is left", async () => {
  let open = false;
  const armed = { ...lockedStatus, email: "lee@example.com", quickUnlock: { enrolled: true, armed: true, attemptsRemaining: 5, offerDismissed: true, kind: "pin" } };
  const p = await drawPopup((msg) => {
    if (msg.type === "serverInfo") return { url: HYPHEN, name: "Smith Vault", trustedStore: true, block: null };
    if (msg.type === "status") return open ? { ...lockedStatus, unlocked: true, count: 1, email: "lee@example.com" } : armed;
    if (msg.type === "unlock") return (open = true), { ok: true };
    return unlockedReads(msg);
  });
  try {
    await p.settle(150);
    assert.equal(p.byId("qu-master-form").hidden, true, "the PIN screen, with no master form");
    assert.equal(p.byId("server-origin").hidden, false, "the PIN screen does not show the origin: the header does");
    await fire(p.byId("qu-use-master"), "click");
    await p.settle(40);
    assert.equal(p.byId("qu-master-form").hidden, false, "the master form is shown");
    assert.equal(p.byId("master-quiet").hidden, false, "with its server line");
    assert.equal(p.byId("server-origin").hidden, true, "so the header's origin is hidden");
    p.byId("email").value = "lee@example.com";
    p.byId("password").value = "correct horse";
    await fire(p.byId("unlock"), "click");
    await p.settle(150);
    assert.equal(p.byId("locked").hidden, true, "the sign-in is left for the list");
    assert.equal(p.byId("server-origin").hidden, false, "the header's origin shows again");
    assert.equal(shown(p.byId("server-origin")), HYPHEN);
  } finally {
    p.dispose();
  }
});

test("every road that shows or hides the master form or the sign-in keeps the header in step", () => {
  const ts = read("./popup.ts");
  for (const opener of ['el("qu-use-master").addEventListener("click"', 'el("qu-bio-use-master").addEventListener("click"', "function renderAppLocked(", "function showConfirmServer("]) {
    const from = ts.indexOf(opener);
    assert.ok(from >= 0, opener);
    const body = ts.slice(from, ts.indexOf("\n}", from));
    assert.ok(body.includes("syncHeaderOrigin();") || body.includes("renderPasswordLabel();"), `${opener} keeps the header in step`);
  }
});

/** The body of the first CSS rule whose selector list is exactly [selector], in [css]. */
function ruleBody(css: string, selector: string): string {
  const start = css.indexOf(`${selector} {`);
  assert.ok(start >= 0, `a rule for ${selector}`);
  return css.slice(start, css.indexOf("}", start));
}
const NEVER = /break-all|text-overflow|ellipsis|line-clamp|white-space:\s*nowrap/;

test("CSS: the elements holding an origin never cut it, and a held pair never parts", () => {
  const popup = read("../popup.css");
  const options = read("../options.html");
  for (const [css, sel] of [
    [popup, ".server-origin"],
    [popup, ".confirm-server-origin"],
    [popup, "#other-site-confirm, #other-site-confirm button"],
    [options, ".origin-now"],
    [options, ".gate-origin"],
  ] as const) {
    assert.ok(!NEVER.test(ruleBody(css, sel)), `${sel} has no cut and no nowrap`);
  }
  for (const css of [popup, options]) assert.match(css, /\.addr-hold \{\s*white-space: nowrap;\s*\}/);
  assert.ok(!/break-all|text-overflow|ellipsis|line-clamp/.test(read("./popup.ts").slice(read("./popup.ts").indexOf("async function renderServerDetails("), read("./popup.ts").indexOf("async function fillServerDetails("))), "the Details box cuts nothing");
});
