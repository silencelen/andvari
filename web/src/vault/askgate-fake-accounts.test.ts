import { describe, expect, it } from "vitest";
import { ASK_LOCK_AFTER, FakeAskDevice, FakeAskGate } from "./askgate-fake.testkit";
import type { SecretField } from "./store";

/**
 * The web stand-in for the ask, over several tabs and accounts of one browser: the lock notice belongs to the account
 * the ask locked, the lock after five wrong answers reaches every tab of that account, and turning the setting on while
 * it is on leaves a waiting ask alone.
 */
const MASTER = "pw-a1";
const STORED = "pw-b2";

function tab(device: FakeAskDevice, account: string, locked = false): FakeAskGate {
  return new FakeAskGate({
    device,
    account,
    master: MASTER,
    now: () => 1_000,
    reveal: (itemId: string, field: SecretField) => (itemId === "item-1" && field === "password" ? STORED : null),
    locked,
  });
}

/** Five wrong answers to an ask in [gate]; resolves with what its request got (null: the lock dropped it). */
async function lockByWrongAnswers(gate: FakeAskGate): Promise<string | null> {
  const p = gate.requestSecret("item-1", "password", "show");
  for (let i = 0; i < ASK_LOCK_AFTER; i++) await gate.answerAsk("pw-bad");
  return p;
}

describe("the web stand-in for the ask: accounts and tabs", () => {
  it("the lock notice belongs to the account the ask locked", async () => {
    const device = new FakeAskDevice();
    const a = tab(device, "acc-a");
    await lockByWrongAnswers(a);
    expect(a.notice).toBe("ask-locked-after-wrong-answers");
    const b = tab(device, "acc-b", true);
    expect(b.notice).toBeNull();
    expect(b.unlockWithPassword(MASTER)).toBe(true);
    const aAgain = tab(device, "acc-a", true);
    expect(aAgain.notice).toBe("ask-locked-after-wrong-answers");
    expect(aAgain.quickUnlockOffered).toBe(false);
    expect(aAgain.unlockWithPassword(MASTER)).toBe(true);
    aAgain.lock();
    expect(aAgain.notice).toBeNull();
  });

  it("the lock after five wrong answers locks every open tab of that account, and no other", async () => {
    const device = new FakeAskDevice();
    const a1 = tab(device, "acc-a");
    const a2 = tab(device, "acc-a");
    const b1 = tab(device, "acc-b");
    const waitingInA2 = a2.requestSecret("item-1", "password", "copy");
    let heard = 0;
    a2.subscribe(() => heard++);
    await expect(lockByWrongAnswers(a1)).resolves.toBeNull();
    expect(a1.locked).toBe(true);
    expect(a2.locked).toBe(true);
    expect(a2.notice).toBe("ask-locked-after-wrong-answers");
    expect(heard).toBeGreaterThan(0);
    await expect(waitingInA2).resolves.toBeNull();
    expect(b1.locked).toBe(false);
    await expect(a2.requestSecret("item-1", "password", "show")).resolves.toBeNull();
  });

  it("turning the setting on while it is on leaves a waiting ask alone", async () => {
    const gate = tab(new FakeAskDevice(), "acc-a");
    const p = gate.requestSecret("item-1", "password", "show");
    await gate.setAskAgain(true);
    expect(gate.ask).toEqual({ use: "show", itemId: "item-1", wrongTries: 0, waitUntil: null });
    await expect(gate.answerAsk(MASTER)).resolves.toBe("ok");
    await expect(p).resolves.toBe(STORED);
  });

  it("turning the setting on takes away the ask to turn it off", async () => {
    const gate = tab(new FakeAskDevice(), "acc-a");
    const off = gate.setAskAgain(false);
    expect(gate.ask?.use).toBe("setting-off");
    await gate.setAskAgain(true);
    await off;
    expect(gate.ask).toBeNull();
    expect(gate.askAgainOn).toBe(true);
  });
});
