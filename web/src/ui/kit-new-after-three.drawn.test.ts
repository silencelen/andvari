import { act, createElement, useState } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { OpenedAccount } from "../vault/accountopen";
import type { FreshKit, KitWire } from "../vault/kitflow";
import type { WebPin } from "../vault/pinstore";
import {
  KIT_MAKING_NEW,
  KIT_NEW_NOT_MADE,
  KIT_RECOVERY_STORED_KIT_GONE,
  KIT_RECOVERY_UNKNOWN_KIT_GONE,
  KIT_REPLACED,
  KIT_SHOWN_AGAIN,
  KIT_THREE_WRONG_RECOVERY_STORED,
  KIT_THREE_WRONG_RECOVERY_UNKNOWN,
  KIT_THREE_WRONG_SIGNUP_STORED,
  KIT_THREE_WRONG_SIGNUP_UNKNOWN,
  SIGNUP_STORED_KIT_GONE,
  SIGNUP_UNKNOWN_KIT_GONE,
} from "./copy";
import { buttonNamed, click, closePage, draw, openPage, settle, type } from "./dom.testkit";
import { KitGate, StoredKitCard } from "./KitCard";
import { Msg } from "./Msg";

/**
 * Three wrong entries at the kit's check: that kit is given up and a NEW kit is made over the session (the server's piece
 * is replaced, so the given-up kit opens nothing), shown at its own reveal step. The given-up kit's groups never appear
 * on the page again, and its bytes are wiped.
 */
const pin = { origin: "https://vault.example.org", card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
const opened = { identity: { publicKey: new Uint8Array(32).fill(3) } } as unknown as OpenedAccount;

const secretOf = (seed: number) => new Uint8Array(32).map((_, i) => (i * 7 + seed) & 0xff);

async function typeWrongThreeTimes(page: HTMLElement): Promise<void> {
  for (let n = 0; n < 3; n++) {
    for (const input of [...page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
    await click(buttonNamed(page, "Confirm"));
    await settle();
  }
}

describe("three wrong entries at the kit's check", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });

  it("drawn: a new kit is made and shown at its reveal step, the old kit's groups never come back, its bytes are wiped", async () => {
    const first: FreshKit = { secret: secretOf(1), pieceId: "piece-1" };
    const oldGroups = kitGroups(first.secret).join(" ");
    const second: FreshKit = { secret: secretOf(2), pieceId: "piece-2" };
    const newGroups = kitGroups(second.secret).join(" ");
    const confirmed: (string | null)[] = [];
    let made = 0;
    const wire: KitWire = {
      recoverySelfSetup: async () => "unused",
      recoverySelfConfirm: async (id) => {
        confirmed.push(id);
      },
    };
    const seen: string[] = [];
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => {
          made++;
          return second;
        },
        describe: () => "failed",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      expect(d.page.textContent).toContain(oldGroups);
      await click(buttonNamed(d.page, "I've saved it"));
      const watch = new MutationObserver(() => seen.push(d.page.textContent ?? ""));
      watch.observe(d.page, { childList: true, subtree: true, characterData: true });
      await typeWrongThreeTimes(d.page);
      await settle(6);
      watch.disconnect();
      expect(made).toBe(1);
      // The new kit, at its reveal step, with the line that says a new kit was made.
      expect(d.page.querySelector(".kit-document")).not.toBeNull();
      expect(d.page.textContent).toContain(newGroups);
      expect(d.page.textContent).toContain(KIT_SHOWN_AGAIN);
      // The old kit is never on the page again, at any moment after the check began.
      expect(seen.length).toBeGreaterThan(0);
      for (const text of seen) expect(text).not.toContain(oldGroups);
      expect(d.page.textContent).not.toContain(oldGroups);
      expect(first.secret.every((b) => b === 0)).toBe(true);
      expect(confirmed).toEqual([]);
    } finally {
      await d.unmount();
    }
  });

  it("drawn: when the new kit cannot be made, the old kit is not shown again and a retry makes one", async () => {
    const first: FreshKit = { secret: secretOf(11), pieceId: "piece-1" };
    const oldGroups = kitGroups(first.secret).join(" ");
    const second: FreshKit = { secret: secretOf(12), pieceId: "piece-2" };
    let calls = 0;
    const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => {
          calls++;
          if (calls === 1) throw new Error("offline");
          return second;
        },
        describe: () => "the server did not answer",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrongThreeTimes(d.page);
      await settle(6);
      expect(d.page.textContent).toContain("the server did not answer");
      expect(d.page.textContent).not.toContain(oldGroups);
      expect(d.page.querySelector(".kit-document")).toBeNull();
      await click(buttonNamed(d.page, "Try again"));
      await settle(6);
      expect(calls).toBe(2);
      expect(d.page.textContent).toContain(kitGroups(second.secret).join(" "));
      expect(d.page.textContent).not.toContain(oldGroups);
    } finally {
      await d.unmount();
    }
  });

  it("drawn: three wrong entries, a new kit not made, then a retry: the new kit says the groups did not match", async () => {
    const first: FreshKit = { secret: secretOf(13), pieceId: "piece-1" };
    const second: FreshKit = { secret: secretOf(14), pieceId: "piece-2" };
    let calls = 0;
    const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => {
          calls++;
          if (calls === 1) throw new Error("offline");
          return second;
        },
        describe: () => "the server did not answer",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrongThreeTimes(d.page);
      await settle(6);
      expect(d.page.textContent).toContain(KIT_NEW_NOT_MADE);
      await click(buttonNamed(d.page, "Try again"));
      await settle(6);
      expect(calls).toBe(2);
      expect(d.page.querySelector(".kit-document")).not.toBeNull();
      expect(d.page.textContent).toContain(KIT_SHOWN_AGAIN);
      expect(d.page.textContent).not.toContain(KIT_REPLACED);
    } finally {
      await d.unmount();
    }
  });

  it("drawn: while the new kit is made, a visible line beside the spinner says so, in a status region", async () => {
    const first: FreshKit = { secret: secretOf(31), pieceId: "piece-1" };
    let release: (k: FreshKit) => void = () => {};
    const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: () => new Promise<FreshKit>((r) => (release = r)),
        describe: () => "failed",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrongThreeTimes(d.page);
      await settle(3);
      const status = [...d.page.querySelectorAll('[role="status"]')].filter((e) => e.textContent === KIT_MAKING_NEW);
      expect(status.length).toBe(1);
      expect(status[0]!.classList.contains("visually-hidden")).toBe(false);
      expect(status[0]!.querySelector(".busy .dial")).not.toBeNull();
      release({ secret: secretOf(32), pieceId: "piece-2" });
      await settle(6);
      expect(d.page.textContent).not.toContain(KIT_MAKING_NEW);
    } finally {
      await d.unmount();
    }
  });

  it("drawn: when the new kit cannot be made, a line says no new kit was made, before the reason and the retry", async () => {
    const first: FreshKit = { secret: secretOf(41), pieceId: "piece-1" };
    const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => {
          throw new Error("offline");
        },
        describe: () => "the server did not answer",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrongThreeTimes(d.page);
      await settle(6);
      const text = d.page.textContent ?? "";
      expect(text).toContain(KIT_NEW_NOT_MADE);
      expect(text.indexOf(KIT_NEW_NOT_MADE)).toBeLessThan(text.indexOf("the server did not answer"));
      expect(text.indexOf("the server did not answer")).toBeGreaterThan(-1);
      expect(buttonNamed(d.page, "Try again")).toBeTruthy();
    } finally {
      await d.unmount();
    }
  });

  // A kit the server holds without a session, after three wrong entries: wiped and taken off the screen, and the line
  // that stays is the one that goes with the card's own idle-limit line (each keeps that line's caution).
  const storedForms: [string, string, string][] = [
    ["a kit recovery the server stored", KIT_RECOVERY_STORED_KIT_GONE, KIT_THREE_WRONG_RECOVERY_STORED],
    ["a kit recovery whose outcome cannot be told", KIT_RECOVERY_UNKNOWN_KIT_GONE, KIT_THREE_WRONG_RECOVERY_UNKNOWN],
    ["a registration the server stored", SIGNUP_STORED_KIT_GONE, KIT_THREE_WRONG_SIGNUP_STORED],
    ["a registration whose outcome cannot be told", SIGNUP_UNKNOWN_KIT_GONE, KIT_THREE_WRONG_SIGNUP_UNKNOWN],
  ];
  for (const [form, gone, after] of storedForms) {
    it(`drawn: ${form}: three wrong entries take the kit off the screen, wipe it, and leave its own line`, async () => {
      const kit: FreshKit = { secret: secretOf(21), pieceId: null };
      const all = kitGroups(kit.secret).join(" ");
      const seen: string[] = [];
      // As the sign-in screens do: the card until it is seen, then the one line that stays.
      function Shown() {
        const [stays, setStays] = useState<string | null>(null);
        if (stays !== null) return createElement(Msg, { kind: "err", children: stays });
        return createElement(StoredKitCard, {
          line: "the line",
          gone,
          kit,
          email: "gil@example.org",
          pin,
          accountId: "abcd-efgh",
          onSeen: (s: string) => {
            seen.push(s);
            setStays(s);
          },
        });
      }
      const d = await draw(createElement(Shown));
      try {
        expect(d.page.textContent).toContain(all);
        await click(buttonNamed(d.page, "I've saved it"));
        await typeWrongThreeTimes(d.page);
        await act(async () => {});
        expect(typeof after).toBe("string");
        expect(seen).toEqual([after]);
        expect(d.page.textContent).toBe(after);
        expect(d.page.textContent).not.toContain(gone);
        expect(d.page.querySelector(".kit-document")).toBeNull();
        expect(d.page.querySelector("input")).toBeNull();
        expect(d.page.textContent).not.toContain(all);
        expect(kit.secret.every((b) => b === 0)).toBe(true);
      } finally {
        await d.unmount();
      }
    });
  }
});
