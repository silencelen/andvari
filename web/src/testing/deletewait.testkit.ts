/**
 * How long a test lets an offline copy's deletion wait before the wipe settles it as blocked: in effect for ever, so the
 * deletion ends only when the browser answers it, gone or failed. A short wait races that answer on a loaded machine:
 * a deletion that would have finished settles as blocked instead, and the notice the test reads comes back empty. A
 * test that holds the copy's database open on purpose, to see a blocked deletion, keeps a finite wait of its own.
 * 2 ** 31 - 1 ms is the longest delay a timer takes.
 */
export const UNTIL_ANSWERED = 2 ** 31 - 1;
