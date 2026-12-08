import { describe, expect, it } from "vitest";
import { ASK_GRACE_MS, FakeAskDevice, FakeAskGate } from "./askgate-fake.testkit";
import type { SecretField } from "./store";

/**
 * The web stand-in for the ask before a secret is shown or copied: the one road for a value (requestSecret), the
 * grace per tab, the lock after five wrong answers, and what that lock leaves for the next unlock.
 */
const ACCOUNT = "acc-1";
const MASTER = "pw-a1";
const STORED = "pw-b2";

function tab(device = new FakeAskDevice(), locked = false) {
  const clock = { t: 1_000 };
  const gate = new FakeAskGate({
    device,
    account: ACCOUNT,
    master: MASTER,
    now: () => clock.t,
    reveal: (itemId: string, field: SecretField) => (itemId === "item-1" && field === "password" ? STORED : null),
    locked,
  });
  return { gate, clock, device };
}

/** Whether [p] has settled, without waiting for it. */
async function settled<T>(p: Promise<T>): Promise<{ done: boolean; value?: T }> {
  const marker = Symbol("open");
  const v = await Promise.race([p, Promise.resolve(marker)]);
  return v === marker ? { done: false } : { done: true, value: v as T };
}

describe("the web stand-in for the ask: requestSecret", () => {
  it("outside the grace puts the ask on show and hands the value over after the yes", async () => {
    const { gate } = tab();
    const p = gate.requestSecret("item-1", "password", "show");
    expect(await settled(p)).toEqual({ done: false });
    expect(gate.ask).toEqual({ use: "show", itemId: "item-1", wrongTries: 0, waitUntil: null });
    await expect(gate.answerAsk(MASTER)).resolves.toBe("ok");
    await expect(p).resolves.toBe(STORED);
    expect(gate.ask).toBeNull();
  });

  it("inside the grace hands the value over at once, and uses do not extend the grace", async () => {
    const { gate, clock } = tab();
    const first = gate.requestSecret("item-1", "password", "show");
    await gate.answerAsk(MASTER);
    await first;
    clock.t += ASK_GRACE_MS - 1;
    await expect(gate.requestSecret("item-1", "password", "copy")).resolves.toBe(STORED);
    expect(gate.ask).toBeNull();
    clock.t += 1;
    const late = gate.requestSecret("item-1", "password", "copy");
    expect(await settled(late)).toEqual({ done: false });
    expect(gate.ask?.use).toBe("copy");
  });

  it("resolves null after a cancel", async () => {
    const { gate } = tab();
    const p = gate.requestSecret("item-1", "password", "copy");
    gate.cancelAsk();
    await expect(p).resolves.toBeNull();
    await expect(gate.answerAsk(MASTER)).resolves.toBe("wrong");
  });

  it("resolves null after a lock, and the unlock does not hand it over", async () => {
    const { gate } = tab();
    const p = gate.requestSecret("item-1", "password", "show");
    gate.lock();
    await expect(p).resolves.toBeNull();
    expect(gate.unlockWithPassword(MASTER)).toBe(true);
    expect(gate.ask).toBeNull();
  });

  it("resolves null at the lock after five wrong answers", async () => {
    const { gate } = tab();
    const p = gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 4; i++) await expect(gate.answerAsk("pw-bad")).resolves.toBe("wrong");
    expect(gate.ask?.wrongTries).toBe(4);
    expect(await settled(p)).toEqual({ done: false });
    await gate.answerAsk("pw-bad");
    expect(gate.locked).toBe(true);
    expect(gate.notice).toBe("ask-locked-after-wrong-answers");
    await expect(p).resolves.toBeNull();
  });

  it("resolves null at once while locked, and a later request takes the place of an earlier one", async () => {
    const { gate } = tab();
    const first = gate.requestSecret("item-1", "password", "show");
    const second = gate.requestSecret("item-1", "password", "copy");
    await expect(first).resolves.toBeNull();
    await gate.answerAsk(MASTER);
    await expect(second).resolves.toBe(STORED);
    gate.lock();
    await expect(gate.requestSecret("item-1", "password", "show")).resolves.toBeNull();
  });

  it("checks every character: another length or one character off is wrong", async () => {
    const { gate } = tab();
    const p = gate.requestSecret("item-1", "password", "show");
    for (const typed of [`${MASTER}x`, MASTER.slice(0, -1), `${MASTER.slice(0, -1)}2`, ""]) await expect(gate.answerAsk(typed)).resolves.toBe("wrong");
    expect(gate.ask?.wrongTries).toBe(4);
    await gate.answerAsk(MASTER);
    await expect(p).resolves.toBe(STORED);
  });
});

describe("the web stand-in for the ask: the setting and the tabs", () => {
  it("turning the setting off is asked first, with no item; on is at once and ends the grace", async () => {
    const { gate } = tab();
    const off = gate.setAskAgain(false);
    expect(gate.ask).toEqual({ use: "setting-off", itemId: null, wrongTries: 0, waitUntil: null });
    expect(gate.askAgainOn).toBe(true);
    await gate.answerAsk(MASTER);
    await off;
    expect(gate.askAgainOn).toBe(false);
    await expect(gate.requestSecret("item-1", "password", "show")).resolves.toBe(STORED);
    await gate.setAskAgain(true);
    expect(gate.askAgainOn).toBe(true);
    expect(gate.ask).toBeNull();
    expect(await settled(gate.requestSecret("item-1", "password", "show"))).toEqual({ done: false });
  });

  it("the grace is this tab's only, while the count is the browser's", async () => {
    const { gate, device } = tab();
    const p = gate.requestSecret("item-1", "password", "show");
    await gate.answerAsk("pw-bad");
    await gate.answerAsk(MASTER);
    await p;
    const other = tab(device).gate;
    const q = other.requestSecret("item-1", "password", "show");
    expect(await settled(q)).toEqual({ done: false });
    expect(other.ask?.wrongTries).toBe(1);
  });
});

describe("the web stand-in for the ask: after the lock of five wrong answers", () => {
  it("the next unlock is by master password only, over a restart, and only it clears the count and the notice", async () => {
    const { gate, device } = tab();
    expect(gate.quickUnlockOffered).toBe(true);
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 5; i++) await gate.answerAsk("pw-bad");
    expect(gate.locked).toBe(true);
    expect(gate.quickUnlockOffered).toBe(false);
    expect(gate.quickUnlock()).toBe(false);

    const restarted = tab(device, true).gate;
    expect(restarted.quickUnlockOffered).toBe(false);
    expect(restarted.quickUnlock()).toBe(false);
    expect(restarted.locked).toBe(true);
    expect(restarted.notice).toBe("ask-locked-after-wrong-answers");
    expect(restarted.unlockWithPassword("pw-bad")).toBe(false);
    expect(restarted.notice).toBe("ask-locked-after-wrong-answers");
    expect(restarted.unlockWithPassword(MASTER)).toBe(true);
    expect(restarted.quickUnlockOffered).toBe(true);
    void restarted.requestSecret("item-1", "password", "show");
    expect(restarted.ask?.wrongTries).toBe(0);
    restarted.lock();
    expect(restarted.notice).toBeNull();
  });

  it("a quick unlock clears neither the count nor the notice", async () => {
    const { gate } = tab();
    void gate.requestSecret("item-1", "password", "show");
    for (let i = 0; i < 3; i++) await gate.answerAsk("pw-bad");
    gate.lock();
    expect(gate.quickUnlock()).toBe(true);
    void gate.requestSecret("item-1", "password", "show");
    expect(gate.ask?.wrongTries).toBe(3);
    await gate.answerAsk("pw-bad");
    await gate.answerAsk("pw-bad");
    expect(gate.locked).toBe(true);
    expect(gate.notice).toBe("ask-locked-after-wrong-answers");
  });
});

describe("the web stand-in for the ask: notice and change signal", () => {
  it("the notice reads the lock after five wrong answers while locked, and a correct master unlock clears it", async () => {
    const { gate } = tab();
    expect(gate.notice).toBeNull();
    for (let i = 0; i < 5; i++) {
      void gate.requestSecret("item-1", "password", "copy");
      await gate.answerAsk("not it");
    }
    expect(gate.locked).toBe(true);
    expect(gate.notice).toBe("ask-locked-after-wrong-answers");
    expect(gate.unlockWithPassword(MASTER)).toBe(true);
    expect(gate.notice).toBeNull();
  });

  it("calls a listener on every change, wherever it came from, and not after its unsubscribe", async () => {
    const { gate } = tab();
    let calls = 0;
    const off = gate.subscribe(() => {
      calls++;
    });
    const p = gate.requestSecret("item-1", "password", "show");
    expect(calls).toBe(1);
    await gate.answerAsk("not it");
    expect(calls).toBe(2);
    gate.lock();
    await p;
    expect(calls).toBeGreaterThanOrEqual(3);
    const before = calls;
    off();
    expect(gate.unlockWithPassword(MASTER)).toBe(true);
    expect(calls).toBe(before);
  });
});
