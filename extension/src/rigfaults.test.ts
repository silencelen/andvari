// node --test. The test rigs' own checks that no error goes unnoticed, each shown to find a fault a test made up, and
// to find nothing in a clean run:
// - testing/bgharness.ts counts the worker's replies whose error starts with a JavaScript error class (in every rig
//   that drives a worker life), and the registrations that threw while it loaded (its load records);
// - testing/popupkit.ts reads every error a drawn page's kit caught;
// - testing/pkxrig.ts records a throw, or an unhandled rejection, while a content script loads.
// Each check fails a test through the rigs' one shared afterEach and after (testing/rigchecks.ts), which read it
// through its take function. The first tests here read the take functions themselves, so the faults they make leave
// nothing for afterEach. The last ones prove the hooks: they run a made-up test file (testing/rigfixtures) under
// node --test in a child process, and read its exit code and its TAP output.
import { strict as assert } from "node:assert";
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import { expectBootRecords, expectWorkerErrors, settle, signedInWorld, takeUnexpectedWorkerErrors, World } from "./testing/bgharness.ts";
import { drawPopup, lockedStatus, takeUnexpectedPageErrors, type Answer } from "./testing/popupkit.ts";
import { noteLoadRejection, PageFrame, PkxRig, PkxWorld, takeLoadFaults } from "./testing/pkxrig.ts";

type Listener = (msg: unknown, sender: unknown, sendResponse: (r: unknown) => void) => unknown;

// ---- the made-up test files, started first so they run while the tests below do ----
const FIXTURE = fileURLToPath(new URL("./testing/rigfixtures/rigfixture.ts", import.meta.url));
type Run = { code: number | null; out: string; stopped: boolean };
/** Flags that steer a test run but do not start with --test; withoutTestFlags drops these and every flag that does. */
const RUN_ONLY_FLAGS = ["--experimental-test-coverage", "--watch"];
/**
 * [execArgv] without the flags that steer a test run: each one that starts with --test, and those in RUN_ONLY_FLAGS.
 * One written without "=" also loses the next argument when that does not start with "-": node takes a flag's value
 * from the next argument only when it does not start with "-", and a test file's process gets its runner's flags as
 * they were typed, so a value written after a space arrives as an argument of its own.
 */
function withoutTestFlags(execArgv: readonly string[]): string[] {
  const kept: string[] = [];
  for (let i = 0; i < execArgv.length; i++) {
    const a = execArgv[i];
    if (!a.startsWith("--test") && !RUN_ONLY_FLAGS.includes(a)) {
      kept.push(a);
    } else if (!a.includes("=") && i + 1 < execArgv.length && !execArgv[i + 1].startsWith("-")) {
      i++;
    }
  }
  return kept;
}
/** One function per fixture run still going, each of which sends that run's runner SIGTERM. */
const endings = new Set<() => void>();
// A run still going when this file's process exits (as with --test-force-exit) gets SIGTERM then; an exiting process
// cannot follow that up. A run still going when this process is ended by a signal is sent nothing from here: a signal
// to the whole process group (a terminal's Ctrl+C) reaches it too, but one sent to this process alone (as node's runner
// does when it is itself stopped) leaves it to end on its own.
process.on("exit", () => {
  for (const term of endings) term();
});
/** Runs the made-up test file with RIG_FIXTURE=[which] under node --test (TAP) in its own process; never rejects. */
function runFixture(which: string): Promise<Run> {
  return new Promise((resolve) => {
    // NODE_TEST_CONTEXT is how a runner tells its own children to report to it; the fixture's run reports as TAP.
    const env = { ...process.env, RIG_FIXTURE: which, NODE_TEST_CONTEXT: undefined };
    // The child gets this process's node flags, so it loads the fixture as this file was loaded, less the flags that
    // steer a test run (withoutTestFlags): it sets its own reporter, and runs every test of the fixture. NODE_OPTIONS
    // reaches it unchanged, test flags given there included.
    const flags = withoutTestFlags(process.execArgv);
    // The child runs a runner, which runs the fixture in a process of its own. Both stay in this file's process group,
    // so a Ctrl+C or a hang-up reaches them as it reaches this file. A run not closed after 120 s is stopped: its runner
    // gets SIGTERM, on which node's runner sends SIGTERM on to the fixture's process (which nothing there listens for, so
    // it ends) and exits; SIGKILL follows 10 s later if the runner has still not closed, and ends the runner alone. On
    // Windows a signal ends only the runner.
    const child = spawn(process.execPath, [...flags, "--test", "--test-reporter=tap", FIXTURE], { env, stdio: ["ignore", "pipe", "pipe"] });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    child.stderr.on("data", (d) => (out += d));
    // A stopped runner can close with a code of its own (node's runner exits 1 on SIGTERM), so the code cannot tell a
    // stopped run from one that ended by itself: this flag does.
    let stopped = false;
    let force: ReturnType<typeof setTimeout> | undefined;
    const term = (): void => {
      child.kill("SIGTERM");
    };
    endings.add(term);
    const stop = setTimeout(() => {
      stopped = true;
      term();
      force = setTimeout(() => child.kill("SIGKILL"), 10_000);
    }, 120_000);
    const done = (): void => {
      clearTimeout(stop);
      clearTimeout(force);
      endings.delete(term);
    };
    child.on("error", (e) => {
      done();
      resolve({ code: -1, out: String(e), stopped });
    });
    child.on("close", (code) => {
      done();
      resolve({ code, out, stopped });
    });
  });
}
const CASES = ["worker-fault", "worker-clean", "worker-unhandled", "pkx-fault", "pkx-clean", "pkx-unhandled", "pkx-late", "popup-fault", "popup-clean", "popup-late", "two-faults"];
const runs = new Map(CASES.map((c) => [c, runFixture(c)]));
/**
 * The closed run of [which]. One that had to be stopped (it did not end by itself in 120 s), or that a signal ended
 * (its code is null), fails the test reading it.
 */
const ran = async (which: string): Promise<Run> => {
  const run = await runs.get(which)!;
  assert.equal(run.stopped, false, `the ${which} run did not end by itself: it was stopped after 120 s:\n${run.out}`);
  assert.notEqual(run.code, null, `the ${which} run did not end by itself: a signal ended it:\n${run.out}`);
  return run;
};
const WORKER = "the worker answered or recorded an error the test did not expect";
const PAGE = "a page drawn in this test caught an error the test did not allow";
const LOAD = "a content script failed while it loaded";
const UNHANDLED = "unhandled promise rejection in the worker";
/** A rig's headline, then on its next line [line] whole, as a failed test's TAP shows them. */
const toldUnder = (headline: string, line: string): RegExp => new RegExp(`${headline}:\\n\\s*${line.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}$`, "m");

test("worker harness: a reply whose error is a JavaScript error is found, unless the test expects it by name and count", async () => {
  const w = await new World().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the start alone leaves nothing");
  const listeners = w.life.onMessage.listeners as Listener[];
  const real = listeners.splice(0);
  // A listener made up here: it answers as the worker's catch on handle() does when a handler throws a TypeError.
  const throwing: Listener = (_msg, _sender, sendResponse) => {
    Promise.reject(new TypeError("made-up handler fault")).catch((e: unknown) => sendResponse({ ok: false, error: String(e) }));
    return true;
  };
  try {
    listeners.push(throwing);
    const r = (await w.popup({ type: "status" })) as { error?: string };
    assert.equal(r.error, "TypeError: made-up handler fault", "the test sees an ordinary reply");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 0 expected; the first: TypeError: made-up handler fault"]);
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the count starts again after a take");

    expectWorkerErrors("TypeError", 1, "the made-up listener answers with one");
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by name and count: nothing differs");

    expectWorkerErrors("TypeError", 2, "a count that is not met");
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 2 expected; the first: TypeError: made-up handler fault"]);

    expectWorkerErrors("RangeError", 1, "an error that never comes");
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with RangeError: 0 seen, 1 expected"]);

    expectWorkerErrors("TypeError", 1, "expected by its own words", /^TypeError: made-up handler fault$/);
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by name, count and words: nothing differs");

    expectWorkerErrors("TypeError", 1, "other words than the reply's", /^TypeError: another fault$/);
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [
      "worker reply with TypeError matching /^TypeError: another fault$/: 0 seen, 1 expected",
      "worker reply with TypeError not matching /^TypeError: another fault$/: 1 seen, 0 expected; the first: TypeError: made-up handler fault",
    ]);

    // A refusal the worker means (an error code, not a JavaScript error) is an ordinary answer.
    listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
      sendResponse({ ok: false, error: "bad_credentials" });
      return true;
    });
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), []);
  } finally {
    listeners.splice(0, listeners.length, ...real);
  }
  assert.throws(() => expectWorkerErrors("Error", 1, "not a JavaScript error class"), /is not one of/);
  assert.throws(() => expectWorkerErrors("TypeError", 1, " "), /say why/);
  assert.throws(() => expectWorkerErrors("TypeError", 0, "no count"), /how many/);
  assert.throws(() => expectWorkerErrors("TypeError", 1, "words as a string", "TypeError" as unknown as RegExp), /is a RegExp/);
});

test("worker harness: a registration that throws while the worker loads is found, unless the test expects it", async () => {
  // A browser made up here, whose onInstalled takes no listener: the worker's registration of it (atLoad) throws.
  class NoInstalledWorld extends World {
    install(life: unknown) {
      super.install(life);
      (globalThis as unknown as { chrome: { runtime: Record<string, unknown> } }).chrome.runtime.onInstalled = {
        addListener: () => {
          throw new TypeError("made-up: no onInstalled here");
        },
      };
    }
  }
  const w = await new NoInstalledWorld().start();
  assert.ok((await w.popup({ type: "status" })) !== undefined, "the worker loaded the rest and answers");
  assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker load record runtime.onInstalled: 1 seen, 0 expected; the first: TypeError: made-up: no onInstalled here"]);

  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  await new NoInstalledWorld().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "expected by label and count: nothing differs");
});

// ---- one declaration per name in a test ----
// A browser made up here, whose onInstalled takes no listener: each worker start leaves one load record under
// runtime.onInstalled.
class NoOnInstalledWorld extends World {
  install(life: unknown) {
    super.install(life);
    (globalThis as unknown as { chrome: { runtime: Record<string, unknown> } }).chrome.runtime.onInstalled = {
      addListener: () => {
        throw new TypeError("made-up: no onInstalled here");
      },
    };
  }
}
/** Causes one of each: a load record runtime.onInstalled, a worker reply with a TypeError, and a TypeError a page
 *  throws while it loads, whose kit is handed to [declare] before it is let go. */
async function causeOneOfEach(declare: (p: Awaited<ReturnType<typeof drawPopup>>) => void): Promise<void> {
  const w = await new NoOnInstalledWorld().start();
  const listeners = w.life.onMessage.listeners as Listener[];
  listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
    sendResponse({ ok: false, error: "TypeError: made-up handler fault" });
    return true;
  });
  await w.popup({ type: "status" });
  const p = await drawPopup(() => undefined, undefined, { source: 'throw new TypeError("made-up load fault");' });
  try {
    declare(p);
  } finally {
    p.dispose();
  }
}

test("rigs: a second declaration of a name in one test is refused at once, and the first stays as it was", async () => {
  expectWorkerErrors("TypeError", 1, "the made-up life answers with one", /^TypeError: made-up handler fault$/);
  assert.throws(() => expectWorkerErrors("TypeError", 2, "a second declaration of it"), /^Error: TypeError is already declared in this test$/);
  assert.throws(() => expectWorkerErrors("TypeError", 0, "a second one, with no count"), /how many/, "the arguments are checked first");
  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  assert.throws(() => expectBootRecords("runtime.onInstalled", 2, "a second declaration of it"), /^Error: runtime\.onInstalled is already declared in this test$/);
  assert.throws(() => expectBootRecords("runtime.onInstalled", 1, " "), /say why/, "the arguments are checked first");
  await causeOneOfEach((p) => {
    p.allowErrors("TypeError", 1, "the page is made to throw once while it loads");
    assert.throws(() => p.allowErrors("TypeError", 2, "a second declaration of it"), /^Error: allowErrors: TypeError is already declared in this test for this page$/);
    assert.throws(() => p.allowErrors("TypeError", 1, " "), /say why/, "the arguments are checked first");
  });
  // One of each was caused, as the first declarations say: had a refused one taken their place (a count of 2, or no
  // pattern), the shared afterEach would fail this test.
});

test("rigs: the next test may declare the same names again, since the shared afterEach ended the last test's declarations", async () => {
  expectWorkerErrors("TypeError", 1, "the made-up life answers with one", /^TypeError: made-up handler fault$/);
  expectBootRecords("runtime.onInstalled", 1, "the made-up browser has no onInstalled");
  await causeOneOfEach((p) => p.allowErrors("TypeError", 1, "the page is made to throw once while it loads"));
});

test("worker harness: a clean run, signed in, stays clean", async () => {
  const { w } = await signedInWorld();
  await w.popup({ type: "status" });
  await settle();
  assert.deepEqual(takeUnexpectedWorkerErrors(), []);
});

test("passkey rig: its worker life's replies, and what the worker posts on a port, are counted as the harness's are", async () => {
  const w = await new PkxWorld().start();
  assert.deepEqual(takeUnexpectedWorkerErrors(), [], "the start alone leaves nothing");
  const listeners = w.life.onMessage.listeners as Listener[];
  const real = listeners.splice(0, listeners.length, (_msg, _sender, sendResponse) => {
    sendResponse({ ok: false, error: "TypeError: made-up handler fault" });
    return true;
  });
  try {
    await w.popup({ type: "status" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with TypeError: 1 seen, 0 expected; the first: TypeError: made-up handler fault"]);
  } finally {
    listeners.splice(0, listeners.length, ...real);
  }

  // A port a content script opens: the worker's end is taken here by a made-up listener in place of the worker's own.
  const onConnect = (globalThis as unknown as { chrome: { runtime: { onConnect: { listeners: ((p: unknown) => void)[] } } } }).chrome.runtime.onConnect;
  let workerEnd: { postMessage: (m: unknown) => void } | undefined;
  const realConnect = onConnect.listeners.splice(0, onConnect.listeners.length, (p) => {
    workerEnd = p as { postMessage: (m: unknown) => void };
  });
  try {
    const frame = { ports: [] as unknown[], sender: () => ({ id: "harness" }) };
    (PkxRig.prototype as unknown as { connectPort: (f: unknown, name: string) => unknown }).connectPort.call(undefined, frame, "made-up");
    workerEnd!.postMessage({ outcome: "notMine" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), [], "a port message the worker posts today carries no error");
    workerEnd!.postMessage({ error: "RangeError: made-up port fault" });
    assert.deepEqual(takeUnexpectedWorkerErrors(), ["worker reply with RangeError: 1 seen, 0 expected; the first: RangeError: made-up port fault"]);
  } finally {
    onConnect.listeners.splice(0, onConnect.listeners.length, ...realConnect);
  }
});

test("popup kit: a throw while a page loads is found, unless the test allows that class with its count", async () => {
  const throwing = 'throw new TypeError("made-up load fault");';
  const found = "a page the test wrote: TypeError: made-up load fault";
  const p = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    assert.equal(p.errors.length, 1, "the kit caught it");
    assert.deepEqual(takeUnexpectedPageErrors(), [found]);
    assert.deepEqual(takeUnexpectedPageErrors(), [], "an error is told once");
  } finally {
    p.dispose();
  }

  const q = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    q.allowErrors("RangeError", 1, "another class does not allow this error, and is told when it never comes");
    assert.deepEqual(takeUnexpectedPageErrors(), [found, "a page the test wrote: RangeError: 0 caught, 1 allowed"]);
  } finally {
    q.dispose();
  }

  const r = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    r.allowErrors("TypeError", 1, "this page is made to throw once while it loads");
    assert.deepEqual(takeUnexpectedPageErrors(), [], "allowed by class and count: nothing is told");
    assert.deepEqual(takeUnexpectedPageErrors(), [], "the allowance ended with that read (one kept would now be told as never come)");
    assert.throws(() => r.allowErrors("Error", 1, "not a JavaScript error class"), /is not one of/);
    assert.throws(() => r.allowErrors("TypeError", 0, "no count"), /how many/);
    assert.throws(() => r.allowErrors("TypeError", 1, " "), /say why/);
  } finally {
    r.dispose();
  }

  const s = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    s.allowErrors("TypeError", 2, "a count that is not met");
    assert.deepEqual(takeUnexpectedPageErrors(), ["a page the test wrote: TypeError: 1 caught, 2 allowed"]);
  } finally {
    s.dispose();
  }

  // A test that empties the kit's errors hides nothing from the check, which keeps its own list.
  const t = await drawPopup(() => undefined, undefined, { source: throwing });
  try {
    t.errors.length = 0;
    assert.deepEqual(takeUnexpectedPageErrors(), [found]);
  } finally {
    t.dispose();
  }
});

test("popup kit: a page that loads cleanly, and the real popup, leave nothing", async () => {
  const p = await drawPopup(() => undefined, undefined, { source: 'document.getElementById("made-up").textContent = "drawn";' });
  try {
    assert.equal(p.byId("made-up").textContent, "drawn");
    assert.deepEqual(takeUnexpectedPageErrors(), []);
  } finally {
    p.dispose();
  }
  const answer: Answer = (msg) => {
    switch (msg.type) {
      case "serverInfo":
        return { url: "https://vault.example", trustedStore: true, block: null };
      case "status":
        return { ...lockedStatus };
      default:
        return undefined;
    }
  };
  const real = await drawPopup(answer);
  try {
    await real.settle();
    assert.deepEqual(real.errors, []);
    assert.deepEqual(takeUnexpectedPageErrors(), []);
  } finally {
    real.dispose();
  }
});

// A frame with no worker behind it: enough for a load, which reaches no worker.
const frameAt = (tabId: number) => new PageFrame({ frames: [] }, { url: "https://example.com/", tabId });

test("passkey rig: a throw while the passkey relay loads is found", async () => {
  const f = frameAt(1);
  // A page made up here, whose window takes no listener: the real relay's first step while it loads throws.
  (f.win as unknown as { addEventListener: () => void }).addEventListener = () => {
    throw new TypeError("made-up: this window takes no listener");
  };
  try {
    await assert.rejects(f.load(), /made-up: this window takes no listener/, "the throw still reaches the caller");
    assert.deepEqual(takeLoadFaults(), ["passkey-relay.ts: a throw while it loaded: TypeError: made-up: this window takes no listener"]);
    assert.deepEqual(takeLoadFaults(), [], "the record starts again after a take");
  } finally {
    f.close();
  }
});

test("passkey rig: a content script that throws, or leaves a rejection unhandled, while it loads is found", async () => {
  const f = frameAt(2);
  try {
    assert.throws(() => f.loadContentScript("made-up.js", 'throw new RangeError("made-up load fault");'), RangeError);
    assert.deepEqual(takeLoadFaults(), ["made-up.js: a throw while it loaded: RangeError: made-up load fault"]);

    // The rejection below is left unhandled on purpose: while it lands, the rig's own listener is the only one, so
    // the test runner does not fail this test for it (its listeners are put back right after).
    const runner = process.listeners("unhandledRejection");
    process.removeAllListeners("unhandledRejection");
    process.on("unhandledRejection", noteLoadRejection);
    try {
      f.loadContentScript("made-up.js", 'Promise.reject(new URIError("made-up rejection"));');
      // A rejection the test makes outside any load is not a load fault (the worker harness's own check covers it).
      void Promise.reject(new URIError("made outside a load"));
      await settle();
    } finally {
      process.removeAllListeners("unhandledRejection");
      for (const l of runner) process.on("unhandledRejection", l);
    }
    assert.deepEqual(takeLoadFaults(), ["made-up.js: an unhandled rejection while it loaded: URIError: made-up rejection"]);
  } finally {
    f.close();
  }
});

test("passkey rig: the relay and the page script, loaded cleanly in either order, leave nothing", async () => {
  const f = frameAt(3);
  const g = frameAt(4);
  try {
    await f.load();
    await g.loadPageFirst();
    await settle();
    assert.deepEqual(takeLoadFaults(), []);
  } finally {
    f.close();
    g.close();
  }
});

// ---- the shared hooks themselves, in a made-up test file run under node --test ----

test("fixture runs: the flags that steer a test run are left out, with a value written after a space", () => {
  assert.deepEqual(withoutTestFlags(["--test-name-pattern", "x", "--import", "y"]), ["--import", "y"], "a value after a space goes with its flag");
  assert.deepEqual(withoutTestFlags(["--test-name-pattern=x", "--import", "y"]), ["--import", "y"], "a value after = is part of the flag");
  assert.deepEqual(withoutTestFlags(["--test-only", "--import", "y", "--test-force-exit"]), ["--import", "y"], "a flag with no value takes nothing after it");
  assert.deepEqual(withoutTestFlags(["--watch", "--experimental-test-coverage", "--import", "y"]), ["--import", "y"], "the flags node's own runner leaves out");
  assert.deepEqual(withoutTestFlags(["--experimental-strip-types", "--import", "y"]), ["--experimental-strip-types", "--import", "y"], "other flags are kept");
});

test("shared hooks: a worker reply with a JavaScript error fails the test that did not read it; a clean file passes", async () => {
  const fault = await ran("worker-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a worker reply with a TypeError, not read$/m, fault.out);
  assert.ok(fault.out.includes(WORKER) && fault.out.includes("TypeError: made-up handler fault"), fault.out);
  const clean = await ran("worker-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a worker life that answers cleanly$/m, clean.out);
});

test("shared hooks: the passkey rig's worker replies and its content-script load faults fail their tests; a clean file passes", async () => {
  const fault = await ran("pkx-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a passkey rig worker reply with a TypeError, not read$/m, fault.out);
  assert.match(fault.out, /^not ok 2 - a content script that throws while it loads, the throw caught by the test$/m, fault.out);
  assert.ok(fault.out.includes(WORKER) && fault.out.includes(LOAD) && fault.out.includes("made-up.js: a throw while it loaded: RangeError: made-up load fault"), fault.out);
  const clean = await ran("pkx-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a passkey rig worker life and a relay load, both clean$/m, clean.out);
});

test("shared hooks: a page error fails the test that did not read it, and one caught after the last test fails the after hook; a clean file passes", async () => {
  const fault = await ran("popup-fault");
  assert.notEqual(fault.code, 0, fault.out);
  assert.match(fault.out, /^not ok 1 - a page that throws while it loads, not read$/m, fault.out);
  assert.ok(fault.out.includes(PAGE) && fault.out.includes("a page the test wrote: TypeError: made-up load fault"), fault.out);
  const late = await ran("popup-late");
  assert.notEqual(late.code, 0, late.out);
  assert.match(late.out, /^ok 1 - a clean test$/m, "the test itself passed: the after hook found the error");
  assert.ok(late.out.includes(PAGE), late.out);
  const clean = await ran("popup-clean");
  assert.equal(clean.code, 0, clean.out);
  assert.match(clean.out, /^ok 1 - a page that loads cleanly$/m, clean.out);
});

test("shared hooks: two rigs' faults in one test are told together in that test, and the next test passes", async () => {
  const run = await ran("two-faults");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a worker reply and a page error, both not read$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.ok(run.out.includes(WORKER) && run.out.includes(PAGE), run.out);
});

// The two runs below leave a rejection unhandled in work the runner cannot tie to the test (see the fixture), so the
// runner only notes it, and the test fails only because the rigs' shared afterEach finds it.
test("shared hooks: a rejection left unhandled, landing a timer turn after the test's code ends, fails that test in the worker harness's words; the next test passes", async () => {
  const run = await ran("worker-unhandled");
  assert.notEqual(run.code, 0, run.out);
  // Not ok 1 with ok 2: the hook's settle step let the rejection land before the take, so it is told in its own test.
  assert.match(run.out, /^not ok 1 - a worker harness test that leaves a rejection unhandled, landing a timer turn after it ends$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(UNHANDLED, "TypeError: made-up rejection a turn later"), run.out);
});

test("shared hooks: a content script that leaves a rejection unhandled while it loads fails its test as a load fault; the next test passes", async () => {
  const run = await ran("pkx-unhandled");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^not ok 1 - a content script that leaves a rejection unhandled while it loads$/m, run.out);
  assert.match(run.out, /^ok 2 - the next test, clean$/m, run.out);
  assert.match(run.out, toldUnder(LOAD, "made-up.js: an unhandled rejection while it loaded: URIError: made-up load rejection"), run.out);
});

test("shared hooks: when the after hook throws, the passkey rig's page channels are still closed, so the run ends and tells the fault", async () => {
  // ran() fails this test if the run was stopped after 120 s, or closed with no code (a signal ended it).
  const run = await ran("pkx-late");
  assert.notEqual(run.code, 0, run.out);
  assert.match(run.out, /^ok 1 - a passkey rig test whose page leaves a channel open$/m, run.out);
  assert.match(run.out, toldUnder(LOAD, "made-up.js: a throw while it loaded: RangeError: made-up late fault"), run.out);
});
