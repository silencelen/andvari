import "fake-indexeddb/auto";
import { createElement } from "react";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiClient } from "../api/client";
import { memoryStorage } from "../api/devicesecret";
import type { AccountStateResponseV2 } from "../api/wire";
import type { WireApi } from "../api/wireclient";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import type { OpenedAccount } from "../vault/accountopen";
import type { PinStore } from "../vault/pinstore";
import { CREATE_ACCOUNT_HERE, KIT_TITLE } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, pressEnter, settle, type } from "./dom.testkit";
import { browserStorages, KDF, ORIGIN, pinnedStore, RemakeServer } from "./forget-earlier.testkit";
import { writeSignupRecovery } from "./opensession";
import { FreshStart } from "./Welcome";

/**
 * The sign-up's recovery record where the server takes its write and this browser's storage then refuses to keep it:
 * whether the record reached the account cannot be told here, so the step that says the record could not be saved, with
 * its button to try again, is shown (the account exists by then, and the step stands before its new kit, which is never
 * skipped). Drawn, with the person's own acts, over a server that keeps the account state.
 */
const EMAIL = "alice@example.com";
const PASSWORD = "correct horse Battery 9 staple";
const U = "11111111-1111-4111-8111-111111111111";

class StateServer extends RemakeServer {
  sealedState: string | null = null;
  seq = 0;
  puts = 0;
  /** Run once the server has taken a write of the account state, before its answer reaches the browser. */
  afterPut: () => void = () => {};
  async accountState(): Promise<AccountStateResponseV2> {
    return { sealedState: this.sealedState, seq: this.seq };
  }
  async putAccountState(sealedState: string, baseSeq: number): Promise<AccountStateResponseV2> {
    if (baseSeq !== this.seq) throw new Error("stale");
    this.sealedState = sealedState;
    this.seq++;
    this.puts++;
    this.afterPut();
    return { sealedState, seq: this.seq };
  }
}

/** Storage that writes until [refuse] is called, and refuses every write from then until [writeAgain]. */
function refusingStorage() {
  const storage = memoryStorage();
  const set = storage.set;
  return {
    storage,
    refuse: () => {
      storage.set = () => {
        throw new Error("QuotaExceededError");
      };
    },
    writeAgain: () => {
      storage.set = set;
    },
  };
}

async function until(what: string, holds: () => boolean, ms = 60_000): Promise<void> {
  const end = Date.now() + ms;
  while (!holds()) {
    if (Date.now() > end) throw new Error(`never: ${what}`);
    await settle(1);
    await new Promise((r) => setTimeout(r, 20));
  }
}

describe("the sign-up's recovery record, kept by the server and refused by this browser's storage", () => {
  let st: ReturnType<typeof browserStorages>;
  let drawn: Drawn | null = null;
  beforeAll(async () => {
    await initSodium();
    openPage();
  });
  afterAll(async () => {
    await closePage();
  });
  beforeEach(() => {
    st = browserStorages();
    vi.stubGlobal(
      "fetch",
      vi.fn(() => Promise.reject(new Error("nothing may be sent"))),
    );
  });
  afterEach(async () => {
    await drawn?.unmount();
    drawn = null;
    vi.unstubAllGlobals();
    st.restore();
  });

  /** Draws the sign-up and walks it as a person does, up to the end of the registration's recovery record. */
  async function signedUp(server: StateServer, keeps: ReturnType<typeof refusingStorage>) {
    const pins = await pinnedStore();
    const pin = pins.pinFor(ORIGIN);
    if (pin === null) throw new Error("no pin");
    const ctx = { client: new ApiClient(ORIGIN), wire: server as unknown as WireApi, pins: pins as PinStore, origin: ORIGIN, storage: keeps.storage };
    const policy = { signup: { mode: "open", full: false, ageConfirmRequired: false, powBits: 0 }, kdfParams: KDF } as never;
    drawn = await draw(createElement(FreshStart, { ctx, policy, policyError: false, onRetryPolicy: async () => {}, mode: { fresh: true }, onReady: () => {}, onForget: () => {}, pin, cardNotice: null }));
    const page = drawn.page;
    await click(buttonNamed(page, CREATE_ACCOUNT_HERE));
    const email = page.querySelector("input[type=email]") as HTMLInputElement;
    await type(email, EMAIL);
    await pressEnter(email);
    await until("the code step", () => page.querySelector("input[autocomplete=one-time-code]") !== null);
    const code = page.querySelector("input[autocomplete=one-time-code]") as HTMLInputElement;
    await type(code, "123456");
    await pressEnter(code);
    await until("the account step", () => page.querySelectorAll("input[type=password]").length === 2);
    await type(page.querySelector("input[autocomplete=name]") as HTMLInputElement, "Alice");
    const [pw, again] = [...page.querySelectorAll("input[type=password]")] as HTMLInputElement[];
    await type(pw!, PASSWORD);
    await type(again!, PASSWORD);
    await pressEnter(again);
    await until("the record's write", () => server.puts > 0, 120_000);
    await turns();
    return page;
  }

  /** What follows a write's answer runs without waiting on anything: a few turns let it end and be drawn. */
  async function turns(): Promise<void> {
    for (let i = 0; i < 10; i++) {
      await settle(1);
      await new Promise((r) => setTimeout(r, 20));
    }
  }

  /** The screen as the person sees it: the kit's title, the record step's line (read from the page), its button, any field. */
  const screen = (page: HTMLElement, recordLine: string | null = null) => ({
    kit: (page.textContent ?? "").includes(KIT_TITLE),
    errors: page.querySelectorAll(".msg.err").length,
    recordLine: recordLine !== null && (page.textContent ?? "").includes(recordLine),
    primary: page.querySelectorAll("button.primary").length,
    fields: page.querySelectorAll("input").length,
  });
  const mirrored = (keeps: ReturnType<typeof refusingStorage>) => [...keeps.storage.map.keys()].some((k) => k.startsWith("andvari.recmirror."));

  /** Presses the record step's one button ("Try again"), where the record step is what is drawn. */
  async function tryAgain(page: HTMLElement, server: StateServer, puts: number): Promise<void> {
    const button = page.querySelectorAll("button.primary");
    if (button.length !== 1 || page.querySelectorAll("input").length !== 0) return;
    await click(button[0]!);
    await until("the try's write", () => server.puts > puts, 10_000).catch(() => {});
    await turns();
  }

  it("drawn: the record's step with its button to try again shows, not the kit; a try with storage writing again writes the record, and the kit shows with no line of the record step", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    server.afterPut = keeps.refuse;
    const page = await signedUp(server, keeps);
    const line = page.querySelector(".msg.err")?.textContent ?? null;
    const first = { sent: server.sent.includes("register"), puts: server.puts, screen: screen(page, line) };
    keeps.writeAgain();
    server.afterPut = () => {};
    await tryAgain(page, server, 1);
    expect({ first, retried: { puts: server.puts, mirrored: mirrored(keeps), screen: screen(page, line) } }).toEqual({
      first: { sent: true, puts: 1, screen: { kit: false, errors: 1, recordLine: true, primary: 1, fields: 0 } },
      retried: { puts: 2, mirrored: true, screen: expect.objectContaining({ kit: true, errors: 0, recordLine: false }) },
    });
  }, 180_000);

  it("drawn: a try whose write is again not known stays on the record step with its line, and no kit shows", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    server.afterPut = keeps.refuse;
    const page = await signedUp(server, keeps);
    const line = page.querySelector(".msg.err")?.textContent ?? null;
    // Storage writes again for the try's read, and refuses again once the server has taken the try's write.
    keeps.writeAgain();
    await tryAgain(page, server, 1);
    expect({ puts: server.puts, mirrored: mirrored(keeps), screen: screen(page, line) }).toEqual({
      puts: 2,
      mirrored: false,
      screen: { kit: false, errors: 1, recordLine: true, primary: 1, fields: 0 },
    });
  }, 180_000);

  it("drawn: where the record is written at once, the kit shows after the registration, with no record step", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    const page = await signedUp(server, keeps);
    expect({ puts: server.puts, mirrored: mirrored(keeps), screen: screen(page) }).toEqual({
      puts: 1,
      mirrored: true,
      screen: expect.objectContaining({ kit: true, errors: 0 }),
    });
  }, 180_000);

  it("the sign-up's record answers that its outcome is not known (it is shown with a retry)", async () => {
    const server = new StateServer();
    const keeps = refusingStorage();
    server.afterPut = keeps.refuse;
    const opened = { userId: U, uvk: randomBytes(32) } as unknown as OpenedAccount;
    const ctx = { wire: server as unknown as WireApi, storage: keeps.storage };
    const kind = await writeSignupRecovery(ctx, opened, 1_763_164_800_000);
    keeps.writeAgain();
    server.afterPut = () => {};
    const retried = await writeSignupRecovery(ctx, opened, 1_763_164_800_000).catch((e: unknown) => `threw: ${String(e)}`);
    expect({ kind, retried, puts: server.puts }).toEqual({ kind: "unknown", retried: "written", puts: 2 });
  });
});
