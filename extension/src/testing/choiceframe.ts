// A provider frame's card-form reports as content.ts makes them, on a clock a test moves by hand
// (choicereport.test.ts, choicereport.harness.test.ts).
import { ChoiceReport } from "../choicereport.ts";

export async function settle(): Promise<void> {
  for (let i = 0; i < 20; i++) await Promise.resolve();
}

/** A clock the test moves by hand, and the timers it runs. */
export class Clock {
  t = 0;
  private due: { at: number; fn: () => void; id: number }[] = [];
  private nextId = 1;
  now = (): number => this.t;
  later = (fn: () => void, ms: number): number => {
    const id = this.nextId++;
    this.due.push({ at: this.t + ms, fn, id });
    return id;
  };
  cancel = (h: unknown): void => {
    this.due = this.due.filter((d) => d.id !== h);
  };
  pending(): number {
    return this.due.length;
  }
  /** Moves the clock on by [ms], running every timer that falls due on the way, in order (at most 1000). */
  async pass(ms: number): Promise<void> {
    const end = this.t + ms;
    await settle();
    for (let i = 0; i < 1000; i++) {
      this.due.sort((a, b) => a.at - b.at);
      const d = this.due[0];
      if (d === undefined || d.at > end) break;
      this.due.shift();
      this.t = Math.max(this.t, d.at); // a timer that fell due while the clock was moved on runs late
      d.fn();
      await settle();
    }
    this.t = end;
  }
}

export type Answer = { ok: boolean } | undefined;
export type Report = { type: "cardFormInfo"; forms: string[][]; anchor: number | null; choseNow: boolean; ancestors: string[] | null };

/**
 * One provider frame's reports as content.ts makes them: a report carries the choice as new while [ChoiceReport] says
 * so, and the worker's answer to that report goes back to it. [link] is the message to the worker (a rejection is a
 * failed send, as safeSend turns it into nothing).
 */
export class Frame {
  seq = 0;
  at = 0;
  anchor: number | null = null;
  sent: { choseNow: boolean; at: number }[] = [];
  readonly report: ChoiceReport;
  readonly clock: Clock;
  link: (r: Report) => Promise<Answer>;
  readonly forms: string[][];
  readonly ancestors: string[] | null;
  constructor(clock: Clock, link: (r: Report) => Promise<Answer>, forms: string[][] = [["cardnumber"]], ancestors: string[] | null = null) {
    this.clock = clock;
    this.link = link;
    this.forms = forms;
    this.ancestors = ancestors;
    this.report = new ChoiceReport({ now: clock.now, later: clock.later, resend: () => this.send() });
  }
  /** The person chose this frame's field. */
  choose(): void {
    this.seq++;
    this.at = this.clock.now();
    this.anchor = 0;
    this.send();
  }
  /** The worker's dropCardChoice, as content.ts takes it (setCardFocus(null)): a frame with no choice does nothing,
   *  a frame with one lets it go and reports that. */
  drops = 0;
  drop(): void {
    this.drops++;
    if (this.anchor === null) return;
    this.anchor = null;
    this.send();
  }
  /** A report of this frame (a choice, a rescan, a page change). */
  send(): void {
    const choseNow = this.anchor !== null && this.report.carry(this.seq, this.at);
    const seq = this.seq;
    this.sent.push({ choseNow, at: this.clock.now() });
    const answer = Promise.resolve()
      .then(() => this.link({ type: "cardFormInfo", forms: this.forms, anchor: this.anchor, choseNow, ancestors: this.ancestors }))
      .catch(() => undefined);
    if (choseNow) void answer.then((r) => this.report.answered(seq, r));
  }
}
