import { RESTORED_ASK_OPERATOR, RESTORED_KEEP_SAVES, RESTORED_STOPPED } from "./copy";

/**
 * What a browser whose copy stopped after a jump of the server's counter says (vault/restorestop.ts; decided on
 * 24 November 2026): why it stopped, how to keep what only this device may hold, and whom to ask when nobody spoke of a
 * restore. One block, in the fork warning's form, above the vault and on the unlock card.
 */
export function RestoredStopLines() {
  return (
    <div className="msg err" style={{ display: "block" }} role="alert">
      <p>{RESTORED_STOPPED}</p>
      <p>{RESTORED_KEEP_SAVES}</p>
      <p>{RESTORED_ASK_OPERATOR}</p>
    </div>
  );
}
