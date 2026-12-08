import type { AskField, AskNotice, AskReq, AskRes, AskState, AskStateAnswer, AskUse, QuickUnlockKind } from "./askagain.ts";
import { quickUnlockAllowedAfterAsk } from "./askagain.ts";

/**
 * A working stand-in for the extension worker's ask before a secret is shown or copied in the popup, for the popup and
 * its tests while the worker's own gate is not wired. It follows the gate's rule: a yes opens a grace of 30 seconds in
 * the worker's memory, counted from the yes and not extended by uses; wrong answers are counted per account in this
 * browser and survive a restart of the worker; the fifth locks the vault, after which the account's next unlock is by
 * master password only (the extension's PIN and biometric unlock are refused) until a correct master-password unlock;
 * a lock or a cancel drops what waited for good. Every change raises the version the popup polls.
 */

/** The grace a yes opens, in milliseconds. */
export const ASK_GRACE_MS = 30_000;

/** The wrong answer that locks the vault. */
export const ASK_LOCK_AFTER = 5;

/** What the browser keeps for the ask over restarts of the worker: share one between the workers of a test. */
export class FakeAskBrowser {
  /** Wrong master-password answers to an ask, per account. */
  readonly wrongTries = new Map<string, number>();
  /** The accounts the ask locked: master password only until a correct master-password unlock. */
  readonly passwordOnly = new Set<string>();
  /** The lock screen's notice, per account the ask locked. */
  readonly notices = new Map<string, AskNotice>();
  /** The setting, kept in this browser only. */
  askAgainOn = true;
}

export interface FakeAskWorkerOptions {
  browser: FakeAskBrowser;
  /** The account of the worker's session. */
  account: string;
  /** The stand-in master password the answers are checked against. */
  master: string;
  /** The clock the grace runs on (milliseconds). */
  now: () => number;
  /** The value of a field of an item, or null when the item or the field is gone. */
  reveal: (itemId: string, field: AskField) => string | null;
  /** The worker starts with the vault locked. */
  locked?: boolean;
}

type Waiting = { use: AskUse | "setting-off"; itemId: string | null; yes: () => void; no: () => void };

/** Equal characters, looking at every character of the longer text whatever the first difference. */
function sameText(typed: string, expected: string): boolean {
  let diff = typed.length ^ expected.length;
  const n = Math.max(typed.length, expected.length);
  for (let i = 0; i < n; i++) diff |= (i < typed.length ? typed.charCodeAt(i) : 0) ^ (i < expected.length ? expected.charCodeAt(i) : 0);
  return diff === 0;
}

/** One worker over a [FakeAskBrowser]; a restart of the worker is a new one over the same browser. */
export class FakeAskWorker {
  private waiting: Waiting | null = null;
  private graceUntil: number | null = null;
  private lockedNow: boolean;
  private version = 0;
  private readonly o: FakeAskWorkerOptions;

  constructor(o: FakeAskWorkerOptions) {
    this.o = o;
    this.lockedNow = o.locked ?? false;
  }

  /** The vault is locked. */
  get locked(): boolean {
    return this.lockedNow;
  }

  private changed(): void {
    this.version++;
  }

  private graceOpen(): boolean {
    return this.graceUntil !== null && this.o.now() < this.graceUntil;
  }

  /** The ask ends without a yes: what waited on it hears so. */
  private drop(): void {
    const w = this.waiting;
    this.waiting = null;
    w?.no();
    this.changed();
  }

  private askFor(use: Waiting["use"], itemId: string | null, yes: () => void, no: () => void): void {
    if (this.waiting !== null) this.drop();
    this.waiting = { use, itemId, yes, no };
    this.changed();
  }

  private askNow(): AskState {
    const w = this.waiting;
    if (w === null || this.lockedNow) return null;
    return { use: w.use, itemId: w.itemId, wrongTries: this.o.browser.wrongTries.get(this.o.account) ?? 0, waitUntil: null };
  }

  /** The askState answer in full. */
  state(): Promise<AskStateAnswer> {
    const b = this.o.browser;
    return Promise.resolve({
      ask: this.askNow(),
      askAgainOn: b.askAgainOn,
      notice: this.lockedNow ? (b.notices.get(this.o.account) ?? null) : null,
      version: this.version,
      masterPasswordOnly: b.passwordOnly.has(this.o.account),
    });
  }

  /** The worker's answer to one of the popup's messages. */
  answer<T extends AskReq>(msg: T): Promise<AskRes<T["type"]>> {
    return this.route(msg) as Promise<AskRes<T["type"]>>;
  }

  private route(msg: AskReq): Promise<AskRes<AskReq["type"]>> {
    switch (msg.type) {
      case "askState":
        return this.state();
      case "requestSecret":
        return this.requestSecret(msg.itemId, msg.field, msg.use);
      case "answerAsk":
        return Promise.resolve({ answer: this.answerAsk(msg.password) });
      case "cancelAsk":
        if (this.waiting !== null) this.drop();
        return Promise.resolve({ ok: true });
      case "setAskAgain":
        return this.setAskAgain(msg.on);
    }
  }

  private requestSecret(itemId: string, field: AskField, use: AskUse): Promise<{ value: string | null }> {
    if (this.lockedNow) return Promise.resolve({ value: null });
    if (!this.o.browser.askAgainOn || this.graceOpen()) return Promise.resolve({ value: this.o.reveal(itemId, field) });
    return new Promise((resolve) => {
      this.askFor(
        use,
        itemId,
        () => resolve({ value: this.o.reveal(itemId, field) }),
        () => resolve({ value: null }),
      );
    });
  }

  private answerAsk(password: string): "ok" | "wrong" {
    const w = this.waiting;
    if (w === null || this.lockedNow) return "wrong";
    if (sameText(password, this.o.master)) {
      this.waiting = null;
      this.graceUntil = this.o.now() + ASK_GRACE_MS;
      w.yes();
      this.changed();
      return "ok";
    }
    const b = this.o.browser;
    const tries = (b.wrongTries.get(this.o.account) ?? 0) + 1;
    b.wrongTries.set(this.o.account, tries);
    if (tries >= ASK_LOCK_AFTER) {
      b.notices.set(this.o.account, "ask-locked-after-wrong-answers");
      b.passwordOnly.add(this.o.account);
      this.lock();
    }
    this.changed();
    return "wrong";
  }

  private setAskAgain(on: boolean): Promise<{ ok: boolean }> {
    if (this.lockedNow) return Promise.resolve({ ok: false });
    const b = this.o.browser;
    if (on) {
      // Only the ask to turn the setting off goes; a show or copy that waits keeps its ask.
      if (this.waiting?.use === "setting-off") this.drop();
      this.graceUntil = null;
      b.askAgainOn = true;
      this.changed();
      return Promise.resolve({ ok: true });
    }
    if (!b.askAgainOn) return Promise.resolve({ ok: true });
    return new Promise((resolve) => {
      this.askFor(
        "setting-off",
        null,
        () => {
          b.askAgainOn = false;
          resolve({ ok: true });
        },
        () => resolve({ ok: false }),
      );
    });
  }

  /** A lock: the ask and what waited on it go for good, and the grace ends. */
  lock(): void {
    if (this.waiting !== null) this.drop();
    this.graceUntil = null;
    this.lockedNow = true;
    this.changed();
  }

  /** An unlock with the master password; only a correct one clears the count, the notice and master-password-only. */
  unlockWithPassword(password: string): boolean {
    if (!this.lockedNow || !sameText(password, this.o.master)) return false;
    const b = this.o.browser;
    b.wrongTries.delete(this.o.account);
    b.passwordOnly.delete(this.o.account);
    b.notices.delete(this.o.account);
    this.lockedNow = false;
    this.changed();
    return true;
  }

  /** The extension's PIN or biometric unlock: refused while master password only; it never clears the count. */
  quickUnlock(kind: QuickUnlockKind): boolean {
    if (!this.lockedNow || !quickUnlockAllowedAfterAsk(this.o.browser.passwordOnly.has(this.o.account), kind)) return false;
    this.lockedNow = false;
    this.changed();
    return true;
  }
}
