// node --test. The open vault's popup says what became of a change made elsewhere that a save met (testing/popupkit.ts:
// popup.ts as the desktop bundle against a stand-in DOM): each copy notice of the status answer is a line of its own above
// the vault view, with a Dismiss at its end. Where no copy of that change was made, the line is in the danger strip; where
// the copy is there without some files, or the change is in the item's history, it is on the calm plate. A line stands at
// every opening until it is dismissed: the popup's result line would be written over by the next message, a password
// warning at the same opening for one, and nobody would have read it. A copy that still waits is said on the result line at
// every opening, as before. The box of the lines is a live region: a screen reader reads out a line that is put into it,
// so the box is there from the first paint, and a line that stands is never put in again.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { reuseWarning } from "./reusealert.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const EMAIL = "alice@example.com";
type Drawn = Record<string, any>;
type Sent = Record<string, any>;

/** A change that a save replaced, with no copy of it to make; a copy without one of its files; and values put back over
 *  changes made elsewhere, which the items' history holds. */
const REPLACED = { copyId: "copy-replaced", kind: "save", itemName: "Webmail", fileNames: [], dropped: "replacedUnopened" };
const LEFT_OUT = { copyId: "copy-left-out", kind: "save", itemName: "Bank", fileNames: ["scan.pdf"], later: "answer" };
const SAVED_OVER = { copyId: "copy-saved-over", kind: "save", itemName: "Router", fileNames: [], savedOver: { vaultId: "v", itemIds: ["i"], vaultName: "Family" } };
const REPLACED_WORDS = "A change made elsewhere to “Webmail” was replaced when you saved it in this browser. andvari couldn't open that change here, so it has no copy of it. Look in the item's history in the web vault or an andvari app: it may open there.";
const WAITING = { copyId: "copy-waits", kind: "save", itemName: "Forum" };

const open = (extra: Record<string, unknown> = {}): Record<string, unknown> => ({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [], ...extra });

/** A worker at a server in force, over an empty vault. [notices] is what the worker holds: a dismissal it takes ([dismissed])
 *  removes the ones named, as the worker's own does. Every message goes to [sent]. */
function worker(status: () => Record<string, unknown>, sent: Sent[], o: { reuse?: number; dismissed?: { ok: boolean } } = {}): Answer {
  let reuse = o.reuse;
  return (msg: Sent) => {
    sent.push(JSON.parse(JSON.stringify(msg)) as Sent); // a copy of the page's message, in the test's own objects
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return status();
      case "matches":
        return { locked: false, matches: [] };
      case "allItems":
      case "cardItems":
        return { locked: false, items: [] };
      case "cardFillOffers":
        return { fillable: false, origin: null, frames: [], pageFormOnly: false };
      case "reuseNotice": {
        const count = reuse;
        reuse = undefined; // said once, as the worker says it
        return count === undefined ? null : { count };
      }
      case "dismissCopyNotices":
        return o.dismissed ?? { ok: true };
      case "lock":
        return { ok: true };
      default:
        return undefined;
    }
  };
}
const lines = (p: Drawn): Drawn[] => (p.byId("copy-notices").children ?? []) as Drawn[];
/** The lines as drawn, as plain values: each one's tone, role, words and presses. */
const shown = (p: Drawn) => lines(p).map((l) => ({ className: l.className, role: l.getAttribute("role"), text: l.textContent, presses: (l.children as Drawn[]).map((b) => `${b.type} ${b.className} ${b.textContent}`) }));
/** The words of each line put into the box from now on: what a screen reader reads out. The stand-in page has no
 *  removeChild: the box gets one that takes out just that line, as a page's does. */
function readOut(p: Drawn): string[] {
  const box = p.byId("copy-notices") as Drawn;
  const read: string[] = [];
  const put = (name: "append" | "replaceChildren"): void => {
    const real = box[name] as (...n: Drawn[]) => void;
    box[name] = (...n: Drawn[]) => (read.push(...n.map((l) => l.textContent as string)), real(...n));
  };
  put("append");
  put("replaceChildren");
  box.removeChild = (n: Drawn) => (box.children.splice(box.children.indexOf(n), 1), n);
  return read;
}
const PRESS = [`button link item-replay-dismiss ${T.ITEM_REPLAY_DISMISS}`];
/** Any press that makes the popup read the status again. */
async function again(p: Drawn): Promise<void> {
  const asked = (): number => p.sent.filter((m: Sent) => m.type === "status").length;
  const before = asked();
  await p.byId("card-notice-later").fire("click");
  await p.settle(100);
  assert.ok(asked() > before, "rig: the status was read again");
}
const dismissals = (sent: Sent[]): unknown[] => sent.filter((m) => m.type === "dismissCopyNotices").map((m) => m.copyIds);

async function withPopup(answer: Answer, body: (p: Drawn, read: string[]) => Promise<void>): Promise<void> {
  const p: Drawn = await drawPopup(answer);
  try {
    await p.settle(150);
    assert.deepEqual(p.errors, [], "the popup loaded");
    await body(p, readOut(p));
  } finally {
    p.dispose();
  }
}

test("each copy notice is a line of its own with a Dismiss: no copy of the change in the danger strip, the others on the calm plate", async () => {
  await withPopup(worker(() => open({ copyNotices: [REPLACED, LEFT_OUT, SAVED_OVER] }), []), async (p) => {
    const drawn = shown(p);
    assert.deepEqual(
      drawn.map((l) => l.className),
      ["must-change-strip grants-waiting", "msg info item-replay-note", "msg info item-replay-note"],
    );
    assert.equal(drawn[0]!.text, REPLACED_WORDS);
    assert.ok(drawn[1]!.text.startsWith("Your earlier change was saved. “Bank” also changed elsewhere"), drawn[1]!.text);
    assert.ok(drawn[1]!.text.includes("scan.pdf"), "the file that was left out is named");
    assert.ok(drawn[2]!.text.includes("Router"), drawn[2]!.text);
    for (const l of drawn) assert.deepEqual([l.role, l.presses], [null, PRESS], `the box is the live region, not the line: ${l.text}`);
    assert.equal(p.byId("msg").hidden, true, "and the result line is free for what the person does next");
  });
});

// Would catch: the line counted as read the moment it is drawn, by a popup that closes at the first click outside it.
test("drawing a line doesn't dismiss it: the next opening shows it again", async () => {
  const sent: Sent[] = [];
  for (let opening = 1; opening <= 2; opening++)
    await withPopup(worker(() => open({ copyNotices: [REPLACED] }), sent), async (p) => {
      assert.deepEqual(shown(p).map((l) => l.text), [REPLACED_WORDS], `opening ${opening}`);
    });
  assert.deepEqual(dismissals(sent), [], "nobody dismissed it");
});

// Would catch: the only word about a replaced change written over in the same moment it was drawn.
test("a password warning at the same opening: both can be read", async () => {
  await withPopup(worker(() => open({ copyNotices: [REPLACED] }), [], { reuse: 2 }), async (p) => {
    assert.equal(p.byId("msg").textContent, reuseWarning(2), "rig: the warning is on the result line");
    assert.deepEqual(shown(p).map((l) => l.text), [REPLACED_WORDS]);
  });
});

test("Dismiss sends the worker that line's copy and nothing else; the line goes, and the focus is on the next line's Dismiss, then on the search", async () => {
  const sent: Sent[] = [];
  await withPopup(worker(() => open({ copyNotices: [LEFT_OUT, REPLACED] }), sent), async (p, read) => {
    const press = (at: number): Drawn => {
      const b = (lines(p)[at]?.children as Drawn[] | undefined)?.[0];
      assert.ok(b !== undefined, "the line stands, with its Dismiss");
      return b;
    };
    const before = sent.length;
    await press(0).fire("click");
    await p.settle(50);
    assert.deepEqual(sent.slice(before), [{ type: "dismissCopyNotices", copyIds: [LEFT_OUT.copyId] }]);
    assert.deepEqual(shown(p).map((l) => l.text), [REPLACED_WORDS]);
    assert.equal(p.page.active === press(0), true, "the focus is on the Dismiss now in its place");
    await press(0).fire("click");
    await p.settle(50);
    assert.deepEqual(dismissals(sent), [[LEFT_OUT.copyId], [REPLACED.copyId]]);
    assert.equal(lines(p).length, 0);
    assert.equal(p.page.active === p.byId("search"), true, "with no line left, the focus is on the search");
    assert.deepEqual(read, [], "and no line was put in again, to be read out once more");
  });
});

test("a Dismiss the worker refuses leaves the line where it stands", async () => {
  await withPopup(worker(() => open({ copyNotices: [REPLACED] }), [], { dismissed: { ok: false } }), async (p) => {
    const press = (lines(p)[0]?.children as Drawn[] | undefined)?.[0];
    assert.ok(press !== undefined, "the line stands, with its Dismiss");
    await press.fire("click");
    await p.settle(50);
    assert.deepEqual(shown(p).map((l) => l.text), [REPLACED_WORDS]);
  });
});

// Would catch: a line read out again at every read of the status, or a new one put in with the others.
test("a line is put in once, however often the popup reads the status again; a new one is put in alone, and one that is settled goes", async () => {
  let notices: unknown[] = [REPLACED];
  await withPopup(worker(() => open({ copyNotices: notices }), []), async (p, read) => {
    const first = lines(p)[0];
    assert.ok(first !== undefined, "rig: the line is drawn");
    await again(p);
    assert.deepEqual([lines(p)[0] === first, read], [true, []], "the line is the one drawn first");
    notices = [REPLACED, LEFT_OUT];
    await again(p);
    assert.deepEqual([lines(p)[0] === first, shown(p).length, read], [true, 2, [shown(p)[1]!.text]], "only the new line is read out");
    notices = [LEFT_OUT];
    await again(p);
    assert.deepEqual([shown(p).map((l) => l.text), read.length], [[read[0]], 1]);
  });
});

test("control: nothing is drawn while locked or with none to say, and a lock takes the lines off", async () => {
  for (const s of [open(), open({ copyNotices: [] }), { ...lockedStatus, copyNotices: [REPLACED] }])
    await withPopup(worker(() => s, []), async (p) => assert.deepEqual(shown(p), []));
  let status = open({ copyNotices: [REPLACED] });
  await withPopup(worker(() => status, []), async (p) => {
    status = { ...lockedStatus };
    await p.byId("lock").fire("click");
    await p.settle(150);
    assert.deepEqual([shown(p), p.byId("copy-notices").textContent.includes("Webmail")], [[], false], "no name of an item is left in the locked popup");
  });
});

test("control: a copy that still waits is said on the result line at every opening, and nothing dismisses it", async () => {
  const sent: Sent[] = [];
  await withPopup(worker(() => open({ copiesWaiting: [WAITING] }), sent), async (p) => {
    assert.equal(p.byId("msg").textContent, fillApproved(T.COPY_WAITS, "Forum"));
    assert.deepEqual([shown(p), dismissals(sent)], [[], []]);
  });
});

test("the lines stand above the vault view, right after the item lines, with their Dismiss as theirs", () => {
  const read = (f: string): string => readFileSync(fileURLToPath(new URL(f, import.meta.url)), "utf8");
  const html = read("../popup.html").replace(/<!--[\s\S]*?-->/g, "");
  assert.match(html, /<div id="item-replay" hidden><\/div>\s*<div id="copy-notices" role="status" aria-atomic="false"><\/div>/, "a live region, there and not hidden before any line comes in; only what comes in is read out");
  assert.ok(html.indexOf('id="copy-notices"') < html.indexOf('id="unlocked"'), "above the vault view");
  const css = read("../popup.css").replace(/\/\*[\s\S]*?\*\//g, "");
  const rules = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((m) => ({ on: m[1]!.split(",").map((s) => s.trim()), says: m[2]!.trim() }));
  assert.ok(!read("./popup.ts").includes('el("copy-notices").hidden') && !rules.some((r) => /display: *none/.test(r.says) && r.on.some((on) => on.includes("copy-notices"))), "and nothing hides it");
  const ofItems = rules.flatMap((r) => r.on.filter((s) => s.startsWith("#item-replay ")).map((s) => [s.replace("#item-replay ", ""), r.says] as const));
  assert.ok(ofItems.length >= 4, "rig: the item lines have rules of their own");
  for (const [on, says] of ofItems) assert.ok(rules.some((r) => r.says === says && r.on.includes(`#copy-notices ${on}`)), `#copy-notices ${on} is as the item lines' own`);
});
