import type { AskAnswer, AskGate, AskNotice, AskState, SecretField, SecretUse } from "./store";

/**
 * A working stand-in for the web vault's ask before a secret is shown or copied, for the screens and their tests while
 * the store's own gate is not wired. It follows the gate's rule: a yes opens a grace of 30 seconds for this tab only,
 * counted from the yes and not extended by uses; wrong answers are counted per account in the browser and survive a
 * new tab, a reload and a restart; the fifth locks the vault in every open tab of that account (as a BroadcastChannel
 * between the tabs would carry it), after which the next unlock is by master password only;
 * a lock or a cancel drops what waited for good. No wait between answers is set (its numbers are not decided).
 */

/** The grace a yes opens, in milliseconds. */
export const ASK_GRACE_MS = 30_000;

/** The wrong answer that locks the vault. */
export const ASK_LOCK_AFTER = 5;

/** What the browser keeps for the ask over tabs, reloads and restarts: share one between the tabs of a test. */
export class FakeAskDevice {
  /** Wrong master-password answers to an ask, per account. */
  readonly wrongTries = new Map<string, number>();
  /** The accounts the ask locked: no quick unlock until a correct master-password unlock. */
  readonly passwordOnly = new Set<string>();
  /**
   * Why the vault was locked by the ask, per account: shown on that account's lock screen (never another account's)
   * until its correct master-password unlock.
   */
  readonly notices = new Map<string, AskNotice>();
  /** The setting, kept in this browser only. */
  askAgainOn = true;

  /** The tabs listening for the ask's lock, as a BroadcastChannel between the tabs of one browser would carry it. */
  private readonly lockListeners = new Set<(account: string) => void>();

  /** Hears every lock the ask sets off in any tab of this browser, with its account; returns the unsubscribe. */
  onAskLock(listener: (account: string) => void): () => void {
    this.lockListeners.add(listener);
    return () => {
      this.lockListeners.delete(listener);
    };
  }

  /** The ask locked [account] in one tab: every tab of this browser hears it, the one that locked included. */
  signalAskLock(account: string): void {
    for (const l of [...this.lockListeners]) l(account);
  }
}

export interface FakeAskOptions {
  device: FakeAskDevice;
  /** The account of this tab. */
  account: string;
  /** The stand-in master password the answers are checked against. */
  master: string;
  /** The clock the grace runs on (milliseconds). */
  now: () => number;
  /** The value of a field of an item, or null when the item or the field is gone. */
  reveal: (itemId: string, field: SecretField) => string | null;
  /** The tab starts with the vault locked (a reload or a restart). */
  locked?: boolean;
}

type Waiting = { use: SecretUse | "setting-off"; itemId: string | null; yes: () => void; no: () => void };

/** Equal characters, looking at every character of the longer text whatever the first difference. */
function sameText(typed: string, expected: string): boolean {
  let diff = typed.length ^ expected.length;
  const n = Math.max(typed.length, expected.length);
  for (let i = 0; i < n; i++) diff |= (i < typed.length ? typed.charCodeAt(i) : 0) ^ (i < expected.length ? expected.charCodeAt(i) : 0);
  return diff === 0;
}

/** One tab's gate over a [FakeAskDevice]; a new tab or a reload is a new gate over the same device. */
export class FakeAskGate implements AskGate {
  private readonly listeners = new Set<() => void>();

  /** Calls `listener` after every change the fake makes; returns the unsubscribe. */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  /** Tells every listener that something changed. */
  protected changed(): void {
    for (const l of [...this.listeners]) l();
  }

  private waiting: Waiting | null = null;
  private graceUntil: number | null = null;
  private lockedNow: boolean;

  constructor(private readonly o: FakeAskOptions) {
    this.lockedNow = o.locked ?? false;
    // The lock after five wrong answers holds for the account in the whole browser: every open tab of it locks.
    o.device.onAskLock((account) => {
      if (account === o.account && !this.lockedNow) this.lock();
    });
  }

  get ask(): AskState {
    const w = this.waiting;
    if (w === null || this.lockedNow) return null;
    return { use: w.use, itemId: w.itemId, wrongTries: this.o.device.wrongTries.get(this.o.account) ?? 0, waitUntil: null };
  }

  get askAgainOn(): boolean {
    return this.o.device.askAgainOn;
  }

  /** The vault of this tab is locked. */
  get locked(): boolean {
    return this.lockedNow;
  }

  /** The lock screen's notice, while locked. */
  get notice(): AskNotice | null {
    return this.lockedNow ? (this.o.device.notices.get(this.o.account) ?? null) : null;
  }

  /** Quick unlock may be offered on the lock screen. */
  get quickUnlockOffered(): boolean {
    return !this.o.device.passwordOnly.has(this.o.account);
  }

  private graceOpen(): boolean {
    return this.graceUntil !== null && this.o.now() < this.graceUntil;
  }

  /** The ask ends without a yes: what waited on it hears so. */
  private drop(signal = true): void {
    const w = this.waiting;
    this.waiting = null;
    w?.no();
    if (signal) this.changed();
  }

  private askFor(use: Waiting["use"], itemId: string | null, yes: () => void, no: () => void): void {
    this.drop(false);
    this.waiting = { use, itemId, yes, no };
    this.changed();
  }

  requestSecret(itemId: string, field: SecretField, use: SecretUse): Promise<string | null> {
    if (this.lockedNow) return Promise.resolve(null);
    if (!this.o.device.askAgainOn || this.graceOpen()) return Promise.resolve(this.o.reveal(itemId, field));
    return new Promise((resolve) => {
      this.askFor(
        use,
        itemId,
        () => resolve(this.o.reveal(itemId, field)),
        () => resolve(null),
      );
    });
  }

  answerAsk(password: string): Promise<AskAnswer> {
    const w = this.waiting;
    if (w === null || this.lockedNow) return Promise.resolve("wrong");
    if (sameText(password, this.o.master)) {
      this.waiting = null;
      this.graceUntil = this.o.now() + ASK_GRACE_MS;
      w.yes();
      this.changed();
      return Promise.resolve("ok");
    }
    const d = this.o.device;
    const tries = (d.wrongTries.get(this.o.account) ?? 0) + 1;
    d.wrongTries.set(this.o.account, tries);
    if (tries >= ASK_LOCK_AFTER) {
      d.notices.set(this.o.account, "ask-locked-after-wrong-answers");
      d.passwordOnly.add(this.o.account);
      d.signalAskLock(this.o.account);
    }
    this.changed();
    return Promise.resolve("wrong");
  }

  cancelAsk(): void {
    this.drop();
  }

  setAskAgain(on: boolean): Promise<void> {
    if (this.lockedNow) return Promise.resolve();
    if (on) {
      // Only the ask to turn the setting off goes; a show or copy that waits keeps its ask.
      if (this.waiting?.use === "setting-off") this.drop();
      this.graceUntil = null;
      this.o.device.askAgainOn = true;
      this.changed();
      return Promise.resolve();
    }
    if (!this.o.device.askAgainOn) return Promise.resolve();
    return new Promise((resolve) => {
      this.askFor(
        "setting-off",
        null,
        () => {
          this.o.device.askAgainOn = false;
          this.changed();
          resolve();
        },
        () => resolve(),
      );
    });
  }

  /** A lock: the ask and what waited on it go for good, and the grace ends. */
  lock(): void {
    this.drop(false);
    this.graceUntil = null;
    this.lockedNow = true;
    this.changed();
  }

  /** An unlock with the master password; only a correct one clears the count, the notice and the password-only rule. */
  unlockWithPassword(password: string): boolean {
    if (!this.lockedNow || !sameText(password, this.o.master)) return false;
    const d = this.o.device;
    d.wrongTries.delete(this.o.account);
    d.passwordOnly.delete(this.o.account);
    d.notices.delete(this.o.account);
    this.lockedNow = false;
    this.changed();
    return true;
  }

  /** A quick unlock: refused after the ask's lock; it never clears the count. */
  quickUnlock(): boolean {
    if (!this.lockedNow || !this.quickUnlockOffered) return false;
    this.lockedNow = false;
    this.changed();
    return true;
  }
}
