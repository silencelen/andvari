import { createElement } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import type { OpenedAccount } from "../vault/accountopen";
import type { FreshKit, KitWire } from "../vault/kitflow";
import type { WebPin } from "../vault/pinstore";
import { ApiError } from "../api/client";
import { kitGroups } from "../crypto/trust/recoverykit";
import { KIT_NEW_WRONG_PASSWORD, KIT_REPLACED, KIT_ROTATE_WRONG_PASSWORD, KIT_SHOWN_AGAIN, KIT_WRONG_ENTRY } from "./copy";
import { buttonNamed, click, closePage, draw, openPage, settle, type } from "./dom.testkit";
import { KitGate } from "./KitCard";
import { kitRotateText } from "./reauthtext";

/**
 * The kit's check after groups that did not match: its own line beside the tries line; after the third wrong entry the
 * new kit comes with its notice in plain ink on the ordinary hairline, and no such line. A wrong master password at the
 * new kit's password step has its own line.
 */
const pin = { origin: "https://vault.example.org", card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;
const opened = { identity: { publicKey: new Uint8Array(32).fill(3) } } as unknown as OpenedAccount;
const secretOf = (seed: number) => new Uint8Array(32).map((_, i) => (i * 7 + seed) & 0xff);

async function typeWrong(page: HTMLElement, times: number): Promise<void> {
  for (let n = 0; n < times; n++) {
    for (const input of [...page.querySelectorAll("input")]) await type(input as HTMLInputElement, "zzzz");
    await click(buttonNamed(page, "Confirm"));
    await settle();
  }
}

function gate(first: FreshKit, second: FreshKit) {
  const wire: KitWire = { recoverySelfSetup: async () => "unused", recoverySelfConfirm: async () => {} };
  return createElement(KitGate, {
    wire,
    kit: first,
    email: "gil@example.org",
    pin,
    opened,
    rotate: async () => second,
    describe: () => "failed",
    onDone: () => {},
    onTimeout: () => {},
  });
}

describe("a wrong entry at the kit's check", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });

  it("drawn: one wrong entry says its line beside the tries line, on the check", async () => {
    const d = await draw(gate({ secret: secretOf(41), pieceId: "piece-1" }, { secret: secretOf(42), pieceId: "piece-2" }));
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrong(d.page, 1);
      expect(KIT_WRONG_ENTRY).toBe("Those groups don't match. Check them against the copy you saved, then try again.");
      const err = [...d.page.querySelectorAll(".msg.err")];
      expect(err.length).toBe(1);
      expect(err[0]!.textContent).toContain(KIT_WRONG_ENTRY);
      expect(err[0]!.textContent).toContain("2 tries left.");
      expect(d.page.querySelector("form")).not.toBeNull();
    } finally {
      await d.unmount();
    }
  });

  it("drawn: after the third, no such line, and the new kit's notice is plain ink on the hairline", async () => {
    const d = await draw(gate({ secret: secretOf(43), pieceId: "piece-1" }, { secret: secretOf(44), pieceId: "piece-2" }));
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrong(d.page, 3);
      await settle(6);
      expect(d.page.textContent).not.toContain(KIT_WRONG_ENTRY);
      const notice = d.page.querySelector(".msg.note");
      expect(notice?.textContent).toBe(KIT_SHOWN_AGAIN);
      expect(d.page.querySelector(".msg.info")).toBeNull();
    } finally {
      await d.unmount();
    }
  });

  it("drawn: a kit replaced elsewhere, then three wrong entries and a failed make: Try again says why by the tries", async () => {
    const first: FreshKit = { secret: secretOf(45), pieceId: "piece-1" };
    const firstGroups = kitGroups(first.secret);
    const made = [secretOf(46), secretOf(47)];
    let calls = 0;
    let confirms = 0;
    const wire: KitWire = {
      recoverySelfSetup: async () => "unused",
      recoverySelfConfirm: async () => {
        confirms++;
        if (confirms === 1) throw new ApiError(409, "recovery_piece_stale", "stale");
      },
    };
    const d = await draw(
      createElement(KitGate, {
        wire,
        kit: first,
        email: "gil@example.org",
        pin,
        opened,
        rotate: async () => {
          calls++;
          if (calls === 2) throw new Error("offline");
          return { secret: made[Math.min(calls, 2) - 1]!, pieceId: `piece-${calls + 1}` };
        },
        describe: () => "the server did not answer",
        onDone: () => {},
        onTimeout: () => {},
      }),
    );
    try {
      await click(buttonNamed(d.page, "I've saved it"));
      for (const label of [...d.page.querySelectorAll("label")]) {
        const m = /^Group (\d+)$/.exec(label.textContent ?? "");
        if (!m) continue;
        await type(d.page.querySelector(`#${CSS.escape(label.htmlFor)}`) as HTMLInputElement, firstGroups[Number(m[1]) - 1]!);
      }
      await click(buttonNamed(d.page, "Confirm"));
      await settle(6);
      expect(calls).toBe(1);
      expect(d.page.textContent).toContain(KIT_REPLACED);
      await click(buttonNamed(d.page, "I've saved it"));
      await typeWrong(d.page, 3);
      await settle(6);
      expect(calls).toBe(2);
      await click(buttonNamed(d.page, "Try again"));
      await settle(6);
      expect(calls).toBe(3);
      expect(d.page.textContent).toContain(KIT_SHOWN_AGAIN);
      expect(d.page.textContent).not.toContain(KIT_REPLACED);
    } finally {
      await d.unmount();
    }
  });

  it("a wrong master password when a new kit is made says one line on every step", () => {
    expect(KIT_NEW_WRONG_PASSWORD).toBe("That master password isn't right, so no kit was made. Try again.");
    // The Settings form says it too; both forms are drawn in kit-check-after-lock.drawn.test.ts.
    expect(kitRotateText({ kind: "wrong_password" })).toBe(KIT_ROTATE_WRONG_PASSWORD);
    expect(KIT_ROTATE_WRONG_PASSWORD).toBe(KIT_NEW_WRONG_PASSWORD);
  });
});
