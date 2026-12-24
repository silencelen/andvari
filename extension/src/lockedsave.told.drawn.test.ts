// node --test. The open vault's popup tells of Saves pressed on a page while andvari was locked and then lost, drawn
// (testing/popupkit.ts: popup.ts as the desktop bundle against a stand-in DOM): one line with the number, in the danger
// strip, the last of the strips above the vault view, with a Dismiss at its end. A popup closes at the first click
// outside it and the line sends the person to a site, so it stands at every opening until it is dismissed. It is never
// drawn while locked, and it goes at once with a lock. And the popup's own Lock and Sign out say to the worker whether
// they showed how many captured logins they delete, since only then has the person let those go.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { drawPopup, lockedStatus, type Answer } from "./testing/popupkit.ts";

const EMAIL = "alice@example.com";
const TELL = "3a0c0a52-7c0e-4a52-9d3f-2f4f7f1b7a10";
/** The approved words. */
const ONE = "1 login you asked andvari to save while it was locked wasn't saved, and it has been deleted. Sign in on the site again with andvari unlocked, and press Save.";
const MANY = "{0} logins you asked andvari to save while it was locked weren't saved, and they have been deleted. Sign in on each site again with andvari unlocked, and press Save.";
type Drawn = Record<string, any>;
const open = (extra: Record<string, unknown> = {}): Record<string, unknown> => ({ ...lockedStatus, unlocked: true, email: EMAIL, itemReplay: [], ...extra });
const lost = (count: number): Record<string, unknown> => open({ heldSavesLost: { count, tell: TELL } });

/** A worker at a server in force, over an empty vault; [status] is read at each status request, [dismissed] answers the
 *  Dismiss, [closed] hears the Lock and the Sign out. */
const worker =
  (status: () => Record<string, unknown>, dismissed: unknown = { ok: true }, closed: () => void = () => {}): Answer =>
  (msg) => {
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
      case "dismissHeldSavesLost":
        return dismissed;
      case "lock":
      case "signOut":
        closed();
        return { ok: true };
      default:
        return undefined;
    }
  };
// ---- reading popup.css ----
const css = readFileSync(fileURLToPath(new URL("../popup.css", import.meta.url)), "utf8").replace(/\/\*[\s\S]*?\*\//g, "");
/** What the rules for exactly [selector] say, in their order. */
const styleOf = (selector: string): string[] =>
  [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].filter((m) => m[1]!.split(",").some((s) => s.trim() === selector)).map((m) => m[2]!.trim());
/** The Dismiss of an item line that warns, the weaker selector first. */
const ITEM_LINE_PRESS = ["#item-replay .item-replay-dismiss", "#item-replay .must-change-strip .item-replay-dismiss"];
/** The rules for a strip that isn't a press while the pointer is over it, in the order they win. */
const UNDER_POINTER = [".must-change-strip", ".must-change-strip:hover", ".grants-waiting:hover"];
type Rgb = readonly number[];
/** The color --[name] in [theme]: the first :root block is the dark one, and the light one follows its media query. */
const token = (theme: "dark" | "light", name: string): Rgb => {
  const from = theme === "dark" ? css.indexOf(":root {") : css.indexOf("@media (prefers-color-scheme: light)");
  const hex = new RegExp(`--${name}\\s*:\\s*#([0-9a-fA-F]{6})`).exec(css.slice(from))?.[1];
  assert.ok(from >= 0 && hex !== undefined, `rig: --${name} is set in the ${theme} theme`);
  return [0, 2, 4].map((i) => parseInt(hex!.slice(i, i + 2), 16));
};
const named = (theme: "dark" | "light", color: string): Rgb => token(theme, /^var\(--([a-z-]+)\)$/.exec(color)?.[1] ?? color);
/** [color] at [share] over [behind], as a browser paints a color mixed with transparent. */
const over = (color: Rgb, share: number, behind: Rgb): Rgb => color.map((c, i) => Math.round(c * share + behind[i]! * (1 - share)));
/** The contrast of two colors (WCAG 2). */
const ratio = (a: Rgb, b: Rgb): number => {
  const light = (rgb: Rgb): number => {
    const [r, g, bl] = rgb.map((c) => c / 255).map((c) => (c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r! + 0.7152 * g! + 0.0722 * bl!;
  };
  const [low, high] = [light(a), light(b)].sort((x, y) => x - y);
  return (high! + 0.05) / (low! + 0.05);
};

/** The popup with its two parts that scroll in the test's reach: its page's root element, where the popup is short
 *  (byId("page-root")), and the part under its header (byId("scroll-part")). */
const SCROLLS = {
  source: `import "../popup.ts";
Object.defineProperty(document, "documentElement", { value: document.getElementById("page-root") });
document.querySelector = (what) => (what === ".pop-scroll" ? document.getElementById("scroll-part") : null);
`,
};
/** What the strip shows, as plain values (a drawn element is never handed on: see testing/popupkit.ts). */
function strip(p: Drawn): { shown: boolean; text: string; presses: { type: string; className: string; text: string }[] } {
  const box = p.byId("held-saves-lost") as Drawn;
  return {
    shown: box.hidden === false,
    text: box.textContent,
    presses: (box.children as Drawn[]).map((b) => ({ type: b.type, className: b.className, text: b.textContent })),
  };
}
/** The line's Dismiss, as it stands now. */
function dismissPress(p: Drawn): Drawn {
  const press = ((p.byId("held-saves-lost").children ?? []) as Drawn[])[0];
  assert.ok(press !== undefined, "the line stands, with its Dismiss");
  return press;
}
async function drawn(status: Record<string, unknown>): Promise<ReturnType<typeof strip> & { searchFocused: boolean; preventScroll: boolean }> {
  const p: Drawn = await drawPopup(worker(() => status));
  try {
    await p.settle(150);
    assert.deepEqual(p.errors, [], "the popup loaded");
    const search = p.byId("search");
    return { ...strip(p), searchFocused: p.page.active === search, preventScroll: search.focusOptions?.preventScroll === true };
  } finally {
    p.dispose();
  }
}

test("one lost Save, and several: the approved words with the number, and one Dismiss at the end", async () => {
  for (const [count, words] of [[1, ONE], [3, fillApproved(MANY, "3")]] as const) {
    const d = await drawn(lost(count));
    assert.equal(d.shown, true, `${count}: the line is drawn`);
    assert.equal(d.text, words);
    assert.deepEqual(d.presses, [{ type: "button", className: "link item-replay-dismiss", text: T.ITEM_REPLAY_DISMISS }]);
  }
});

test("the approved words, byte for byte", () => {
  assert.equal(T.HELD_SAVES_LOST_ONE, ONE);
  assert.equal(T.HELD_SAVES_LOST_MANY, MANY);
});

test("nothing is drawn with none to tell, with a number of zero, or while the vault is locked", async () => {
  for (const [what, status] of [
    ["none to tell", open()],
    ["a number of zero", lost(0)],
    ["locked", { ...lockedStatus, heldSavesLost: { count: 1, tell: TELL } }],
  ] as const) {
    const d = await drawn(status);
    assert.deepEqual([d.shown, d.text], [false, ""], what);
  }
});

test("the strip has the look of the locked popup's own, and is the last one above the two views, right after it", () => {
  const html = readFileSync(fileURLToPath(new URL("../popup.html", import.meta.url)), "utf8");
  const at = (id: string): number => html.indexOf(`id="${id}"`);
  assert.ok(html.includes('<div id="held-saves-lost" class="must-change-strip grants-waiting" role="status" hidden></div>'));
  assert.ok(at("captures-lost") > -1 && at("held-saves-lost") > at("captures-lost"));
  const between = html.slice(at("captures-lost"), at("held-saves-lost"));
  assert.equal(between.match(/<div /g)?.length, 1, "nothing stands between the two");
  assert.ok(at("held-saves-lost") < at("locked") && at("held-saves-lost") < at("unlocked"), "and both views come after it");
});

test("the Dismiss sits at the end of the line, as an item line's own does", () => {
  for (const [ours, theirs] of [["#held-saves-lost", ["#item-replay > .must-change-strip"]], ["#held-saves-lost .item-replay-dismiss", ITEM_LINE_PRESS]] as const) {
    assert.ok(theirs.flatMap(styleOf).length > 0, `rig: ${theirs} has a style`);
    assert.deepEqual(styleOf(ours), theirs.flatMap(styleOf), ours);
  }
});

test("a red strip that isn't a press looks the same under the pointer as at rest", () => {
  const rest = styleOf(".must-change-strip").join(" ");
  const [hover] = styleOf(".grants-waiting:hover");
  assert.ok(hover !== undefined, "it has a rule of its own");
  assert.ok(css.indexOf(".grants-waiting:hover") > css.indexOf(".must-change-strip:hover"), "and that rule comes after the pressable strip's, so it wins");
  assert.equal(/background: ([^;]+)/.exec(hover)?.[1], /background: ([^;]+)/.exec(rest)?.[1]);
  assert.equal(/border-color: ([^;]+)/.exec(hover)?.[1], /border: 1px solid ([^;]+)/.exec(rest)?.[1]);
});

for (const [name, selectors] of [["this line's", ["#held-saves-lost .item-replay-dismiss"]], ["an item line's", ITEM_LINE_PRESS]] as const) {
  for (const theme of ["dark", "light"] as const) {
    test(`${name} Dismiss on the red strip can be read in the ${theme} theme, at 4.5 to 1 at least, and is underlined`, () => {
      const last = (property: string, from: readonly string[]): string | undefined =>
        from.flatMap(styleOf).map((style) => new RegExp(`(?:^|[;\\s])${property}:\\s*([^;]+)`).exec(style)?.[1]?.trim()).filter((v) => v !== undefined).at(-1);
      const strip = last("color", [".must-change-strip"]);
      const own = last("color", [".link", ...selectors]); // the selectors from the weakest to the strongest
      for (const [state, rules] of [["at rest", [".must-change-strip"]], ["under the pointer", UNDER_POINTER]] as const) {
        const plate = /^color-mix\(in oklab, var\(--([a-z-]+)\) (\d+)%, transparent\)$/.exec(last("background", rules) ?? "");
        assert.ok(strip !== undefined && own !== undefined && plate !== null, "rig: the colors are written as this test reads them");
        const behind = over(token(theme, plate[1]!), Number(plate[2]) / 100, token(theme, "bg"));
        const read = ratio(named(theme, own === "inherit" ? strip : own), behind);
        assert.ok(read >= 4.5, `${state}: ${read.toFixed(2)} to 1`);
      }
      assert.equal(last("text-decoration", [".link", ...selectors]), "underline", "a press in the words' own color is told apart by its line");
    });
  }
}

test("the same line is written once, however often the popup reads the status again; a changed number is written", async () => {
  let status = lost(1);
  const p: Drawn = await drawPopup(worker(() => status));
  try {
    await p.settle(150);
    const first = dismissPress(p);
    const again = async (): Promise<void> => {
      const asked = p.sent.filter((m: Drawn) => m.type === "status").length;
      await p.byId("card-notice-later").fire("click"); // any press that reads the status again
      await p.settle(60);
      assert.ok(p.sent.filter((m: Drawn) => m.type === "status").length > asked, "rig: the status was read again");
    };
    await again();
    assert.equal(dismissPress(p) === first, true, "nothing was written: a screen reader reads out every write, and the focus stays");
    assert.equal(strip(p).presses.length, 1, "one line, with one Dismiss");
    status = lost(2);
    await again();
    assert.equal(strip(p).text, fillApproved(MANY, "2"), "another number is another line");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("the search takes the focus as the list opens and never scrolls the popup: with the line, with a login caught on this tab, with nothing above it", async () => {
  const caught = { host: "shop.example", username: "sam", updatesItemId: null, updatesItemName: null, updatesItemUsername: null };
  for (const [what, status] of [["the line", lost(1)], ["a caught login", open({ unsavedCaptures: 1, tabCapture: { login: caught } })], ["nothing", open()]] as const) {
    const d = await drawn(status);
    assert.deepEqual([d.searchFocused, d.preventScroll], [true, true], what);
  }
});

test("right after an unlock the popup goes back to its top, where the line stands; the open vault's next read doesn't move it", async () => {
  let opened = false;
  const base = worker(() => (opened ? lost(1) : { ...lockedStatus }));
  const p: Drawn = await drawPopup((msg) => (msg.type === "unlock" ? ((opened = true), { ok: true }) : base(msg)), "../popup.ts", SCROLLS);
  try {
    await p.settle(150);
    const page = p.byId("page-root") as Drawn;
    page.scrollTop = 184; // where the browser had scrolled to show the password field
    (p.byId("scroll-part") as Drawn).scrollTop = 90;
    p.byId("email").value = EMAIL;
    p.byId("password").value = "made-up-master-9";
    await p.byId("unlock").fire("click");
    await p.settle(150);
    assert.equal(p.byId("unlocked").hidden, false, "rig: the vault is open");
    assert.deepEqual([page.scrollTop, (p.byId("scroll-part") as Drawn).scrollTop], [0, 0], "back at its top, both parts that scroll");
    page.scrollTop = 60; // the person scrolls
    await p.byId("card-notice-later").fire("click"); // any press that reads the status again
    await p.settle(60);
    assert.equal(page.scrollTop, 60, "and then it stays where the person is");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a question stands in the list's place: the open vault's next read leaves the popup where it is", async () => {
  const base = worker(() => lost(1));
  const asks = { ask: { use: "show", itemId: null, wrongTries: 0, waitUntil: null }, notice: null, masterPasswordOnly: false };
  const p: Drawn = await drawPopup((msg) => (msg.type === "askState" ? asks : base(msg)), "../popup.ts", SCROLLS);
  try {
    await p.settle(150);
    assert.equal(p.byId("unlocked").hidden, true, "rig: the question stands in the list's place");
    const page = p.byId("page-root") as Drawn;
    page.scrollTop = 60;
    await p.byId("card-notice-later").fire("click"); // any press that reads the status again
    await p.settle(60);
    assert.equal(page.scrollTop, 60);
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("typing brings the whole search field into view", async () => {
  const p: Drawn = await drawPopup(worker(() => lost(1)));
  try {
    await p.settle(150);
    const asked: unknown[] = [];
    p.byId("search").scrollIntoView = (how: Drawn) => void asked.push(how?.block);
    await p.byId("search").fire("input");
    assert.deepEqual(asked, ["nearest"]);
  } finally {
    p.dispose();
  }
});

test("Dismiss sends the worker the number the line showed and its mark, and nothing else; the line goes and the search has the focus", async () => {
  const p: Drawn = await drawPopup(worker(() => lost(2)));
  try {
    await p.settle(150);
    const before = p.sent.length;
    await dismissPress(p).fire("click");
    await p.settle(60);
    assert.deepEqual(p.sent.slice(before).map((m: Drawn) => ({ ...m })), [{ type: "dismissHeldSavesLost", count: 2, tell: TELL }]);
    assert.deepEqual([strip(p).shown, strip(p).text], [false, ""]);
    assert.equal(p.page.active === p.byId("search"), true, "the focus goes to the search");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a Dismiss the worker refuses leaves the line where it stands", async () => {
  const p: Drawn = await drawPopup(worker(() => lost(1), { ok: false }));
  try {
    await p.settle(150);
    await dismissPress(p).fire("click");
    await p.settle(60);
    assert.deepEqual([strip(p).shown, strip(p).text, strip(p).presses.length], [true, ONE, 1]);
  } finally {
    p.dispose();
  }
});

for (const [id, type, armed] of [["lock", "lock", T.LOCK_CONFIRM], ["sign-out", "signOut", T.SIGN_OUT_CONFIRM]] as const) {
  test(`${type}: the line goes with the open vault; and the worker is told that the unsaved count was shown only where it was`, async () => {
    for (const unsaved of [1, 0]) {
      let gone = false;
      const status = (): Record<string, unknown> => (gone ? { ...lockedStatus } : open({ heldSavesLost: { count: 1, tell: TELL }, unsavedCaptures: unsaved }));
      const p: Drawn = await drawPopup(worker(status, { ok: true }, () => (gone = true)));
      try {
        await p.settle(150);
        assert.equal(strip(p).shown, true, "rig: the line stands");
        // The first press asks where there is something to lose (Sign out always asks); the next one goes.
        for (let press = 0; press < 2 && !gone; press++) {
          await p.byId(id).fire("click");
          await p.settle(60);
          if (!gone) assert.equal(p.byId(id).textContent, armed, "rig: the first press asks");
        }
        assert.equal(gone, true, "rig: it went");
        const sent = p.sent.filter((m: Drawn) => m.type === type).map((m: Drawn) => ({ ...m }));
        assert.deepEqual(sent, [unsaved > 0 ? { type, unsavedShown: true } : { type }], `${unsaved} unsaved`);
        await p.settle(60);
        assert.equal(strip(p).shown, false, "the line went with the vault");
        assert.deepEqual(p.errors, []);
      } finally {
        p.dispose();
      }
    }
  });
}
