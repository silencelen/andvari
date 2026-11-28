import { useCallback, useEffect, useRef, useState } from "react";
import { listRecoveryRequests, type SettingsSession, vetoRecoveryRequest } from "../vault/settingsflow";
import { RECOVERY_ALERT, RECOVERY_ALERT_CANCEL, RECOVERY_ALERT_STOPPED, RECOVERY_REQUEST_WAS_ME } from "./copy";
import { type Alert, alertOf, keepMine, NOTHING_READ, readMine, readsAfterSync, takeCancel, takeList, unreadableLineOf, wasMe } from "./recoveryalert";

/**
 * The alert of a request for the operator's help made for this account (design §9.3 step 2: "Someone asked the operator
 * to reset your account. If this wasn't you, cancel it."), above every view of the vault and first of its prompts, as
 * the shared code puts it first. It reads the account's list once at the vault's opening, again after a completed sync
 * whose count of requests ([syncs], [counted]) differs from what the last read stands for, and after each Cancel; no
 * timer. A copy stopped after a jump of the server's counter ([stopped]) runs no sync, so it reads only at the opening
 * and after a Cancel, and still sends both (decided on 26 November 2026). Nothing is read without [settings], or where
 * [mayAsk] says no (a copy of a session the server ended, which holds no pair; a forked pin).
 *
 * Each request shows its details, its flags and Cancel, and then "This was me", which takes the alert away for those
 * requests in this browser only: nothing is sent for it.
 */
export function RecoveryAlert({ settings, userId, stopped, mayAsk, syncs, counted }: {
  settings?: SettingsSession;
  userId: string;
  stopped: boolean;
  mayAsk: () => boolean;
  /** How many syncs of this vault completed: each one is a moment to compare the count. */
  syncs: number;
  /** The count of requests the last completed sync was served with (-1: none yet). */
  counted: () => number;
}) {
  const [reading, setReading] = useState(NOTHING_READ);
  const readingRef = useRef(reading);
  readingRef.current = reading;
  // "This was me" is kept by server and account, as the shared code keeps it. Without [settings] nothing is read, so
  // nothing is shown to mark.
  const [mine, setMine] = useState<ReadonlySet<string>>(() => (settings === undefined ? new Set() : readMine(userId, settings.origin)));
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  const reads = useRef(false);
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  // The Cancels begun on this page, and whether one runs: a read that a Cancel overtook is dropped (see read).
  const cancelsBegun = useRef(0);
  const cancelling = useRef(false);

  const read = useCallback(async () => {
    // No read starts while a Cancel runs: the Cancel reads the list itself when its veto is answered.
    if (settings === undefined || !mayAsk() || reads.current || cancelling.current) return;
    reads.current = true;
    const begun = cancelsBegun.current;
    try {
      const answer = await listRecoveryRequests(settings);
      // A Cancel begun while this read was on its way: the Cancel's own read of the list stands for the state after it,
      // and this answer, which may predate the veto, would put back a request the Cancel removed.
      if (alive.current && cancelsBegun.current === begun) setReading((r) => takeList(r, answer, counted()));
    } finally {
      reads.current = false;
    }
  }, [settings, mayAsk, counted]);

  // Once at the vault's opening.
  useEffect(() => {
    void read();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // After a completed sync whose count differs from what the last read stands for. A stopped copy runs none.
  const seenSyncs = useRef(syncs);
  useEffect(() => {
    if (syncs === seenSyncs.current) return;
    seenSyncs.current = syncs;
    if (!stopped && readsAfterSync(readingRef.current, counted())) void read();
  }, [syncs, stopped, counted, read]);

  const cancel = async (requestId: string) => {
    if (settings === undefined || busy || !mayAsk()) return;
    cancelsBegun.current += 1;
    cancelling.current = true;
    setBusy(true);
    setFailure(null);
    try {
      const outcome = await vetoRecoveryRequest(settings, requestId, Date.now());
      // A session the server ended: App's own road ends it (its transport's 401); nothing more is sent here.
      const answer = outcome.kind === "session_ended" ? null : await listRecoveryRequests(settings);
      if (!alive.current) return;
      const t = takeCancel(readingRef.current, requestId, outcome, answer, counted());
      setReading(t.reading);
      setFailure(t.failure);
    } finally {
      cancelling.current = false;
      if (alive.current) setBusy(false);
    }
  };

  const alert: Alert | null = alertOf(reading, mine, Date.now());
  if (alert === null) return null;
  return (
    <div className="wrap" style={{ paddingBottom: 0 }}>
      <div className="msg err" role="alert" style={{ display: "block" }} data-testid="recovery-alert">
        <p>{RECOVERY_ALERT}</p>
        {stopped && <p>{RECOVERY_ALERT_STOPPED}</p>}
        {alert.unreadable !== null && <p>{unreadableLineOf(alert.unreadable)}</p>}
        {alert.rows.map((row) => (
          <div key={row.requestId} data-testid="recovery-alert-row">
            <p className="muted">{row.details}</p>
            {row.flags.map((f) => (
              <p key={f}>{f}</p>
            ))}
            <button type="button" className="ghost" disabled={busy} onClick={() => void cancel(row.requestId)}>{RECOVERY_ALERT_CANCEL}</button>
          </div>
        ))}
        {alert.rows.length > 0 && (
          <button
            type="button"
            className="link"
            disabled={busy}
            onClick={() => {
              const w = wasMe(reading, alert);
              if (settings !== undefined) setMine(keepMine(userId, settings.origin, w.mine));
              setReading(w.reading);
              setFailure(null);
            }}
          >
            {RECOVERY_REQUEST_WAS_ME}
          </button>
        )}
        {failure !== null && <p role="status">{failure}</p>}
      </div>
    </div>
  );
}
