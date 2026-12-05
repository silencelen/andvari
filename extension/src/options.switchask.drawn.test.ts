// node --test. The options page drawn against a stand-in DOM (testing/popupkit.ts): a click that would switch to another
// server while the vault is open asks first, with the count of captures not saved (or that andvari can't tell), as
// Forget this server does, because the switch locks the vault and the lock drops them (design §4.4).
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { drawPopup, lockedStatus, textOf } from "./testing/popupkit.ts";
import * as T from "./copy.ts";
import { forgetUnsavedLine, COUNT_UNKNOWN } from "./unsavedarm.ts";

const CURRENT = "https://vault.example";
const NEW = "https://other.example";

interface World {
  unlocked: boolean;
  /** Captures not saved; undefined: the worker does not say how many. */
  count: number | undefined;
  /** Addresses this browser already trusts: Continue switches to them at once. */
  trusted: Set<string>;
  /** How the worker meets a look ahead of Continue's switch; unset: it answers. */
  look?: "throws" | "no answer" | "refused";
}

async function optionsPage(world: World) {
  const page = await drawPopup((msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: CURRENT, trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus, unlocked: world.unlocked, ...(world.count === undefined ? {} : { unsavedCaptures: world.count }) };
      case "chooseServer": {
        const origin = String(msg.origin);
        if (msg.look === true) {
          if (world.look === "throws") throw new Error("the worker went away");
          if (world.look === "no answer") return undefined;
          if (world.look === "refused") return { ok: false, code: "storage" };
          return { ok: true, atOnce: world.trusted.has(origin) };
        }
        if (world.trusted.has(origin)) return { ok: true, url: origin };
        return { ok: true, gate: { origin, name: "", operatorShortFp: "", hash: "h0", switching: true } };
      }
      case "confirmServer":
        return { ok: true, url: String(msg.origin) };
      default:
        return undefined;
    }
  }, "../options.ts");
  await page.settle();
  assert.deepEqual(page.errors, [], "the page loaded");
  /** Every message that switches the server: chooseServer at a trusted address, or Connect's confirmServer. */
  const switches = () => page.sent.filter((m) => m.type === "confirmServer" || (m.type === "chooseServer" && m.look !== true && world.trusted.has(String(m.origin))));
  /** A person's click, a while after whatever came before it (well past the time an ask must stand before its confirm). */
  const press = async (id: string) => {
    page.clock.now += 2_000;
    await page.byId(id).fire("click");
    await page.settle();
  };
  const typeAddress = (a: string) => void (page.byId("server-input").value = a);
  const said = () => textOf(page.byId("server-msg"));
  /** Enter in the address field, at the page's clock as it stands; [repeat]: a held key's repeat. */
  const enter = (repeat = false) => page.byId("server-input").fire("keydown", { key: "Enter", repeat });
  /** A pointer press and its click on [id], at the page's clock as it stands. */
  const click = async (id: string) => {
    await page.byId(id).fire("pointerdown");
    await page.byId(id).fire("click");
  };
  return { page, switches, press, typeAddress, said, enter, click };
}

test("a vault open with 1 capture: Continue at a trusted server asks with the line, the second click switches", async () => {
  const w = { unlocked: true, count: 1, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  assert.equal(p.switches().length, 0, "nothing switched at the first click");
  assert.equal(p.page.byId("continue").textContent, T.SWITCH_CONFIRM);
  assert.ok(p.said().includes(T.FORGET_UNSAVED_ONE), "the line for one is said");
  await p.press("continue");
  assert.equal(p.switches().length, 1, "the second click switches");
  p.page.dispose();
});

test("a vault open with 3 captures: Connect at a new server's check asks with the line, the second click switches", async () => {
  const w = { unlocked: true, count: 3, trusted: new Set<string>() };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  assert.equal(p.page.byId("trust-gate").hidden, false, "Continue only shows the check");
  assert.notEqual(p.page.byId("continue").textContent, T.SWITCH_CONFIRM, "Continue asked nothing");
  await p.press("gate-connect");
  assert.equal(p.switches().length, 0, "nothing switched at the first Connect");
  assert.equal(p.page.byId("gate-connect").textContent, T.SWITCH_CONFIRM);
  assert.ok(p.said().includes(forgetUnsavedLine(3)!), "the line for three is said");
  await p.press("gate-connect");
  assert.equal(p.switches().length, 1, "the second click switches");
  p.page.dispose();
});

test("a vault open whose count the worker does not say: Connect asks with the can't-tell line", async () => {
  const w = { unlocked: true, count: undefined, trusted: new Set<string>() };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  await p.press("gate-connect");
  assert.equal(p.switches().length, 0);
  assert.ok(p.said().includes(forgetUnsavedLine(COUNT_UNKNOWN)!), "can't tell is said, never as none");
  await p.press("gate-connect");
  assert.equal(p.switches().length, 1);
  p.page.dispose();
});

test("a vault locked, the same address, or no capture waiting: the switch goes at the first click", async () => {
  for (const [w, address] of [
    [{ unlocked: false, count: 2, trusted: new Set([NEW]) }, NEW],
    [{ unlocked: true, count: 2, trusted: new Set([CURRENT]) }, CURRENT],
    [{ unlocked: true, count: 0, trusted: new Set([NEW]) }, NEW],
  ] as const) {
    const p = await optionsPage(w);
    p.typeAddress(address);
    await p.press("continue");
    assert.equal(p.switches().length, 1, `switched at once: ${JSON.stringify({ ...w, trusted: [...w.trusted] })}`);
    assert.notEqual(p.page.byId("continue").textContent, T.SWITCH_CONFIRM);
    p.page.dispose();
  }
  const w = { unlocked: false, count: 2, trusted: new Set<string>() };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  await p.press("gate-connect");
  assert.equal(p.page.sent.filter((m) => m.type === "confirmServer").length, 1, "a locked vault's Connect switches at once");
  p.page.dispose();
});

test("Cancel at the check after the ask switches nothing, and the next Connect asks again", async () => {
  const w = { unlocked: true, count: 2, trusted: new Set<string>() };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  await p.press("gate-connect");
  await p.press("gate-cancel");
  assert.equal(p.switches().length, 0, "nothing switched");
  assert.notEqual(p.page.byId("gate-connect").textContent, T.SWITCH_CONFIRM, "the ask is gone with the check");
  await p.press("continue");
  await p.press("gate-connect");
  assert.equal(p.switches().length, 0, "a new check asks again");
  assert.ok(p.said().includes(forgetUnsavedLine(2)!));
  p.page.dispose();
});

test("a count that grew between the clicks asks again with the new count", async () => {
  const w: World = { unlocked: true, count: 1, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  w.count = 2;
  await p.press("continue");
  assert.equal(p.switches().length, 0, "not switched over a count nobody was shown");
  assert.ok(p.said().includes(forgetUnsavedLine(2)!), "the new count is said");
  await p.press("continue");
  assert.equal(p.switches().length, 1);
  p.page.dispose();
});

test("Continue keeps the click's gesture: the grant request is the first thing it waits for, at every click", () => {
  const src = readFileSync(fileURLToPath(new URL("./options.ts", import.meta.url)), "utf-8");
  const start = src.indexOf("async function openGate(");
  assert.ok(start > 0);
  const body = src.slice(start, src.indexOf("\n}\n", start));
  assert.equal(body.indexOf("await "), body.indexOf("await requestServerGrants("), "nothing is awaited before the grant request");
  assert.ok(body.indexOf("switchGoes(") > body.indexOf("await requestServerGrants("), "the ask comes after it");
});

// The confirm of the ask is taken only from a press begun a moment after the ask stood, as the popup's Forget takes its
// second step: two Enters close together, a held key or a double click never pass both steps before the line could be read.

/** The ask stands at Continue: its button reads the confirm and the line for [count] is said. */
function askStands(p: Awaited<ReturnType<typeof optionsPage>>, count: number, btn = "continue"): void {
  assert.equal(p.page.byId(btn).textContent, T.SWITCH_CONFIRM, "the ask's button stays");
  assert.ok(p.said().includes(forgetUnsavedLine(count)!), "and its line stays");
}

test("two Enters with nothing awaited between them: nothing switches, the ask stays", async () => {
  const w = { unlocked: true, count: 2, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await Promise.all([p.enter(), p.enter()]);
  await p.page.settle();
  assert.equal(p.switches().length, 0, "the second Enter did not confirm the ask the first was drawing");
  askStands(p, 2);
  p.page.dispose();
});

test("two Enters a tenth of a second apart: the second is not taken, the ask stays", async () => {
  const w = { unlocked: true, count: 2, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.enter();
  await p.page.settle();
  p.page.clock.now += 100;
  await p.enter();
  await p.page.settle();
  assert.equal(p.switches().length, 0);
  askStands(p, 2);
  p.page.dispose();
});

test("a held Enter: its repeats never confirm, however long it is held", async () => {
  const w = { unlocked: true, count: 1, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.enter();
  await p.page.settle();
  for (let i = 0; i < 4; i++) {
    p.page.clock.now += 1_500;
    await p.enter(true);
    await p.page.settle();
  }
  assert.equal(p.switches().length, 0, "a repeat is never a press");
  askStands(p, 1);
  p.page.dispose();
});

test("a second press after the ask stood a while switches, from Enter and from Continue", async () => {
  const w = { unlocked: true, count: 2, trusted: new Set([NEW]) };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.enter();
  await p.page.settle();
  p.page.clock.now += 2_000;
  await p.enter();
  await p.page.settle();
  assert.equal(p.switches().length, 1, "Enter after the ask stood");
  p.page.dispose();
  const q = await optionsPage({ unlocked: true, count: 2, trusted: new Set([NEW]) });
  q.typeAddress(NEW);
  await q.click("continue");
  await q.page.settle();
  q.page.clock.now += 2_000;
  await q.click("continue");
  await q.page.settle();
  assert.equal(q.switches().length, 1, "Continue after the ask stood");
  q.page.dispose();
});

test("a double click on Connect within the guard, or two clicks in one turn: no switch, the ask stays", async () => {
  const w = { unlocked: true, count: 3, trusted: new Set<string>() };
  const p = await optionsPage(w);
  p.typeAddress(NEW);
  await p.press("continue");
  assert.equal(p.page.byId("trust-gate").hidden, false);
  p.page.clock.now += 2_000;
  await Promise.all([p.click("gate-connect"), p.click("gate-connect")]);
  await p.page.settle();
  assert.equal(p.switches().length, 0, "two clicks in one turn");
  askStands(p, 3, "gate-connect");
  p.page.clock.now += 100;
  await p.click("gate-connect");
  await p.page.settle();
  assert.equal(p.switches().length, 0, "a double click");
  askStands(p, 3, "gate-connect");
  p.page.clock.now += 2_000;
  await p.click("gate-connect");
  await p.page.settle();
  assert.equal(p.switches().length, 1, "a press after the ask stood");
  p.page.dispose();
});

test("a look that throws or is not answered asks with the can't-tell line instead of switching", async () => {
  for (const look of ["throws", "no answer"] as const) {
    const w: World = { unlocked: true, count: undefined, trusted: new Set([NEW]), look };
    const p = await optionsPage(w);
    p.typeAddress(NEW);
    await p.press("continue");
    assert.equal(p.switches().length, 0, `${look}: nothing switched at the first click`);
    askStands(p, COUNT_UNKNOWN);
    await p.press("continue");
    assert.equal(p.switches().length, 1, `${look}: the second click switches`);
    p.page.dispose();
  }
});

test("a refused look over a count the worker says asks with that count; over a locked vault it asks nothing", async () => {
  const p = await optionsPage({ unlocked: true, count: 2, trusted: new Set([NEW]), look: "refused" });
  p.typeAddress(NEW);
  await p.press("continue");
  assert.equal(p.switches().length, 0);
  askStands(p, 2);
  p.page.dispose();
  const q = await optionsPage({ unlocked: false, count: 2, trusted: new Set([NEW]), look: "refused" });
  q.typeAddress(NEW);
  await q.press("continue");
  assert.equal(q.switches().length, 1, "a locked vault loses nothing");
  q.page.dispose();
});
