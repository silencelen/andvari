import { act, createElement } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { kitGroups } from "../crypto/trust/recoverykit";
import type { WebPin } from "../vault/pinstore";
import { buttonNamed, click, closePage, draw, openPage } from "./dom.testkit";
import { KitCard } from "./KitCard";

/**
 * Once the person has said the kit is saved and the step that asks for three of its groups is on show, nothing on the
 * page leads back to the kit: the person proves they can read the kit from where they saved it. Drawn, with the
 * person's own presses and the browser's Back.
 */
const pin = { origin: "https://vault.example.org", card0Hash: "a".repeat(64), name: "RmFtaWx5", kind: "private" } as unknown as WebPin;

describe("the kit's check step", () => {
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });

  it("drawn: the check step offers Confirm alone, and neither a press nor the browser's Back shows the kit again", async () => {
    const secret = new Uint8Array(32).map((_, i) => i + 7);
    const all = kitGroups(secret).join(" ");
    const d = await draw(createElement(KitCard, { secret, email: "gil@example.org", pin, accountId: "abcd-efgh", nowMs: 0, onConfirmed: () => {}, onTimeout: () => {} }));
    try {
      expect(d.page.querySelector(".kit-document")).not.toBeNull();
      expect(d.page.textContent).toContain(all);
      await click(buttonNamed(d.page, "I've saved it"));
      expect([...d.page.querySelectorAll("button")].map((b) => b.textContent)).toEqual(["Confirm"]);
      expect(d.page.querySelector(".kit-document")).toBeNull();
      expect(d.page.textContent).not.toContain(all);
      // The browser's Back: the page's history moves, and the check step stays as it is.
      await act(async () => {
        window.dispatchEvent(new PopStateEvent("popstate", { state: null }));
      });
      expect(d.page.querySelector(".kit-document")).toBeNull();
      expect(d.page.textContent).not.toContain(all);
      expect([...d.page.querySelectorAll("button")].map((b) => b.textContent)).toEqual(["Confirm"]);
    } finally {
      await d.unmount();
    }
  });
});
