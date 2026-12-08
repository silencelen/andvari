/**
 * The ask before a secret is shown or copied from the popup: the messages the popup will send the service worker,
 * declared ahead of the screens. NOT WIRED YET: these types are not in `Req`, the worker's dispatch does not route
 * them, and the stub handlers below change nothing. Fills from a page are not asked.
 *
 * The rule they will carry: a yes opens a grace of 30 seconds counted from the yes, held in the worker's memory only,
 * and uses inside it do not extend it. A lock, a sign-out or turning the setting on ends it. Wrong answers are counted
 * per account in this browser and survive a restart of the worker. The setting is kept in this browser only, reads on
 * when missing or unreadable, is never synced, and turning it off is asked first.
 *
 * TODO, when wired (the sender rule): an answer, a cancel or a change of the setting is accepted only from one of
 * this extension's own pages (the popup or the options page), judged by `sender.origin` being this extension's own
 * origin and the sender being an extension page. `sender.id` alone is NOT enough: a content script carries the
 * extension's own id too. A message from a content-script sender is refused, and a test sends one to prove it.
 *
 * Chrome-free, so it is node-importable and tested directly.
 */

/** What an ask is for: showing or copying a secret in the popup. */
export type AskUse = "show" | "copy";

/** The secret fields of an item that are opened only through the ask (as the shared code's own list). */
export type AskField = "password" | "notes" | "totp" | "cardNumber" | "cardCode";

/**
 * The ask on show in the popup, or before the setting is turned off ("setting-off", with `itemId` null), or null when
 * none is. `wrongTries` counts the wrong master-password answers of this account in this browser; `waitUntil`, when
 * set, is when the next answer may be given (unix milliseconds).
 */
export type AskState = { use: AskUse | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null } | null;

/** How an answer came out. */
export type AskAnswer = "ok" | "wrong" | "wait";

/** The lock screen's notice after five wrong answers to the ask (words: the approved lock line). */
export type AskNotice = "ask-locked-after-wrong-answers";

/**
 * The askState answer in full, as the wired worker sends it.
 * - `notice`: while locked, "ask-locked-after-wrong-answers" for the account the ask locked, until that account's
 *   correct master-password unlock; null otherwise and for every other account.
 * - `version`: the change signal. The worker raises it at every change of the ask, the setting, the notice or
 *   `masterPasswordOnly`; the popup polls askState while it is open and redraws when the version differs from the one
 *   it drew. Polled, not pushed: a message pushed to a popup that has just closed has nobody to receive it, and the
 *   worker then keeps no list of listeners.
 * - `masterPasswordOnly`: after the lock of five wrong answers, the account's next unlock is by master password only:
 *   the worker refuses its quick unlock (PIN and biometric, see [quickUnlockAllowedAfterAsk]) and the popup does not
 *   offer it, over a restart of the worker too, until a correct master-password unlock.
 */
export type AskStateAnswer = { ask: AskState; askAgainOn: boolean; notice: AskNotice | null; version: number; masterPasswordOnly: boolean };

/** The extension's own quick unlock: the PIN and the biometric unlock. */
export type QuickUnlockKind = "pin" | "biometric";

/**
 * The rule the worker's quick unlock will call before it unlocks (the PIN's and the biometric's, once wired): while the
 * account is master password only after the ask's lock, neither kind is allowed. Not wired yet: no quick unlock calls
 * it today.
 */
export function quickUnlockAllowedAfterAsk(masterPasswordOnly: boolean, _kind: QuickUnlockKind): boolean {
  return !masterPasswordOnly;
}

/** The popup's messages for the ask (popup and options only, once wired). */
export type AskReq =
  /** Read the ask on show, the setting, the lock notice, the change version and master-password-only ([AskStateAnswer]). */
  | { type: "askState" }
  /**
   * The one road for a value: `field` of the item `itemId` for `use`. Inside the grace (or with the setting off) the
   * worker answers at once with the value; otherwise the ask goes on show and the answer comes after the yes. The
   * value is null after a cancel, a lock (the lock after five wrong answers included), when a later request takes its
   * place, and when the item or the field is gone.
   */
  | { type: "requestSecret"; itemId: string; field: AskField; use: AskUse }
  /** Answer the ask with the master password, checked in the worker; the password is dropped after the check. */
  | { type: "answerAsk"; password: string }
  /** Turn the ask away: it goes and the waiting show or copy is dropped. */
  | { type: "cancelAsk" }
  /** Turn the setting on (at once, ending the grace) or off (asked first). */
  | { type: "setAskAgain"; on: boolean };

/**
 * The worker's answer to each of [AskReq]. The askState answer's `notice`, `version` and `masterPasswordOnly` (see
 * [AskStateAnswer]) are left out only by the stub, which is not wired; the wired worker always sends all three. A popup
 * that finds them missing reads no notice and version 0, and offers quick unlock only as the worker allows it.
 */
export type AskRes<T extends AskReq["type"]> = T extends "askState"
  ? { ask: AskState; askAgainOn: boolean } & Partial<Pick<AskStateAnswer, "notice" | "version" | "masterPasswordOnly">>
  : T extends "requestSecret"
    ? { value: string | null }
    : T extends "answerAsk"
    ? { answer: AskAnswer }
    : T extends "cancelAsk"
      ? { ok: boolean }
      : T extends "setAskAgain"
        ? { ok: boolean }
        : never;

/** The message types of [AskReq], in one list. */
export const ASK_REQ_TYPES: readonly AskReq["type"][] = ["askState", "requestSecret", "answerAsk", "cancelAsk", "setAskAgain"];

/**
 * The popup's side of the one road for a value: it will send [AskReq] `requestSecret` to the worker and resolve with
 * the value, or null. Not wired yet: it sends nothing and resolves null.
 */
export function requestSecret(_itemId: string, _field: AskField, _use: AskUse): Promise<string | null> {
  return Promise.resolve(null);
}

/**
 * The stub handlers. Not wired yet: no ask is ever on show, the setting reads on, a request hands over no value
 * (null), an answer opens nothing ("wrong"),
 * and a cancel or a change of the setting changes nothing.
 */
export function askStubAnswer(msg: AskReq): AskRes<AskReq["type"]> {
  switch (msg.type) {
    case "askState":
      return { ask: null, askAgainOn: true };
    case "requestSecret":
      return { value: null };
    case "answerAsk":
      return { answer: "wrong" };
    case "cancelAsk":
      return { ok: true };
    case "setAskAgain":
      return { ok: false };
  }
}
