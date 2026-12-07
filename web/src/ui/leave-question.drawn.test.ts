// Leave on a shared vault's settings, drawn: the press asks first, in the question and the line under it that every app
// shows; Cancel leaves nothing; only "Leave vault" leaves, once. Drawn over a stub of the store that counts the leaves.
import { createElement } from "react";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { adVaultMeta } from "../crypto/ad";
import { toB64, utf8 } from "../crypto/bytes";
import { seal } from "../crypto/envelope";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { family as familyShared } from "../vault/fakesyncserver.testkit";
import type { VaultInfo, VaultStore } from "../vault/store";
import { fill, LEAVE_LINE, LEAVE_QUESTION, LEAVE_QUESTION_UNNAMED } from "./copy";
import { buttonNamed, buttonsNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { LeaveControl } from "./Sharing";

const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

const family: VaultInfo = { vaultId: V, type: "shared", name: "Family", role: "writer", createdAt: 1 };

function storeCounting(leaves: string[]): VaultStore {
  return { leaveSharedVault: async (vaultId: string) => { leaves.push(vaultId); } } as unknown as VaultStore;
}

async function drawLeave(vault: VaultInfo, store: VaultStore): Promise<Drawn> {
  const screen = await draw(createElement(LeaveControl, { vault, store, onChanged: () => {} }));
  await settle();
  return screen;
}

let screen: Drawn | null = null;
beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  openPage();
});
afterEach(async () => {
  await screen?.unmount();
  screen = null;
  await closePage();
});

describe("Leave asks first, in the shared words", () => {
  it("the words are the approved ones", () => {
    expect(LEAVE_QUESTION).toBe("Leave “{0}”?");
    expect(LEAVE_QUESTION_UNNAMED).toBe("Leave this vault?");
    expect(LEAVE_LINE).toBe(
      "You'll lose access to it on all your devices, and changes to it that haven't synced are lost. Everyone else keeps it, and only its owner can add you back.",
    );
  });

  it("the press shows the question naming the vault and the line under it, and the old note is gone", async () => {
    const leaves: string[] = [];
    screen = await drawLeave(family, storeCounting(leaves));
    await click(buttonNamed(screen.page, "Leave"));
    const text = screen.page.textContent ?? "";
    expect(text).toContain(fill(LEAVE_QUESTION, "Family"));
    expect(text).toContain(LEAVE_LINE);
    expect(text).not.toContain("already knew");
    expect(text).not.toContain("will be discarded");
    expect(buttonsNamed(screen.page, "Cancel")).toHaveLength(1);
    expect(buttonsNamed(screen.page, "Leave vault")).toHaveLength(1);
    expect(leaves).toEqual([]);
  });

  it("a vault with no name is asked about without quotes", async () => {
    screen = await drawLeave({ ...family, name: "" }, storeCounting([]));
    await click(buttonNamed(screen.page, "Leave"));
    const text = screen.page.textContent ?? "";
    expect(text).toContain(LEAVE_QUESTION_UNNAMED);
    expect(text).not.toContain("“");
  });

  // Through the store: a member holding the vault's key seals a meta whose name is empty, or the meta does not open.
  // The list shows a stand-in name for such a vault; the question must not put that stand-in in quotes.
  for (const [what, metaOf] of [
    ["an empty name", (vk: Uint8Array, id: string) => toB64(seal(vk, utf8(JSON.stringify({ name: "" })), adVaultMeta(id)))],
    ["a name that cannot be read", () => toB64(randomBytes(64))],
  ] as const) {
    it(`a shared vault with ${what}, listed by the store, is asked about without quotes`, async () => {
      const f = await familyShared();
      const vk = f.bob.account.logKeyRing().get(f.old);
      expect(vk).toBeDefined();
      f.server.metas.set(f.old, metaOf(vk!, f.old));
      await f.bob.store.sync();
      const listedVault = f.bob.store.vaults().find((v) => v.vaultId === f.old);
      expect(listedVault?.type).toBe("shared");
      expect(listedVault?.name, "the list keeps its stand-in name").toBe("Shared");
      screen = await drawLeave(listedVault!, f.bob.store);
      await click(buttonNamed(screen.page, "Leave"));
      const text = screen.page.textContent ?? "";
      expect(text).toContain(LEAVE_QUESTION_UNNAMED);
      expect(text).not.toContain("“");
      expect(text).toContain(LEAVE_LINE);
    });
  }

  it("Cancel leaves nothing; Leave vault leaves once", async () => {
    const leaves: string[] = [];
    screen = await drawLeave(family, storeCounting(leaves));
    await click(buttonNamed(screen.page, "Leave"));
    await click(buttonNamed(screen.page, "Cancel"));
    expect(screen.page.textContent).not.toContain(LEAVE_LINE);
    expect(leaves).toEqual([]);
    await click(buttonNamed(screen.page, "Leave"));
    await click(buttonNamed(screen.page, "Leave vault"));
    await settle();
    expect(leaves).toEqual([V]);
  });
});
