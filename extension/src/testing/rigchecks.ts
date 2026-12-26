// The node test rigs' one shared check that no fault they record goes unnoticed. Each rig (the worker harness, the
// popup kit, the passkey rig) adds its check here: a take function that returns what the rig recorded since the last
// take and the test did not declare, as text, and starts the record again. One afterEach, and one after for what lands
// after a file's last test, run every rig's settle step first, then every take, and throw once with all that was
// found. So every rig's record is read and cleared in the test it belongs to, even when another rig found something
// in that test: no fault is ever charged to the next test. A check that throws is reported too, and the rest still run.
// A rig's cleanup for the end of a file (closing what would keep node from ending) runs in that same after hook, after
// the takes and before the throw, each step guarded, so a finding never skips it.
// A known limit: a test file's own afterEach or after, registered after these hooks, is skipped whenever these hooks
// throw, since the runner stops a chain of hooks at its first throw.
import { after, afterEach } from "node:test";

/** The JavaScript error classes a test may declare (an error code the product means is not one of them). */
export const JS_ERROR_CLASSES = ["TypeError", "ReferenceError", "RangeError", "SyntaxError", "URIError", "EvalError"];

/** A rig's check: [headline] heads its findings; [settle] lets pending work land before any take runs. */
export type RigCheck = { headline: string; settle?: () => Promise<void> | void; take: () => string[] };
const checks: RigCheck[] = [];

/** Adds a rig's check to the shared afterEach and after (a rig calls it once, when its module loads). */
export function addRigCheck(check: RigCheck): void {
  checks.push(check);
}

/** A rig's cleanup for after a file's last test: [headline] heads the finding when its [step] throws. */
type RigCleanup = { headline: string; step: () => Promise<void> | void };
const cleanups: RigCleanup[] = [];

/** Adds a rig's cleanup to the shared after, which runs it after the takes and before it throws (a rig calls it once,
 *  when its module loads). */
export function addRigCleanup(headline: string, step: () => Promise<void> | void): void {
  cleanups.push({ headline, step });
}

/**
 * What was thrown [e], as the rigs' records show it: "name: message" for an Error, else the value as text. It never
 * throws: a value that cannot be shown as text (an object with no prototype, a getter that throws, a revoked proxy) is
 * described as such, so a record keeps the throw and the caller can still throw the original value on.
 */
export function errorText(e: unknown): string {
  try {
    return e instanceof Error ? `${String(e.name)}: ${String(e.message)}` : String(e);
  } catch {
    try {
      return `a thrown value that cannot be shown as text (${Object.prototype.toString.call(e)})`;
    } catch {
      return "a thrown value that cannot be shown as text";
    }
  }
}
const asText = errorText;

/** Runs every settle step, then every take; returns each rig's findings under its headline (empty when none). */
export async function gatherRigFindings(): Promise<string[]> {
  const groups = new Map<string, string[]>();
  const add = (headline: string, lines: string[]) => {
    if (lines.length > 0) groups.set(headline, [...(groups.get(headline) ?? []), ...lines]);
  };
  for (const c of checks) {
    try {
      await c.settle?.();
    } catch (e) {
      add(c.headline, [`its settle step threw: ${asText(e)}`]);
    }
  }
  for (const c of checks) {
    try {
      // Each line is made text here, so the join below never throws on what a take returns.
      add(c.headline, Array.from(c.take(), (line: unknown) => (typeof line === "string" ? line : asText(line))));
    } catch (e) {
      add(c.headline, [`its check threw: ${asText(e)}`]);
    }
  }
  return [...groups].map(([headline, lines]) => `${headline}:\n${lines.join("\n")}`);
}

/** Runs every rig's cleanup, each guarded; returns a finding for each one that threw. */
async function runRigCleanups(): Promise<string[]> {
  const found: string[] = [];
  for (const c of cleanups) {
    try {
      await c.step();
    } catch (e) {
      found.push(`${c.headline}:\nits cleanup threw: ${asText(e)}`);
    }
  }
  return found;
}

async function failOnRigFindings(): Promise<void> {
  const found = await gatherRigFindings();
  if (found.length > 0) throw new Error(found.join("\n"));
}

async function failOnRigFindingsThenClean(): Promise<void> {
  const found: string[] = [];
  try {
    found.push(...(await gatherRigFindings()));
  } catch (e) {
    found.push(`the rigs' checks threw: ${asText(e)}`);
  }
  found.push(...(await runRigCleanups()));
  if (found.length > 0) throw new Error(found.join("\n"));
}
afterEach(failOnRigFindings);
after(failOnRigFindingsThenClean);
