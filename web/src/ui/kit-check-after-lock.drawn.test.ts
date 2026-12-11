import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { FreshKit } from "../vault/kitflow";
import { dropHeldKit, heldKitSealed, heldKitWaiting, holdKitAtCheck, KIT_HOLD_MAX_MS, kitOwedAtEntry, openHeldKit } from "../vault/kithold";
import type { SettingsSession } from "../vault/settingsflow";
import {
  KIT_CHECK_OPENING,
  KIT_CHECK_RESUMED,
  KIT_MAKING_NEW,
  KIT_NEW_NOT_MADE,
  KIT_NEW_VOIDS_OLD,
  KIT_NEW_WRONG_PASSWORD,
  KIT_REPLACED,
  KIT_ROTATE_BODY,
  KIT_ROTATE_WRONG_PASSWORD,
  KIT_SHOWN_AGAIN,
  KIT_THREE_WRONG_ENTER_PASSWORD,
} from "./copy";
import { buttonNamed, click, closePage, draw, drawnWhen, openPage, settle, type } from "./dom.testkit";
import { RotateKitCard } from "./KitCard";
import { openingView } from "./Vault";

/**
 * A kit made from Settings that has reached its check outlives a lock of the vault: only what the check needs is kept,
 * sealed under a key derived from the unlocked account's key and never kept, and the next unlock of the same account goes straight back to
 * the check for the same kit. A kit still at its reveal step, a sign-out, another account and the time limit end it.
 */
const made: FreshKit[] = [];
// Set by a case: the next kit waits for this before it is made, fails, or is made with no known making time.
let rotateWait: Promise<void> | null = null;
let rotateFails = false;
let noMakingTime = false;
// How many of the next makes the server refuses: the master password was not right.
let wrongPasswordNext = 0;
vi.mock("../vault/settingsflow", async (orig) => ({
  ...(await orig<typeof import("../vault/settingsflow")>()),
  rotateKitFor: async () => {
    if (rotateWait !== null) await rotateWait;
    if (wrongPasswordNext > 0) {
      wrongPasswordNext--;
      return { kind: "wrong_password" };
    }
    if (rotateFails) throw new Error("not made");
    if (noMakingTime) {
      noMakingTime = false;
      vi.spyOn(Date, "now").mockReturnValueOnce(undefined as unknown as number);
    }
    const kit: FreshKit = { secret: new Uint8Array(32).map((_, i) => (i * 5 + made.length + 40) & 0xff), pieceId: `piece-${made.length + 1}` };
    made.push(kit);
    return { kind: "done", value: kit };
  },
}));

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const ORIGIN = "https://vault.example.org";
const pin = { origin: ORIGIN, card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" };
const confirmed: (string | null)[] = [];
// How many of the next confirmations the server answers: the piece was replaced elsewhere.
let staleNext = 0;
// Each account's own key, the same bytes at every unlock of that account.
const uvkFor = (userId: string) => new Uint8Array(32).map((_, i) => (userId.charCodeAt(i % userId.length) * 3 + i) & 0xff);
const acct = (userId: string) => ({ userId, uvk: uvkFor(userId) });
const sessionFor = (userId: string) =>
  ({
    pins: { pinFor: () => pin },
    origin: ORIGIN,
    account: `${userId}@example.org`,
    opened: { userId, uvk: uvkFor(userId), identity: { publicKey: new Uint8Array(32).fill(9) } },
    wire: {
      recoverySelfSetup: async () => "unused",
      recoverySelfConfirm: async (id: string | null) => {
        if (staleNext > 0) {
          staleNext--;
          throw new ApiError(409, "recovery_piece_stale", "stale");
        }
        confirmed.push(id);
      },
    },
  }) as unknown as SettingsSession;

async function makeKit(page: HTMLElement): Promise<FreshKit> {
  await type(page.querySelector('input[type="password"]') as HTMLInputElement, "pw-a1");
  await click(buttonNamed(page, "Make a new recovery kit"));
  await settle(6);
  return made[made.length - 1]!;
}

async function typeTheRightGroups(page: HTMLElement, secret: Uint8Array): Promise<void> {
  const all = kitGroups(secret);
  for (const label of [...page.querySelectorAll("label")]) {
    const m = /^Group (\d+)$/.exec(label.textContent ?? "");
    if (!m) continue;
    const input = page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement;
    await type(input, all[Number(m[1]) - 1]!);
  }
}

// Opening a held check derives its key first: wait until the card has left its opening view (a test fails if it never does).
async function untilOpened(page: HTMLElement): Promise<void> {
  await drawnWhen(() => !(page.textContent ?? "").includes(KIT_CHECK_OPENING), "the card leaves its opening view");
}

// Holding a kit at its check derives its key first: wait for the seal (a test fails if no kit is ever held).
async function untilHeld(): Promise<void> {
  await drawnWhen(() => heldKitSealed() !== null, "a kit is held at its check");
}

// Where nothing may be held: as many turns as the wait for a held kit gave before (200), so a seal started later than at
// once still gets them, and then on until every seal and storage write in flight has answered; then look.
async function untilQuiet(): Promise<void> {
  await settle(200);
}

const bytesContain =(hay: Uint8Array, needle: Uint8Array): boolean => {
  outer: for (let i = 0; i + needle.length <= hay.length; i++) {
    for (let j = 0; j < needle.length; j++) if (hay[i + j] !== needle[j]) continue outer;
    return true;
  }
  return false;
};

describe("a Settings-made kit's check across a lock", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterEach(() => {
    dropHeldKit();
  });
  afterAll(async () => {
    await closePage();
  });

  it("drawn: at the check, a lock and an unlock bring the same check back, and it confirms the same kit", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u1") }));
    const kit = await makeKit(a.page);
    const copy = kit.secret.slice();
    const all = kitGroups(copy).join(" ");
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    // The lock: the vault (and with it this card) is taken off the page.
    await a.unmount();
    await settle(3);
    await untilHeld();
    expect(heldKitWaiting({ userId: "u1", origin: ORIGIN }, Date.now())).toBe(true);
    // The unlock: the vault opens at Settings, and the card is back at the check for the same kit.
    expect(openingView("", false, { userId: "u1", origin: ORIGIN }, Date.now())).toBe("settings");
    const b = await draw(createElement(RotateKitCard, { settings: sessionFor("u1") }));
    try {
      await settle(6);
      await untilOpened(b.page);
      expect(b.page.querySelector(".kit-document")).toBeNull();
      expect(b.page.textContent).not.toContain(all);
      expect(b.page.textContent).toContain(KIT_CHECK_RESUMED);
      expect(buttonNamed(b.page, "Confirm")).toBeTruthy();
      await typeTheRightGroups(b.page, copy);
      await click(buttonNamed(b.page, "Confirm"));
      await settle(6);
      expect(confirmed[confirmed.length - 1]).toBe(kit.pieceId);
      expect(heldKitWaiting({ userId: "u1", origin: ORIGIN }, Date.now())).toBe(false);
    } finally {
      await b.unmount();
    }
  });

  it("while locked no plain kit is kept: the held bytes are sealed, no key is kept, the shown copy is wiped", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u2") }));
    const kit = await makeKit(a.page);
    const copy = kit.secret.slice();
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    await a.unmount();
    await settle(3);
    await untilHeld();
    const held = heldKitSealed();
    expect(held).not.toBeNull();
    expect(bytesContain(held!.sealed, copy)).toBe(false);
    expect(bytesContain(held!.sealed, copy.subarray(0, 8))).toBe(false);
    expect(kit.secret.every((b) => b === 0)).toBe(true);
    // Nothing of it went into the page's storage.
    expect(localStorage.length + sessionStorage.length).toBe(0);
    const back = await openHeldKit({ userId: "u2", origin: ORIGIN }, acct("u2"), Date.now());
    expect(back?.secret).toEqual(copy);
    expect(back?.pieceId).toBe(kit.pieceId);
  });

  it("after a lock the held check keeps no key: only the iv and the sealed bytes beside its bookkeeping", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u16") }));
    await makeKit(a.page);
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    await a.unmount();
    await settle(3);
    await untilHeld();
    const held = heldKitSealed();
    expect(held).not.toBeNull();
    expect(Object.values(held!).some((v) => v instanceof CryptoKey)).toBe(false);
    expect(Object.keys(held!).sort()).toEqual(["iv", "madeAt", "origin", "pieceId", "sealed", "userId"]);
  });

  it("the held check opens only for the unlocked account it was sealed under", async () => {
    const who = { userId: "u17", origin: ORIGIN };
    const secret = new Uint8Array(32).fill(17);
    await holdKitAtCheck(who, acct("u17"), { secret: secret.slice(), pieceId: "p17" }, Date.now());
    // Locked: no unlocked account, nothing opens, and the check still waits for the unlock.
    expect(await openHeldKit(who, null, Date.now())).toBeNull();
    expect(await openHeldKit(who, acct("u18"), Date.now())).toBeNull();
    expect(heldKitWaiting(who, Date.now())).toBe(true);
    const back = await openHeldKit(who, acct("u17"), Date.now());
    expect(back?.secret).toEqual(secret);
    expect(back?.pieceId).toBe("p17");
    // The same account name with a key that is not the account's own opens nothing.
    expect(await openHeldKit(who, { userId: "u17", uvk: uvkFor("u18") }, Date.now())).toBeNull();
  });

  it("drawn: a kit still at its reveal step is wiped by a lock", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u3") }));
    const kit = await makeKit(a.page);
    const all = kitGroups(kit.secret).join(" ");
    expect(a.page.querySelector(".kit-document")).not.toBeNull();
    await a.unmount();
    await settle(3);
    await untilQuiet();
    expect(heldKitWaiting({ userId: "u3", origin: ORIGIN }, Date.now())).toBe(false);
    expect(heldKitSealed()).toBeNull();
    expect(openingView("", false, { userId: "u3", origin: ORIGIN }, Date.now())).toBe("vault");
    const b = await draw(createElement(RotateKitCard, { settings: sessionFor("u3") }));
    try {
      await settle(3);
      expect(b.page.querySelector('input[type="password"]')).not.toBeNull();
      expect(b.page.textContent).not.toContain(all);
      expect(kit.secret.every((x) => x === 0)).toBe(true);
    } finally {
      await b.unmount();
    }
  });

  it("a sign-out wipes the held check, and the sign-out path calls that wipe", async () => {
    await holdKitAtCheck({ userId: "u4", origin: ORIGIN }, acct("u4"), { secret: new Uint8Array(32).fill(4), pieceId: "p4" }, Date.now());
    expect(heldKitWaiting({ userId: "u4", origin: ORIGIN }, Date.now())).toBe(true);
    dropHeldKit();
    expect(heldKitSealed()).toBeNull();
    const app = readFileSync(here("./App.tsx"), "utf8");
    const signOut = app.slice(app.indexOf("const signOut = useCallback("), app.indexOf("const signOut = useCallback(") + 1200);
    expect(signOut).toContain("dropHeldKit()");
  });

  it("another account, or another origin, never gets the held check, and finding one ends it", async () => {
    await holdKitAtCheck({ userId: "u5", origin: ORIGIN }, acct("u5"), { secret: new Uint8Array(32).fill(5), pieceId: "p5" }, Date.now());
    expect(heldKitWaiting({ userId: "u6", origin: ORIGIN }, Date.now())).toBe(false);
    expect(heldKitSealed()).toBeNull();
    await holdKitAtCheck({ userId: "u5", origin: ORIGIN }, acct("u5"), { secret: new Uint8Array(32).fill(5), pieceId: "p5" }, Date.now());
    expect(await openHeldKit({ userId: "u5", origin: "https://other.example.org" }, acct("u5"), Date.now())).toBeNull();
    expect(heldKitSealed()).toBeNull();
  });

  it("an unlock of an account whose kit waits at its check makes no new kit at the entry: the held check is the kit owed", async () => {
    const who = { userId: "u9", origin: ORIGIN };
    expect(kitOwedAtEntry(false, who, Date.now())).toBe(true);
    expect(kitOwedAtEntry(true, who, Date.now())).toBe(false);
    await holdKitAtCheck(who, acct("u9"), { secret: new Uint8Array(32).fill(9), pieceId: "p9" }, Date.now());
    expect(kitOwedAtEntry(false, who, Date.now())).toBe(false);
    expect(kitOwedAtEntry(false, { userId: "u10", origin: ORIGIN }, Date.now())).toBe(true);
    // Both entries (a sign-in and an unlock of a kept session) ask it before they make a kit.
    const welcome = readFileSync(here("./Welcome.tsx"), "utf8");
    expect(welcome.match(/if \(kitOwedAtEntry\(/g)?.length).toBe(2);
    expect(welcome).not.toMatch(/if \(!(r\.)?keys\.recoveryConfirmed\)/);
  });

  it("the time limit: within it the check comes back, past it the held check is ended", async () => {
    const t0 = 1_000_000;
    await holdKitAtCheck({ userId: "u7", origin: ORIGIN }, acct("u7"), { secret: new Uint8Array(32).fill(7), pieceId: "p7" }, t0);
    expect(heldKitWaiting({ userId: "u7", origin: ORIGIN }, t0 + KIT_HOLD_MAX_MS)).toBe(true);
    expect(heldKitWaiting({ userId: "u7", origin: ORIGIN }, t0 + KIT_HOLD_MAX_MS + 1)).toBe(false);
    expect(heldKitSealed()).toBeNull();
    expect(KIT_HOLD_MAX_MS).toBe(24 * 60 * 60 * 1000);
  });

  it("drawn: the time limit counts from the kit's making: a check reached 23 hours after it and opened 2 hours later is ended", async () => {
    const H = 60 * 60 * 1000;
    const who = { userId: "u14", origin: ORIGIN };
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u14") }));
    const before = Date.now();
    await makeKit(a.page);
    const after = Date.now();
    const clock = vi.spyOn(Date, "now").mockReturnValue(after + 23 * H);
    try {
      await click(buttonNamed(a.page, "I've saved it"));
      await settle(6);
    } finally {
      clock.mockRestore();
    }
    await a.unmount();
    await settle(3);
    await untilHeld();
    expect(heldKitWaiting(who, before + KIT_HOLD_MAX_MS)).toBe(true);
    expect(heldKitWaiting(who, after + 25 * H)).toBe(false);
    expect(heldKitSealed()).toBeNull();
  });

  it("drawn: a clock set back to before the kit's making ends its held check", async () => {
    const H = 60 * 60 * 1000;
    const who = { userId: "u15", origin: ORIGIN };
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u15") }));
    const before = Date.now();
    await makeKit(a.page);
    const clock = vi.spyOn(Date, "now").mockReturnValue(before - H);
    try {
      await click(buttonNamed(a.page, "I've saved it"));
      await settle(6);
    } finally {
      clock.mockRestore();
    }
    await a.unmount();
    await settle(3);
    await untilQuiet();
    expect(heldKitWaiting(who, before - H / 2)).toBe(false);
    expect(heldKitSealed()).toBeNull();
  });

  it("drawn: three wrong entries at a check brought back after an unlock end the held kit and lead to making a new one", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u8") }));
    const kit = await makeKit(a.page);
    const all = kitGroups(kit.secret).join(" ");
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    await a.unmount();
    await settle(3);
    await untilHeld();
    const b = await draw(createElement(RotateKitCard, { settings: sessionFor("u8") }));
    try {
      await settle(6);
      await untilOpened(b.page);
      for (let n = 0; n < 3; n++) {
        for (const input of [...b.page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
        await click(buttonNamed(b.page, "Confirm"));
        await settle(3);
      }
      await settle(6);
      expect(heldKitSealed()).toBeNull();
      expect(b.page.textContent).not.toContain(all);
      // No password is kept across the lock, so the new kit is made from the card's own password field.
      const next = await makeKit(b.page);
      expect(next).not.toBe(kit);
      expect(b.page.textContent).toContain(kitGroups(next.secret).join(" "));
      expect(b.page.textContent).not.toContain(all);
    } finally {
      await b.unmount();
    }
  });

  it("drawn: after three wrong entries at a check brought back after an unlock, the password form says why, without the lost-kit line", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u11") }));
    await makeKit(a.page);
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    await a.unmount();
    await settle(3);
    await untilHeld();
    const b = await draw(createElement(RotateKitCard, { settings: sessionFor("u11") }));
    try {
      await settle(6);
      await untilOpened(b.page);
      for (let n = 0; n < 3; n++) {
        for (const input of [...b.page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
        await click(buttonNamed(b.page, "Confirm"));
        await settle(3);
      }
      await settle(6);
      const form = b.page.querySelector("form");
      expect(form?.querySelector('input[type="password"]')).not.toBeNull();
      expect(typeof KIT_THREE_WRONG_ENTER_PASSWORD).toBe("string");
      expect(form?.textContent).toContain(KIT_THREE_WRONG_ENTER_PASSWORD);
      expect(b.page.textContent).not.toContain(KIT_ROTATE_BODY);
      // The line stands above the password field.
      const text = form?.textContent ?? "";
      expect(text.indexOf(KIT_THREE_WRONG_ENTER_PASSWORD)).toBeLessThan(text.indexOf("Master password"));
    } finally {
      await b.unmount();
    }
  });

  it("drawn: the password step after three wrong entries says why as a note, and a wrong master password there says the new kit's line", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u24") }));
    await makeKit(a.page);
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    await a.unmount();
    await settle(3);
    await untilHeld();
    const b = await draw(createElement(RotateKitCard, { settings: sessionFor("u24") }));
    try {
      await settle(6);
      await untilOpened(b.page);
      for (let n = 0; n < 3; n++) {
        for (const input of [...b.page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
        await click(buttonNamed(b.page, "Confirm"));
        await settle(3);
      }
      await settle(6);
      const form = b.page.querySelector("form");
      expect(form?.querySelector(".msg.note")?.textContent).toBe(KIT_THREE_WRONG_ENTER_PASSWORD);
      expect(form?.querySelector(".msg.info")).toBeNull();
      const before = made.length;
      wrongPasswordNext = 1;
      await type(form!.querySelector('input[type="password"]') as HTMLInputElement, "pw-b2");
      await click(buttonNamed(b.page, "Make a new recovery kit"));
      await settle(6);
      expect(made.length).toBe(before);
      const after = b.page.querySelector("form");
      expect(after?.querySelector(".msg.err")?.textContent).toBe(KIT_NEW_WRONG_PASSWORD);
      expect(after?.querySelector(".msg.note")?.textContent).toBe(KIT_THREE_WRONG_ENTER_PASSWORD);
    } finally {
      wrongPasswordNext = 0;
      await b.unmount();
    }
  });

  it("drawn: a wrong master password on the plain Settings form says no kit was made", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u25") }));
    try {
      const before = made.length;
      wrongPasswordNext = 1;
      await type(a.page.querySelector('input[type="password"]') as HTMLInputElement, "pw-c3");
      await click(buttonNamed(a.page, "Make a new recovery kit"));
      await settle(6);
      expect(made.length).toBe(before);
      expect(KIT_ROTATE_WRONG_PASSWORD).toBe("That master password isn't right, so no kit was made. Try again.");
      expect(a.page.querySelector("form .msg.err")?.textContent).toBe(KIT_ROTATE_WRONG_PASSWORD);
      expect(a.page.textContent).toContain(KIT_ROTATE_BODY);
    } finally {
      wrongPasswordNext = 0;
      await a.unmount();
    }
  });

  it("drawn: a kit that arrives after the card has left the page is wiped as it arrives", async () => {
    let release = () => {};
    rotateWait = new Promise<void>((r) => {
      release = r;
    });
    const before = made.length;
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u26") }));
    try {
      await type(a.page.querySelector('input[type="password"]') as HTMLInputElement, "pw-d4");
      await click(buttonNamed(a.page, "Make a new recovery kit"));
      await settle(2);
      expect(made.length).toBe(before);
    } finally {
      await a.unmount();
      rotateWait = null;
      release();
    }
    await settle(6);
    expect(made.length).toBe(before + 1);
    const late = made[before]!;
    expect(late.secret.length).toBe(32);
    expect(late.secret.every((b) => b === 0)).toBe(true);
  });

  it("drawn: while the held check is opened after an unlock, a visible line beside the spinner says so, in a status region", async () => {
    await holdKitAtCheck({ userId: "u12", origin: ORIGIN }, acct("u12"), { secret: new Uint8Array(32).fill(12), pieceId: "p12" }, Date.now());
    // The card's first frame, before the held check has been opened.
    const html = renderToStaticMarkup(createElement(RotateKitCard, { settings: sessionFor("u12") }));
    const holder = document.createElement("div");
    holder.innerHTML = html;
    const status = [...holder.querySelectorAll('[role="status"]')].filter((e) => e.textContent === KIT_CHECK_OPENING);
    expect(status.length).toBe(1);
    expect(status[0]!.classList.contains("visually-hidden")).toBe(false);
    expect(status[0]!.querySelector(".busy .dial")).not.toBeNull();
  });

  it("drawn: before a new kit is made, the Settings card says the current kit stops working and how long a check is kept", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u13") }));
    try {
      const form = a.page.querySelector("form");
      expect(form?.querySelector('input[type="password"]')).not.toBeNull();
      expect(typeof KIT_NEW_VOIDS_OLD).toBe("string");
      expect(form?.textContent).toContain(KIT_NEW_VOIDS_OLD);
    } finally {
      await a.unmount();
    }
  });

  it("drawn: the Settings card draws the new-kit line, then the check line, and says once that the current kit stops working", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u27") }));
    try {
      const lines = [...(a.page.querySelector("form")?.querySelectorAll("p.muted") ?? [])].map((p) => p.textContent);
      expect(lines.slice(0, 2)).toEqual(["Lost your kit? Make a new one: your current kit stops working in andvari as soon as you do. If someone saw your kit, a new one isn't enough, because with an old copy of the server's data it could still open your vault. To be safe, start a new account.", KIT_NEW_VOIDS_OLD]);
      expect(lines.join(" ").split("stops working").length - 1).toBe(1);
    } finally {
      await a.unmount();
    }
  });

  it("drawn: a kit replaced elsewhere when it is confirmed is never drawn again, while the new kit is made or when it is not made", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u19") }));
    let release: () => void = () => {};
    try {
      const kit = await makeKit(a.page);
      const copy = kit.secret.slice();
      const all = kitGroups(copy).join(" ");
      await click(buttonNamed(a.page, "I've saved it"));
      await settle(6);
      rotateWait = new Promise<void>((r) => {
        release = r;
      });
      rotateFails = true;
      staleNext = 1;
      await typeTheRightGroups(a.page, copy);
      await click(buttonNamed(a.page, "Confirm"));
      await settle(6);
      // While the new kit is made.
      expect(a.page.querySelector(".kit-document")).toBeNull();
      expect(a.page.textContent).not.toContain(all);
      expect(a.page.textContent).toContain(KIT_MAKING_NEW);
      expect(kit.secret.every((b) => b === 0)).toBe(true);
      release();
      await settle(6);
      // The new kit could not be made.
      expect(a.page.querySelector(".kit-document")).toBeNull();
      expect(a.page.textContent).not.toContain(all);
      expect(a.page.textContent).toContain(KIT_NEW_NOT_MADE);
      expect(buttonNamed(a.page, "Try again")).toBeTruthy();
    } finally {
      release();
      rotateWait = null;
      rotateFails = false;
      staleNext = 0;
      await a.unmount();
    }
  });

  it("drawn: a kit replaced elsewhere, a new kit not made, then a retry: the new kit says it replaced the old, not three wrong entries", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u22") }));
    try {
      const kit = await makeKit(a.page);
      const copy = kit.secret.slice();
      await click(buttonNamed(a.page, "I've saved it"));
      await settle(6);
      rotateFails = true;
      staleNext = 1;
      await typeTheRightGroups(a.page, copy);
      await click(buttonNamed(a.page, "Confirm"));
      await settle(6);
      expect(a.page.textContent).toContain(KIT_NEW_NOT_MADE);
      rotateFails = false;
      const before = made.length;
      await click(buttonNamed(a.page, "Try again"));
      await settle(6);
      expect(made.length).toBe(before + 1);
      expect(a.page.querySelector(".kit-document")).not.toBeNull();
      expect(a.page.textContent).toContain(kitGroups(made[made.length - 1]!.secret).join(" "));
      expect(a.page.textContent).toContain(KIT_REPLACED);
      expect(a.page.textContent).not.toContain(KIT_SHOWN_AGAIN);
    } finally {
      rotateFails = false;
      staleNext = 0;
      await a.unmount();
    }
  });

  it("the held check's key cannot be taken out of the browser's key store", async () => {
    const importKey = vi.spyOn(crypto.subtle, "importKey");
    try {
      await holdKitAtCheck({ userId: "u23", origin: ORIGIN }, acct("u23"), { secret: new Uint8Array(32).fill(4), pieceId: "piece-x" }, Date.now());
      const at = importKey.mock.calls.findIndex((c) => (c[2] as { name?: string }).name === "AES-GCM");
      expect(at).toBeGreaterThanOrEqual(0);
      const key = (await importKey.mock.results[at]!.value) as CryptoKey;
      expect(key.extractable).toBe(false);
      expect(key.algorithm.name).toBe("AES-GCM");
    } finally {
      importKey.mockRestore();
    }
  });

  it("the derived bytes of the held check's key are wiped once the key is made", async () => {
    const importKey = vi.spyOn(crypto.subtle, "importKey");
    try {
      await holdKitAtCheck({ userId: "u24", origin: ORIGIN }, acct("u24"), { secret: new Uint8Array(32).fill(5), pieceId: "piece-y" }, Date.now());
      const call = importKey.mock.calls.find((c) => (c[2] as { name?: string }).name === "AES-GCM");
      expect(call).toBeDefined();
      const raw = call![1] as Uint8Array;
      expect(raw.length).toBe(32);
      expect(raw.every((b) => b === 0)).toBe(true);
    } finally {
      importKey.mockRestore();
    }
  });

  it("drawn: a lock wipes a kit the card made after three wrong entries, not only the first", async () => {
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u20") }));
    const first = await makeKit(a.page);
    await click(buttonNamed(a.page, "I've saved it"));
    await settle(6);
    for (let n = 0; n < 3; n++) {
      for (const input of [...a.page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
      await click(buttonNamed(a.page, "Confirm"));
      await settle(3);
    }
    await settle(6);
    const next = made[made.length - 1]!;
    expect(next).not.toBe(first);
    expect(next.secret.some((b) => b !== 0)).toBe(true);
    await a.unmount();
    await settle(3);
    await untilQuiet();
    expect(next.secret.every((b) => b === 0)).toBe(true);
  });

  it("drawn: a kit whose making time is not known is never held at its check", async () => {
    const who = { userId: "u21", origin: ORIGIN };
    const a = await draw(createElement(RotateKitCard, { settings: sessionFor("u21") }));
    try {
      noMakingTime = true;
      await makeKit(a.page);
      await click(buttonNamed(a.page, "I've saved it"));
      await settle(6);
    } finally {
      noMakingTime = false;
      vi.restoreAllMocks();
    }
    await a.unmount();
    await settle(3);
    await untilQuiet();
    expect(heldKitSealed()).toBeNull();
    expect(heldKitWaiting(who, Date.now())).toBe(false);
  });
});
