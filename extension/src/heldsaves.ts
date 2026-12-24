// Saves pressed while andvari was locked, counted until each one is settled.
//
// A press while locked is a promise: the next unlock lands that login. Many things can take the login away first (its
// bound, a closed tab, a newer login caught in the same tab, another account's unlock, a stopped worker, a closed
// browser), and not all of them run any code of ours. So no road that drops a login is asked to say so. The press itself
// is counted, at rest, and the count goes down only when that Save is settled: it landed, the vault already held it, the
// person said Not now, the person locked or signed out after the popup had shown how many logins that deletes, or the
// person was told and dismissed the line. What is counted and no longer held was lost.
//
// One record per account in the worker's trusted store: a number, and a random mark of the line now standing. Nothing of
// any login. No browser API here: background.ts wires it.
import { removeByPrefix, type KvArea } from "./trustedkv.ts";

/** The record at rest. [tell] is the mark of the line now standing: a Dismiss takes its number off once, with that mark. */
export interface HeldSaves {
  readonly count: number;
  readonly tell: string;
}

/** The record's name for one account, before the server's namespace. */
export const heldSavesRecord = (userId: string): string => `answeredSaves:${userId}`;

/** The record a stored value holds; null for none, and for anything this module did not write. */
export function readHeldSaves(v: unknown): HeldSaves | null {
  if (v === null || typeof v !== "object") return null;
  const { count, tell } = v as { count?: unknown; tell?: unknown };
  return typeof count === "number" && Number.isSafeInteger(count) && count > 0 && typeof tell === "string" && tell !== "" ? { count, tell } : null;
}

export interface HeldSavesStore {
  /** One more Save answered while locked. False where it could not be kept: that press is then not kept either. */
  add(name: string): Promise<boolean>;
  /** One of them is settled. Where the write fails the count stays: a line too many later, never one too few. */
  settle(name: string): Promise<void>;
  /** The person dismissed the line [tell], which said [count]: that many less, and the next line has a mark of its own.
   *  A line that no longer stands (dismissed already, in another popup or twice) takes nothing off. */
  dismiss(name: string, count: number, tell: string): Promise<void>;
  /** The record; null where there is none, or where the store does not answer. */
  read(name: string): Promise<HeldSaves | null>;
  /** The account or the server is forgotten: every record whose name starts with [prefix] goes, once what was being written
   *  there is written. A removal beside this queue can fall between a read and its write, which then puts the record back. */
  forget(prefix: string): Promise<void>;
}

export function heldSavesStore(area: KvArea, newTell: () => string): HeldSavesStore {
  // One read and its write at a time: of two presses at once, neither writes over the other's count.
  let turn: Promise<unknown> = Promise.resolve();
  const next = <T>(work: () => Promise<T>): Promise<T> => {
    const run = turn.then(work);
    turn = run.catch(() => undefined);
    return run;
  };
  const get = async (name: string): Promise<HeldSaves | null> => readHeldSaves((await area.get(name))[name]);
  const put = (name: string, count: number, tell: string): Promise<void> => (count > 0 ? area.set({ [name]: { count, tell } }) : area.remove(name));
  return {
    add: (name) =>
      next(async () => {
        const rec = await get(name);
        await put(name, (rec?.count ?? 0) + 1, rec?.tell ?? newTell());
        return true;
      }).catch(() => false),
    settle: (name) =>
      next(async () => {
        const rec = await get(name);
        if (rec !== null) await put(name, rec.count - 1, rec.tell);
      }).catch(() => undefined),
    dismiss: (name, count, tell) =>
      next(async () => {
        const rec = await get(name);
        if (rec !== null && rec.tell === tell && Number.isSafeInteger(count) && count > 0 && count <= rec.count) await put(name, rec.count - count, newTell());
      }).catch(() => undefined),
    read: (name) => next(() => get(name)).catch(() => null),
    forget: (prefix) => next(async () => void (await removeByPrefix(area, prefix))),
  };
}
