// node --test. The worker's side of the passkey relay (passkeyworker.ts), with every browser part stood in for: the
// request ports, the prompt window and the vault are this file's own, and a timer runs only when a test runs it (as a
// browser's timer would, never once it was stopped).
// - A request whose page handed on to the browser's own function before the worker took it never meets a prompt.
// - Only the master password typed in this request's own prompt, or checked in its own call, says the person was
//   verified; the session it opened is the one every allow is checked against.
// - A lock ends every waiting request, refused; a request's own time running out ends it, and the next request's
//   prompt does not wait for the window of the one that ended.
// - A passkey with the server is never refused by the request's own time; a page that leaves while the server takes
//   it is told in the window, which says whether it replaced one.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { PasskeyWorker, PAIRING_WAIT_MS, typedInWindow, UnlockNotes, unlockTypedIn, WAITING_PER_TAB } from "./passkeyworker.ts";
import { REQUEST_PORT_PREFIX } from "./passkeywire.ts";
import { b64Encode, b64Strict } from "./statement.ts";
import { generateP256 } from "./passkey.ts";

const rand = (n: number): Uint8Array => crypto.getRandomValues(new Uint8Array(n));
const hex = (b: Uint8Array): string => Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
const tick = (): Promise<void> => new Promise((r) => setTimeout(r, 0));
async function reached(f: () => boolean, what: string): Promise<void> {
  for (let i = 0; i < 500; i++) {
    if (f()) return;
    await tick();
  }
  throw new Error(`not reached: ${what}`);
}
async function calm(turns = 40): Promise<void> {
  for (let i = 0; i < turns; i++) await tick();
}

type Answer = { kind: string; choice?: unknown; masterPassword?: string };
/** The test's prompt window: its calls wait for the test's answer. */
class Win {
  readonly mark = {};
  /** The request the worker opened this window for. */
  site: any = null;
  readonly calls: { call: any; answer: (a: Answer) => void }[] = [];
  readonly ends: string[] = [];
  closed: boolean | null = null;
  /** The window's own rule for where an unlock was typed, in place of the mark. */
  private readonly here: ((by: unknown) => boolean) | null;
  constructor(here: ((by: unknown) => boolean) | null = null) {
    this.here = here;
  }
  ask(call: unknown): Promise<Answer> {
    return new Promise((resolve) => this.calls.push({ call, answer: resolve }));
  }
  end(end: string): void {
    this.ends.push(end);
  }
  async close(handOn: boolean): Promise<void> {
    this.closed = handOn;
  }
  unlockedHere(by: unknown): boolean {
    return this.here !== null ? this.here(by) : by === this.mark;
  }
}

type Port = { name: string; sender: unknown; posted: any[]; dropped: boolean; postMessage(m: unknown): void; disconnect(): void; onMessage: { addListener(f: (m: unknown) => void): void }; onDisconnect: { addListener(f: () => void): void }; close(): void };
/** A request's runtime port as the worker holds it; close() is the relay closing it. The page script's confirm comes
 *  on it as soon as the worker listens (the page still waits). */
function portFor(token: string, sender: unknown): Port {
  const listeners: (() => void)[] = [];
  const p: Port = {
    name: REQUEST_PORT_PREFIX + token,
    sender,
    posted: [],
    dropped: false,
    postMessage: (m) => void p.posted.push(m),
    disconnect: () => void (p.dropped = true),
    onMessage: { addListener: (f) => void queueMicrotask(() => f({ confirm: true })) },
    onDisconnect: { addListener: (f) => void listeners.push(f) },
    close: () => {
      for (const f of listeners) f();
    },
  };
  return p;
}

const senderOf = (doc: string, tabId = 5) => ({ tab: { id: tabId, url: "https://login.example.com/", windowId: 1 }, frameId: 0, origin: "https://login.example.com", documentId: doc });
const createWire = (uv = "discouraged") => ({ rpId: "example.com", rpName: "Example", userId: b64Encode(rand(16)), userName: "sam@example.com", userDisplayName: "Sam", challenge: b64Encode(rand(32)), pubKeyCredParams: [{ type: "public-key", alg: -7 }], excludeCredentials: [], userVerification: uv, timeout: 60000 });
const getWire = (uv = "discouraged") => ({ rpId: "example.com", challenge: b64Encode(rand(32)), allowCredentials: [], userVerification: uv, timeout: 60000 });
const NOT_ALLOWED = { outcome: "refused", name: "NotAllowedError" };
/** The UV flag of a credential in WebAuthn's JSON form. */
const uvOf = (credential: any): boolean => ((b64Strict(credential.response.authenticatorData)?.[32] ?? 0) & 4) !== 0;

type Timer = { fn: () => void; ms: number; stopped: boolean };
type Session = { seq: number; byPassword: boolean; by: unknown };

/** One worker with its stand-ins: a vault (open unless `locked`), its windows, its timers and the server's saves. */
class Box {
  session: Session | null;
  private seq = 0;
  readonly held: { itemId: string; userName: string; record: any; pkcs8: Uint8Array }[] = [];
  readonly windows: Win[] = [];
  readonly timers: Timer[] = [];
  readonly saves: { answer: (r: "saved" | "replaced" | "notSaved" | "cannotTell") => void }[] = [];
  holdSaves = false;
  /** How many times the vault's passkeys were read, and a hook run at each read (with that count). */
  heldReads = 0;
  onHeld: ((n: number) => void) | null = null;
  saveResult: "saved" | "replaced" | "cannotTell" = "saved";
  readonly worker: PasskeyWorker;
  constructor({ locked = false, here = null as ((by: unknown) => boolean) | null } = {}) {
    this.session = locked ? null : this.opened(true, null);
    const deps = {
      loaded: async () => {},
      due: async () => {},
      vault: () => (this.session === null ? null : this.vault()),
      unlocks: () => (this.session === null ? { seq: 0, byPassword: false, by: null } : { ...this.session }),
      canUnlock: async () => true,
      check: async (password: string) => (password === "right" ? "ok" : "wrong"),
      window: (site: unknown) => {
        const w = new Win(here);
        w.site = site;
        this.windows.push(w);
        return w;
      },
      shown: () => {},
      timer: (fn: () => void, ms: number) => {
        const t = { fn, ms, stopped: false };
        this.timers.push(t);
        return () => void (t.stopped = true);
      },
      token: () => hex(rand(8)),
    };
    this.worker = new PasskeyWorker(deps as any);
  }
  /** A new session: opened by the master password or not, typed in the page `by`. */
  opened(byPassword: boolean, by: unknown): Session {
    return { seq: ++this.seq, byPassword, by };
  }
  private vault() {
    return {
      account: "account-1",
      held: () => {
        this.heldReads += 1;
        this.onHeld?.(this.heldReads);
        return this.held.map((h) => ({ itemId: h.itemId, userName: h.userName, record: h.record }));
      },
      open: (itemId: string) => {
        const h = this.held.find((x) => x.itemId === itemId);
        return h === undefined ? null : { ...h.record, privateKeyPkcs8: h.pkcs8.slice() };
      },
      save: () =>
        new Promise<"saved" | "replaced" | "notSaved" | "cannotTell">((resolve) => {
          this.saves.push({ answer: resolve });
          if (!this.holdSaves) resolve(this.saveResult);
        }),
    };
  }
  async seed(): Promise<void> {
    const key = await generateP256();
    const record = { credentialId: rand(16), rpId: "example.com", userHandle: rand(16), privateKeyPkcs8: new Uint8Array(0), alg: -7 };
    this.held.push({ itemId: `item-${this.held.length + 1}`, userName: "sam@example.com", record, pkcs8: key.pkcs8 });
  }
  /** A request: its port reaches the worker first (unless `port` is false), then its message. */
  ask(kind: "create" | "get", options: unknown, doc = "doc-1", tabId = 5, port = true) {
    const token = hex(rand(16));
    const sender = senderOf(doc, tabId);
    const p = portFor(token, sender);
    if (port) this.worker.connected(p as any);
    const timersBefore = this.timers.length;
    const word = this.worker.take({ kind, options, token }, sender);
    const deadline = this.timers.slice(timersBefore).find((t) => t.ms === 60000) ?? null;
    return { token, port: p, word, deadline, connect: () => this.worker.connected(p as any) };
  }
  /** Every prompt call made so far, in every window. */
  calls() {
    return this.windows.flatMap((w) => w.calls);
  }
}
/** A timer runs as a browser's would: not once it was stopped. */
const run = (t: Timer | null | undefined): void => {
  if (t && !t.stopped) t.fn();
};

// PROVES: a request whose runtime port closed before its message reached the worker (the page script's own wait ran
//   out, it handed on to the browser's own function, and the relay closed the request's port) is not taken: no prompt
//   opens for it, and nothing is answered on the closed port.
// RED TODAY: the closed port is forgotten, the late message is taken and queued, and its prompt opens (the first
//   assertion).
test("a request whose port closed before its message came is not taken, and no prompt opens for it", async () => {
  const box = new Box();
  const token = hex(rand(16));
  const sender = senderOf("doc-1");
  const p = portFor(token, sender);
  box.worker.connected(p as any);
  p.close();
  const word = box.worker.take({ kind: "create", options: createWire(), token }, sender);
  await calm();
  assert.equal(box.calls().length, 0, "no prompt for a request whose page handed on");
  assert.notEqual(word.outcome, "taken", "not taken");
  assert.deepEqual(p.posted, [], "nothing answered on the closed port");
});

// PROVES: a request taken before its own port came opens no prompt until the port comes; with the port, its prompt
//   opens and the answer goes on that port. A request whose port never comes is let go at the pairing wait, and no
//   prompt ever opens for it.
// RED TODAY: the request is served at once, before its port (the first assertion).
test("a request opens no prompt before its own port comes, and none at all if the port never comes", async () => {
  const box = new Box();
  const a = box.ask("create", createWire(), "doc-1", 5, false);
  assert.equal(a.word.outcome, "taken");
  await calm();
  assert.equal(box.calls().length, 0, "no prompt before the request's own port came");
  a.connect();
  await reached(() => box.calls().length === 1, "the prompt opens once the port came");
  box.calls()[0]!.answer({ kind: "deny" });
  await reached(() => a.port.posted.length === 1, "the answer goes on the request's port");
  assert.deepEqual(a.port.posted, [{ outcome: "notMine" }], "deny hands on");
  const b = box.ask("create", createWire(), "doc-2", 5, false);
  assert.equal(b.word.outcome, "taken");
  await calm();
  const pairing = box.timers.filter((t) => t.ms === PAIRING_WAIT_MS && !t.stopped);
  for (const t of pairing) run(t);
  await calm();
  assert.equal(box.calls().length, 1, "no prompt for a request whose port never came");
});

/** A request's runtime port as a page that holds the page script's port makes it: the page asks by itself and never
 *  confirms. */
function silentPortFor(token: string, sender: unknown): Port {
  const p = portFor(token, sender);
  p.onMessage = { addListener: () => {} };
  return p;
}

// PROVES: a request whose page never confirms it (a page that holds the page script's port asks by itself and never
//   says it still waits) never meets a prompt, and is handed on once the pairing wait has passed: its port gets "not
//   mine". The relay closes the link on a final word; the worker itself does not close it, so the end does not depend
//   on whether that word or a close reaches the page first. Nothing is made.
// RED TODAY: the worker opens a prompt for the unconfirmed request at once, as soon as its port is paired (the first
//   assertion after the quiet period).
test("a request whose page never confirms gets no prompt and is handed on at the pairing wait", async () => {
  const box = new Box();
  const token = hex(rand(16));
  const sender = senderOf("doc-1", 5);
  const silent = silentPortFor(token, sender);
  box.worker.connected(silent as any);
  const first = box.worker.take({ kind: "create", options: createWire(), token, deadline: Date.now() + 60000 }, sender);
  assert.equal(first.outcome, "taken", "the page's own ask is taken: its deadline is ahead");
  await calm();
  assert.equal(box.calls().length, 0, "no prompt: the request waits for its confirm");
  assert.equal(silent.posted.length, 0, "and it is not ended before the pairing wait");
  for (const t of box.timers.filter((x) => x.ms === PAIRING_WAIT_MS)) run(t);
  await reached(() => silent.posted.length === 1, "the unconfirmed request is handed on once the pairing wait has passed");
  assert.deepEqual(silent.posted, [{ outcome: "notMine" }], "its page reads not mine");
  // A design choice, not a safety property: the worker leaves the port's close to the relay.
  assert.equal(silent.dropped, false, "the worker leaves the port's close to the relay, which closes it on that word");
  assert.equal(box.windows.length, 0, "the unconfirmed request never met a prompt");
  assert.equal(box.saves.length, 0, "nothing is made");
});

// PROVES: a request whose page never confirms it holds no place in the serving order: a request from another tab,
//   taken after it and confirmed, meets its prompt at once, before any wait has passed (no timer runs before the
//   prompt), and the one window open is that request's. The unconfirmed request never meets a prompt and is still
//   handed on once the pairing wait has passed. Nothing is made.
// RED TODAY: the unconfirmed request is served at once, unconfirmed, and its own prompt opens: one prompt comes with no
//   timer run, but its window is the first tab's request's, not the other tab's (the check of whose window it is).
test("a request whose page never confirms does not hold another tab's request: that prompt comes at once", async () => {
  const box = new Box();
  const token = hex(rand(16));
  const sender = senderOf("doc-1", 5);
  const silent = silentPortFor(token, sender);
  box.worker.connected(silent as any);
  const first = box.worker.take({ kind: "create", options: createWire(), token, deadline: Date.now() + 60000 }, sender);
  assert.equal(first.outcome, "taken", "the page's own ask is taken: its deadline is ahead");
  const other = box.ask("create", createWire(), "doc-2", 6);
  assert.equal(other.word.outcome, "taken", "the other tab's request is taken");
  await reached(() => box.calls().length === 1, "the other tab's prompt comes at once, with no timer run");
  assert.equal(box.windows.length, 1, "one window, the other tab's");
  assert.equal(box.windows[0]!.site?.place?.tabId, 6, "the one window is the other tab's request's, not the unconfirmed one's");
  assert.equal(silent.posted.length, 0, "the unconfirmed request is not ended yet");
  box.calls()[0]!.answer({ kind: "deny" });
  await reached(() => other.port.posted.length === 1, "the prompt's answer goes on the other tab's port");
  assert.deepEqual(other.port.posted, [{ outcome: "notMine" }], "deny hands the other tab's request on");
  for (const t of box.timers.filter((x) => x.ms === PAIRING_WAIT_MS)) run(t);
  await reached(() => silent.posted.length === 1, "the unconfirmed request is handed on once the pairing wait has passed");
  assert.deepEqual(silent.posted, [{ outcome: "notMine" }], "its page reads not mine");
  assert.equal(box.windows.length, 1, "the unconfirmed request never met a prompt");
  assert.equal(box.saves.length, 0, "nothing is made");
});

/** A request's runtime port whose page script's confirm comes only when the test calls confirm(). */
function heldPortFor(token: string, sender: unknown): Port & { confirm(): void } {
  const heard: ((m: unknown) => void)[] = [];
  const p = Object.assign(portFor(token, sender), {
    confirm: () => {
      for (const f of heard) f({ confirm: true });
    },
  });
  p.onMessage = { addListener: (f) => void heard.push(f) };
  return p;
}

/** A request of document [doc] in tab [tabId]: its port (heldPortFor) reaches the worker first, then its message, with
 *  [deadline] as given. [timers] are the timers its first word set. */
function askHeld(box: Box, doc: string, tabId: number, deadline: unknown = Date.now() + 60000) {
  const token = hex(rand(16));
  const sender = senderOf(doc, tabId);
  const port = heldPortFor(token, sender);
  box.worker.connected(port as any);
  const before = box.timers.length;
  const word = box.worker.take({ kind: "create", options: createWire(), token, deadline }, sender);
  return { token, sender, port, word, timers: box.timers.slice(before) };
}

// PROVES: four documents of one tab whose requests are all taken before any of their confirms came (they asked within
//   one confirm's round trip) are all taken, and all served in turn: requests not confirmed yet take none of the tab's
//   places (WAITING_PER_TAB waiting behind the one in the prompt). Their confirms come in the reverse order: the first
//   to come (doc-4's) finds the prompt free and is served at once, and the three that wait are served in the order
//   they were taken (doc-1, doc-2, doc-3), not in the order they were confirmed (doc-3, doc-2, doc-1). Nothing is
//   refused.
// RED TODAY: the old code serves a paired request at once, with no confirm: all four are taken (doc-1 is in the prompt
//   and three wait behind it), but doc-1's prompt is open before any confirm came ("no prompt before a confirm came":
//   1 !== 0).
test("four documents of one tab, all taken before any confirm came, are all served in turn", async () => {
  const box = new Box();
  const reqs = ["doc-1", "doc-2", "doc-3", "doc-4"].map((doc) => askHeld(box, doc, 5));
  assert.deepEqual(reqs.map((r) => r.word.outcome), ["taken", "taken", "taken", "taken"], "all four are taken");
  await calm();
  assert.equal(box.calls().length, 0, "no prompt before a confirm came");
  for (const r of [...reqs].reverse()) r.port.confirm();
  for (const [i, k] of [3, 0, 1, 2].entries()) {
    const r = reqs[k]!;
    await reached(() => box.calls().length === i + 1, `prompt ${i + 1} comes`);
    assert.equal(box.windows.length, i + 1, `one prompt at a time: prompt ${i + 1}`);
    assert.equal(box.windows[i]!.site?.place?.documentId, `doc-${k + 1}`, `prompt ${i + 1} is doc-${k + 1}'s`);
    box.calls()[i]!.answer({ kind: "deny" });
    await reached(() => r.port.posted.length === 1, `doc-${k + 1}'s answer goes on its own port`);
    assert.deepEqual(r.port.posted, [{ outcome: "notMine" }], `deny hands doc-${k + 1} on`);
  }
  assert.ok(reqs.every((r) => r.port.posted.length === 1), "each request was answered once, on its own port");
  assert.equal(box.saves.length, 0, "nothing is made");
});

// PROVES: a tab's requests taken but not confirmed yet are bounded apart from its places, at one plus WAITING_PER_TAB:
//   past that, a request of that tab gets "not mine" (the browser keeps it), not a refusal, and nothing is kept of it
//   (its confirm opens no prompt, nothing is said on its port). The bound is the tab's: a request of another tab is
//   taken and, confirmed, served at once.
// RED TODAY: the old code counts every request of the tab, confirmed or not, and serves doc-1 at once: doc-2, doc-3
//   and doc-4 wait behind it and the fifth is refused with NotAllowedError, so the first words are [taken, taken,
//   taken, taken, refused] ("the fifth request not confirmed is not mine", the first assertion).
test("a tab's requests not confirmed, past their bound, are not mine, not refused", async () => {
  const box = new Box();
  const reqs = ["doc-1", "doc-2", "doc-3", "doc-4", "doc-5"].map((doc) => askHeld(box, doc, 5));
  assert.deepEqual(reqs.map((r) => r.word.outcome), ["taken", "taken", "taken", "taken", "notMine"], "the fifth request not confirmed is not mine");
  const fifth = reqs[4]!;
  fifth.port.confirm();
  await calm();
  assert.equal(box.calls().length, 0, "nothing was kept of the fifth: its confirm opens no prompt");
  assert.deepEqual(fifth.port.posted, [], "nothing is said on its port: its page read not mine in the first word");
  const other = askHeld(box, "doc-6", 6);
  assert.equal(other.word.outcome, "taken", "another tab's request is taken");
  other.port.confirm();
  await reached(() => box.calls().length === 1, "and, confirmed, served at once");
  assert.equal(box.windows[0]!.site?.place?.tabId, 6, "the one window is the other tab's request's");
});

// GUARDS (passes on the old code too, which counts every request of the tab waiting behind the prompt): with another
//   tab's request in the prompt and WAITING_PER_TAB confirmed requests of one tab waiting, that tab's next request is
//   refused with NotAllowedError at the first word: no timer is set for it, nothing is said on its port, and it never
//   meets a prompt, while the requests that wait are served in turn. The line it guards is take()'s
//   `if (confirmed >= WAITING_PER_TAB) return { outcome: "refused", name: "NotAllowedError" };`: without it, the
//   request would be counted only among the tab's requests not confirmed yet (there are none), and taken.
test("a request of a tab in which WAITING_PER_TAB confirmed requests wait is refused at the first word", async () => {
  const box = new Box();
  const holder = askHeld(box, "doc-h", 9);
  holder.port.confirm();
  await reached(() => box.calls().length === 1, "another tab's request holds the prompt");
  const waiting = Array.from({ length: WAITING_PER_TAB }, (_, i) => askHeld(box, `doc-${i + 1}`, 5));
  for (const r of waiting) r.port.confirm();
  await calm();
  assert.ok(waiting.every((r) => r.word.outcome === "taken" && r.port.posted.length === 0), "the tab's WAITING_PER_TAB requests are taken and wait");
  const next = askHeld(box, "doc-next", 5);
  assert.deepEqual(next.word, NOT_ALLOWED, "the tab's next request is refused at the first word");
  assert.equal(next.timers.length, 0, "no timer is set for it");
  next.port.confirm();
  box.calls()[0]!.answer({ kind: "deny" });
  for (const [i, r] of waiting.entries()) {
    await reached(() => box.calls().length === i + 2, `prompt ${i + 2} comes`);
    assert.equal(box.windows[i + 1]!.site?.place?.documentId, `doc-${i + 1}`, `prompt ${i + 2} is doc-${i + 1}'s`);
    box.calls()[i + 1]!.answer({ kind: "deny" });
    await reached(() => r.port.posted.length === 1, `doc-${i + 1}'s answer goes on its own port`);
  }
  await calm();
  assert.equal(box.windows.length, 1 + WAITING_PER_TAB, "the refused request never met a prompt");
  assert.deepEqual(next.port.posted, [], "nothing is said on its port: its page read the refusal in the first word");
});

// PROVES: a request takes its tab's place when its confirm comes, under the rule take() keeps (WAITING_PER_TAB
//   confirmed requests waiting behind the one in the prompt; one more is refused). Another tab's request holds the
//   prompt; one tab has 2 confirmed requests waiting and 4 more taken but not confirmed yet (the most it may have); a
//   third tab's request is confirmed after them. When the 4 confirm, the first of them takes the tab's last place and
//   the other 3 are each refused with NotAllowedError at their confirm, on their own ports: their timers are stopped,
//   no window opens for them, and the requests that wait are served in turn. With all 4 confirms in before the prompt
//   frees, the third tab's request is served no later than position 1 + WAITING_PER_TAB (the prompt's holder at 0);
//   the limit is on how many wait at one moment, not over a run. The tab's next request is refused at the first word.
//   Nothing is made.
// RED TODAY: the old code counts every request of the tab, confirmed or not: of the 4 asked last only the first is
//   taken, and the other 3 are refused at the first word ("all are taken" fails on [taken, taken, taken, refused,
//   refused, refused, taken]).
test("a tab's requests confirmed late take its places at their confirm, and past WAITING_PER_TAB are refused", async () => {
  assert.equal(WAITING_PER_TAB, 3, "the case below is laid out for three places");
  const box = new Box();
  const holder = askHeld(box, "doc-h", 9);
  holder.port.confirm();
  await reached(() => box.calls().length === 1, "another tab's request holds the prompt");
  const early = ["doc-1", "doc-2"].map((doc) => askHeld(box, doc, 5));
  for (const r of early) r.port.confirm();
  await calm();
  const late = ["doc-3", "doc-4", "doc-5", "doc-6"].map((doc) => askHeld(box, doc, 5));
  const third = askHeld(box, "doc-t", 7);
  third.port.confirm();
  await calm();
  assert.deepEqual([...early, ...late, third].map((r) => r.word.outcome), Array(7).fill("taken"), "all are taken");
  for (const r of late) r.port.confirm();
  await calm();
  assert.deepEqual(late.map((r) => r.port.posted), [[], [NOT_ALLOWED], [NOT_ALLOWED], [NOT_ALLOWED]], "doc-3 takes the tab's last place; doc-4, doc-5 and doc-6 are refused at their confirm, on their own ports");
  assert.ok(late.slice(1).every((r) => r.timers.length > 0 && r.timers.every((t) => t.stopped)), "the refused requests' timers are stopped");
  const next = askHeld(box, "doc-7", 5);
  assert.deepEqual(next.word, NOT_ALLOWED, "the tab's next request is refused at the first word");
  const served: unknown[] = [];
  for (let i = 0; i < 2 + WAITING_PER_TAB; i++) {
    await reached(() => box.calls().length === i + 1, `prompt ${i + 1} comes`);
    served.push(box.windows[i]!.site?.place?.documentId);
    box.calls()[i]!.answer({ kind: "deny" });
  }
  await calm();
  assert.ok(served.indexOf("doc-t") >= 0 && served.indexOf("doc-t") <= 1 + WAITING_PER_TAB, "the third tab's request is served no later than position 1 + WAITING_PER_TAB");
  assert.deepEqual(served, ["doc-h", "doc-1", "doc-2", "doc-3", "doc-t"], "served: the holder, the tab's WAITING_PER_TAB in the order taken, then the third tab's");
  assert.equal(box.windows.length, 2 + WAITING_PER_TAB, "no window for a refused request");
  assert.deepEqual(late.map((r) => r.port.posted), [[{ outcome: "notMine" }], [NOT_ALLOWED], [NOT_ALLOWED], [NOT_ALLOWED]], "each late request heard one end, on its own port");
  assert.deepEqual(next.port.posted, [], "nothing is said on the next request's port");
  assert.equal(box.saves.length, 0, "nothing is made");
});

// PROVES: take() decides the deadline by the worker's own clock, and a request that comes at or after it is not taken:
//   a deadline equal to the clock, or before it, gets "not mine" and nothing is kept of the request (no timer is set,
//   and the same document's next request is taken); a deadline one millisecond ahead is taken.
// RED TODAY: take() reads no deadline and takes the request whose deadline the clock has reached (the first assertion).
test("a request whose deadline the worker's clock has reached is not mine, and nothing is kept of it", () => {
  const now = Date.now;
  Date.now = () => 1_000_000;
  try {
    const box = new Box();
    for (const deadline of [1_000_000, 999_999]) {
      const before = box.timers.length;
      const word = box.worker.take({ kind: "create", options: createWire(), token: hex(rand(16)), deadline }, senderOf("doc-1", 5));
      assert.deepEqual(word, { outcome: "notMine" }, `deadline ${deadline} on a clock at 1000000: not mine`);
      assert.equal(box.timers.length, before, `deadline ${deadline}: no timer set, nothing kept`);
    }
    const ahead = box.worker.take({ kind: "create", options: createWire(), token: hex(rand(16)), deadline: 1_000_001 }, senderOf("doc-1", 5));
    assert.deepEqual(ahead, { outcome: "taken" }, "control: a deadline ahead of the clock is taken, in the same document");
  } finally {
    Date.now = now;
  }
});

// PROVES: a deadline that is there but is not a finite number is not one: take() answers "not mine" to a string (one
//   that reads as a time ahead), NaN, both infinities and null, and keeps nothing of the request. Control: the same ask
//   with a finite deadline ahead is taken, in the same document.
// RED TODAY: take() reads no deadline and takes the first of them (the first assertion).
test("a request whose deadline is not a finite number is not mine", () => {
  const box = new Box();
  const ahead = Date.now() + 60000;
  for (const deadline of [String(ahead), Number.NaN, Number.POSITIVE_INFINITY, Number.NEGATIVE_INFINITY, null]) {
    const before = box.timers.length;
    const word = box.worker.take({ kind: "create", options: createWire(), token: hex(rand(16)), deadline }, senderOf("doc-1", 5));
    assert.deepEqual(word, { outcome: "notMine" }, `deadline ${String(deadline)}: not mine`);
    assert.equal(box.timers.length, before, `deadline ${String(deadline)}: no timer set, nothing kept`);
  }
  const control = box.worker.take({ kind: "create", options: createWire(), token: hex(rand(16)), deadline: ahead }, senderOf("doc-1", 5));
  assert.deepEqual(control, { outcome: "taken" }, "control: a finite deadline ahead is taken");
});

// GUARDS (passes on the old code too, which serves every paired request at once without a confirm): a confirm that
//   comes on a request's port before the request itself (the port connects, its page script's confirm comes, then the
//   message) is kept for that port: the request is served at once with no timer run, its waits for the port and for
//   the confirm are stopped, and running every pairing-wait timer then hands nothing on.
test("a confirm that came on the port before its request is kept: the request is served at once", async () => {
  const box = new Box();
  const token = hex(rand(16));
  const sender = senderOf("doc-1", 5);
  const port = heldPortFor(token, sender);
  box.worker.connected(port as any);
  port.confirm();
  const word = box.worker.take({ kind: "create", options: createWire(), token, deadline: Date.now() + 60000 }, sender);
  assert.equal(word.outcome, "taken");
  await reached(() => box.calls().length === 1, "the prompt comes at once, with no timer run");
  const pairing = box.timers.filter((t) => t.ms === PAIRING_WAIT_MS);
  assert.ok(pairing.length > 0 && pairing.every((t) => t.stopped), "the waits for the port and for the confirm are stopped");
  for (const t of pairing) run(t);
  await calm();
  assert.deepEqual(port.posted, [], "nothing is handed on while its prompt is open");
  box.calls()[0]!.answer({ kind: "deny" });
  await reached(() => port.posted.length === 1, "the prompt's answer goes on its port");
  assert.deepEqual(port.posted, [{ outcome: "notMine" }], "deny hands it on");
});

// PROVES: a confirm that comes after the worker handed its request on at the pairing wait (no confirm had come by then)
//   opens nothing: no prompt, no window, and nothing more on its port. Control: the same document's next request is
//   taken and, confirmed, meets its prompt.
// RED TODAY: the old code opens the prompt at once, with no confirm, so nothing is handed on at the pairing wait (the
//   first wait after the timers run).
test("a confirm that comes after its request was handed on at the pairing wait opens nothing", async () => {
  const box = new Box();
  const a = askHeld(box, "doc-1", 5);
  assert.equal(a.word.outcome, "taken");
  await calm();
  for (const t of box.timers.filter((x) => x.ms === PAIRING_WAIT_MS)) run(t);
  await reached(() => a.port.posted.length === 1, "handed on at the pairing wait");
  assert.deepEqual(a.port.posted, [{ outcome: "notMine" }], "its page reads not mine");
  a.port.confirm();
  await calm();
  assert.equal(box.calls().length, 0, "the late confirm opens no prompt");
  assert.equal(box.windows.length, 0, "and no window");
  assert.deepEqual(a.port.posted, [{ outcome: "notMine" }], "nothing more on its port");
  const b = askHeld(box, "doc-1", 5);
  assert.equal(b.word.outcome, "taken", "control: the same document's next request is taken");
  b.port.confirm();
  await reached(() => box.calls().length === 1, "and, confirmed, meets its prompt");
  box.calls()[0]!.answer({ kind: "deny" });
  await reached(() => b.port.posted.length === 1, "its answer goes on its own port");
});

// PROVES: on a locked vault, an unlock with the master password typed somewhere other than this request's prompt (the
//   popup) while the locked call waits is not this request's verification: the request's own call asks for the master
//   password, and only the right one there says the person was verified. Control: the same unlock typed in this
//   request's own prompt is its verification (the own call asks no more, and the credential says verified).
// RED TODAY: any new master-password session counts, so the own call asks for nothing (the first assertion).
test("an unlock typed outside this request's prompt is not its verification; one typed in it is", async () => {
  for (const where of ["elsewhere", "here"] as const) {
    const box = new Box({ locked: true });
    await box.seed();
    const a = box.ask("get", getWire("preferred"));
    await reached(() => box.calls().length === 1, "the locked call");
    const w = box.windows[0]!;
    assert.equal(w.calls[0]!.call.locked, true);
    box.session = box.opened(true, where === "here" ? w.mark : { page: "popup" });
    w.calls[0]!.answer({ kind: "unlocked" });
    await reached(() => w.calls.length === 2, "the request's own call");
    const own = w.calls[1]!;
    if (where === "elsewhere") {
      assert.equal(own.call.verify, true, "an unlock typed outside this prompt: the own call asks for the master password");
      own.answer({ kind: "allow", choice: own.call.candidates[0]?.ref, masterPassword: "right" });
    } else {
      assert.equal(own.call.verify, false, "control: the unlock typed in this prompt is this request's verification");
      own.answer({ kind: "allow", choice: own.call.candidates[0]?.ref });
    }
    await reached(() => a.port.posted.length === 1, "the request is answered");
    assert.equal(a.port.posted[0].outcome, "credential", `${where}: the allow signs`);
    assert.equal(uvOf(a.port.posted[0].credential), true, `${where}: verified, by the master password typed for this request`);
  }
});

// PROVES: the session a request's call was made under is the one its allow is checked against. After the master
//   password typed in this request's prompt, a lock and a quick unlock (or a master-password unlock typed elsewhere)
//   while the own call stays open: the allow there is refused with NotAllowedError, and nothing is signed.
// RED TODAY: the allow checks the account only, and the unlock's flag outlives the lock: the site gets a credential
//   that says the person was verified (the first assertion).
test("a lock and a new unlock while the request's own call is open: its allow is refused, and nothing is signed", async () => {
  for (const next of ["quick", "passwordElsewhere"] as const) {
    const box = new Box({ locked: true });
    await box.seed();
    const a = box.ask("get", getWire("preferred"));
    await reached(() => box.calls().length === 1, "the locked call");
    const w = box.windows[0]!;
    box.session = box.opened(true, w.mark);
    w.calls[0]!.answer({ kind: "unlocked" });
    await reached(() => w.calls.length === 2, "the request's own call");
    assert.equal(w.calls[1]!.call.verify, false, "verified by the unlock in this prompt");
    box.session = null;
    box.session = next === "quick" ? box.opened(false, null) : box.opened(true, { page: "popup" });
    w.calls[1]!.answer({ kind: "allow", choice: w.calls[1]!.call.candidates[0]?.ref });
    await reached(() => a.port.posted.length === 1, "the request is answered");
    assert.deepEqual(a.port.posted[0], NOT_ALLOWED, `${next}: refused, nothing signed under another session`);
  }
});

// The real prompt window's rule, as background.ts uses it: unlockTypedIn notes where the master password that opened a
// session was typed (from the browser-set sender of the unlock message), and typedInWindow is the window's unlockedHere
// for the window id it opened.
const EXT_BASE = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";
const EXT_ORIGIN = EXT_BASE.slice(0, -1);
const PROMPT_PAGE = `${EXT_BASE}passkey-prompt.html`;
const OWN_WINDOW = 41;
const UNLOCK_SENDERS = {
  thisWindowsPrompt: { url: PROMPT_PAGE, origin: EXT_ORIGIN, tab: { windowId: OWN_WINDOW } },
  popup: { url: `${EXT_BASE}popup.html`, origin: EXT_ORIGIN },
  otherPageOfOursInThisWindow: { url: `${EXT_BASE}options.html`, origin: EXT_ORIGIN, tab: { windowId: OWN_WINDOW } },
  otherWindowsPrompt: { url: PROMPT_PAGE, origin: EXT_ORIGIN, tab: { windowId: OWN_WINDOW + 1 } },
  webPageNamingThePrompt: { url: PROMPT_PAGE, origin: "https://login.example.com", tab: { windowId: OWN_WINDOW } },
} as const;

// PROVES: with the real window's rule (unlockTypedIn and typedInWindow, the pair background.ts's note and window use)
//   driving the worker's own check, bound to the session's number: a master-password unlock sent by the passkey
//   prompt page of this request's own window is its verification (the own call asks no more, the credential says
//   verified). One sent by the popup, by another page of ours in the same window, by the prompt page of another
//   window, or by a web page naming the prompt page's address, is not: the own call asks for the master password, and
//   an allow without it signs nothing. And the unlock typed in this window counts for its own session only: after a
//   lock and another unlock typed there, the open call's allow is refused.
//   The note is the password's own, for the session its own attempt opened (UnlockNotes, kept as background.ts keeps
//   it: sent at the unlock message, read at the install of the session that attempt opened): a master password typed
//   in the popup whose two-step code came from this window's prompt is not this request's verification, nor is a
//   prompt unlock that failed or came late after a popup unlock opened the session; a password and code both typed in
//   this window's prompt is (control).
// New code (no earlier form): no red-first owed.
test("the real window's rule: only an unlock typed in this window's own prompt page verifies this request", async () => {
  const here = (by: unknown): boolean => typedInWindow(by, OWN_WINDOW);
  /** A locked request; the session opened meanwhile carries the note [by]; the own call verifies or asks again. */
  async function ownCallAfterUnlock(where: string, by: unknown, counts: boolean): Promise<void> {
    const box = new Box({ locked: true, here });
    await box.seed();
    const a = box.ask("get", getWire("preferred"));
    await reached(() => box.calls().length === 1, `${where}: the locked call`);
    const w = box.windows[0]!;
    assert.equal(w.calls[0]!.call.locked, true);
    box.session = box.opened(true, by);
    w.calls[0]!.answer({ kind: "unlocked" });
    await reached(() => w.calls.length === 2, `${where}: the request's own call`);
    const own = w.calls[1]!;
    assert.equal(own.call.verify, !counts, `${where}: ${counts ? "this request's verification" : "not this request's verification"}`);
    own.answer({ kind: "allow", choice: own.call.candidates[0]?.ref });
    if (counts) {
      await reached(() => a.port.posted.length === 1, `${where}: the request is answered`);
      assert.equal(a.port.posted[0].outcome, "credential", `${where}: the allow signs`);
      assert.equal(uvOf(a.port.posted[0].credential), true, `${where}: verified by the unlock typed in this prompt`);
    } else {
      await reached(() => w.calls.length === 3, `${where}: asked again for the master password`);
      assert.deepEqual(a.port.posted, [], `${where}: an allow without the master password signs nothing`);
      w.calls[2]!.answer({ kind: "deny" });
      await reached(() => a.port.posted.length === 1, `${where}: the request is answered`);
      assert.deepEqual(a.port.posted, [{ outcome: "notMine" }], `${where}: deny hands on`);
    }
  }
  for (const [where, sender] of Object.entries(UNLOCK_SENDERS)) await ownCallAfterUnlock(where, unlockTypedIn(sender, EXT_BASE, PROMPT_PAGE), where === "thisWindowsPrompt");
  // The two-step road and a late attempt, through the notes. Attempt numbers are the sign-in attempts' own.
  const PROMPT = unlockTypedIn(UNLOCK_SENDERS.thisWindowsPrompt, EXT_BASE, PROMPT_PAGE);
  const POPUP = unlockTypedIn(UNLOCK_SENDERS.popup, EXT_BASE, PROMPT_PAGE);
  {
    // The password typed in the popup (attempt 7); its two-step code sent from this window's prompt adds no note, and
    // the session the code opens takes attempt 7's.
    const notes = new UnlockNotes();
    notes.sent(7, POPUP);
    await ownCallAfterUnlock("popup password, prompt code", notes.opened(7), false);
  }
  {
    // A popup unlock (attempt 7) opened the session; a prompt unlock sent after it (attempt 8) fails or finds the
    // session open and installs nothing, so the session keeps attempt 7's note.
    const notes = new UnlockNotes();
    notes.sent(7, POPUP);
    const atInstall = notes.opened(7);
    notes.sent(8, PROMPT);
    await ownCallAfterUnlock("a prompt unlock after a popup unlock", atInstall, false);
  }
  {
    // A prompt unlock (attempt 7) overtaken by a popup unlock (attempt 8) before it installed: attempt 7 can no longer
    // note any session, and the session attempt 8 opens is the popup's.
    const notes = new UnlockNotes();
    notes.sent(7, PROMPT);
    notes.sent(8, POPUP);
    assert.equal(notes.opened(7), null, "an overtaken attempt notes nothing");
    await ownCallAfterUnlock("a prompt unlock overtaken by a popup unlock", notes.opened(8), false);
  }
  {
    // Control: the password and the two-step code both typed in this window's prompt.
    const notes = new UnlockNotes();
    notes.sent(7, PROMPT);
    await ownCallAfterUnlock("password and code in this prompt", notes.opened(7), true);
  }
  // Bound to the session: the unlock typed in this window's prompt, then a lock and another unlock typed there while the
  // own call is open. The allow is refused and nothing is signed.
  const box = new Box({ locked: true, here });
  await box.seed();
  const a = box.ask("get", getWire("preferred"));
  await reached(() => box.calls().length === 1, "the locked call");
  const w = box.windows[0]!;
  box.session = box.opened(true, unlockTypedIn(UNLOCK_SENDERS.thisWindowsPrompt, EXT_BASE, PROMPT_PAGE));
  w.calls[0]!.answer({ kind: "unlocked" });
  await reached(() => w.calls.length === 2, "the request's own call");
  assert.equal(w.calls[1]!.call.verify, false, "verified by the unlock in this prompt");
  box.session = null;
  box.session = box.opened(true, unlockTypedIn(UNLOCK_SENDERS.thisWindowsPrompt, EXT_BASE, PROMPT_PAGE));
  w.calls[1]!.answer({ kind: "allow", choice: w.calls[1]!.call.candidates[0]?.ref });
  await reached(() => a.port.posted.length === 1, "the request is answered");
  assert.deepEqual(a.port.posted[0], NOT_ALLOWED, "another session: refused, nothing signed");
  // A window that never opened (no window id) has no unlock typed in it, even from a prompt page with no window.
  assert.equal(typedInWindow(unlockTypedIn({ url: PROMPT_PAGE, origin: EXT_ORIGIN }, EXT_BASE, PROMPT_PAGE), null), false);
  assert.equal(typedInWindow(null, OWN_WINDOW), false, "no note: not typed here");
});

// PROVES: a lock ends every waiting request with NotAllowedError: the one in the prompt (its window is told andvari
//   locked and stays; nothing handed on), one queued behind it, and one still waiting for its port (its port, when it
//   comes, is closed). After the lock the next request gets its own prompt at once.
// RED TODAY: nothing tells the worker of a lock, and the request in the prompt keeps waiting (the first assertion).
test("a lock ends every waiting request with NotAllowedError and closes the open prompt; the next request is served", async () => {
  const box = new Box();
  const a = box.ask("create", createWire(), "doc-1", 5);
  await reached(() => box.calls().length === 1, "the first request's prompt");
  const b = box.ask("create", createWire(), "doc-2", 6);
  const c = box.ask("create", createWire(), "doc-3", 7, false);
  await calm();
  box.session = null;
  (box.worker as unknown as { locked?: () => void }).locked?.();
  await calm();
  assert.deepEqual(a.port.posted, [NOT_ALLOWED], "the request in the prompt is refused");
  assert.equal(box.windows[0]!.closed, false, "nothing handed on");
  assert.deepEqual(box.windows[0]!.ends, ["locked"], "it is told andvari locked");
  assert.deepEqual(b.port.posted, [NOT_ALLOWED], "the queued request is refused");
  c.connect();
  await calm();
  assert.equal(c.port.dropped, true, "the port of a request the lock ended is closed when it comes");
  assert.equal(box.calls().length, 1, "no prompt for the requests the lock ended");
  box.session = box.opened(true, null);
  const d = box.ask("create", createWire(), "doc-4", 8);
  await reached(() => box.calls().length === 2, "the next request gets its prompt");
  box.calls()[1]!.answer({ kind: "deny" });
  await reached(() => d.port.posted.length === 1, "and its answer");
});

// PROVES: a request's own time running out refuses the page with NotAllowedError, tells its window the site stopped
//   waiting and closes it (nothing handed on), and ends the request: the next request's prompt opens without waiting
//   for anyone to answer or close the first window.
// RED TODAY: the worker keeps waiting for the first window, so the next request gets no prompt (the first assertion).
test("a request's own time running out ends it: refused, its window told and closed, and the next request's prompt opens", async () => {
  const box = new Box();
  const a = box.ask("create", createWire(), "doc-1", 5);
  await reached(() => box.calls().length === 1, "the first request's prompt");
  const b = box.ask("create", createWire(), "doc-2", 6);
  await calm();
  run(a.deadline);
  await calm();
  assert.equal(box.calls().length, 2, "the next request's prompt opens");
  assert.deepEqual(a.port.posted, [NOT_ALLOWED], "the page is refused");
  assert.deepEqual(box.windows[0]!.ends, ["siteGone"], "its window is told the site stopped waiting");
  assert.equal(box.windows[0]!.closed, false, "and closed, nothing handed on");
  box.calls()[1]!.answer({ kind: "deny" });
  await reached(() => b.port.posted.length === 1, "the next request is answered");
});

// PROVES: once the allowed passkey is with the server, the request's own time no longer runs: the site gets the
//   passkey the server took (here, one that replaced the held one), and the window says replaced.
// RED TODAY: the time runs out during the save and refuses the page while the server replaces the passkey (the
//   first assertion).
test("a passkey with the server is never refused by the request's own time: the site gets what the server took", async () => {
  const box = new Box();
  box.holdSaves = true;
  const a = box.ask("create", createWire());
  await reached(() => box.calls().length === 1, "the prompt");
  box.calls()[0]!.answer({ kind: "allow", choice: null });
  await reached(() => box.saves.length === 1, "the passkey is with the server");
  run(a.deadline);
  await calm();
  box.saves[0]!.answer("replaced");
  await reached(() => a.port.posted.length === 1, "the site is answered");
  assert.equal(a.port.posted[0].outcome, "credential", "the site gets the passkey the server took");
  assert.deepEqual(box.windows[0]!.ends, ["replaced"], "the window says replaced");
});

// PROVES: a page that leaves while its passkey is with the server: the server keeps it, the page gets nothing, and the
//   window is told, saying whether the new passkey replaced one (savedSiteGone, replacedSiteGone).
// RED TODAY: the worker says nothing at all once the page left (the first assertion).
test("a page that leaves while its passkey is with the server: the window is told, and whether it replaced one", async () => {
  for (const result of ["replaced", "saved"] as const) {
    const box = new Box();
    box.holdSaves = true;
    const a = box.ask("create", createWire());
    await reached(() => box.calls().length === 1, "the prompt");
    box.calls()[0]!.answer({ kind: "allow", choice: null });
    await reached(() => box.saves.length === 1, "the passkey is with the server");
    a.port.close();
    await calm();
    box.saves[0]!.answer(result);
    await calm();
    assert.deepEqual(box.windows[0]!.ends, [`${result}SiteGone`], `${result}: the window is told the site stopped waiting`);
    assert.deepEqual(a.port.posted, [], `${result}: the page that left gets nothing`);
    assert.equal(box.windows[0]!.closed, false, `${result}: the window is let go, nothing handed on`);
  }
});

// PROVES: a save whose outcome andvari cannot tell (its answer was lost): the site is refused with NotAllowedError and
//   gets no passkey, and the window is told andvari cannot tell (cannotTell), never saved.
test("a save andvari cannot tell the outcome of: the site is refused, and the window is told so", async () => {
  const box = new Box();
  box.saveResult = "cannotTell";
  const a = box.ask("create", createWire());
  await reached(() => box.calls().length === 1, "the prompt");
  box.calls()[0]!.answer({ kind: "allow", choice: null });
  await reached(() => a.port.posted.length === 1, "the site is answered");
  assert.deepEqual(a.port.posted, [NOT_ALLOWED], "the site is refused");
  assert.deepEqual(box.windows[0]!.ends, ["cannotTell"], "the window is told andvari cannot tell");
});

// PROVES (a pin): a lock while the allowed passkey is with the server does not end that request; once the server took
//   it, the site gets it and the window says saved.
test("a lock while the passkey is with the server leaves that request to the server's answer, and the site gets it", async () => {
  const box = new Box();
  box.holdSaves = true;
  const a = box.ask("create", createWire());
  await reached(() => box.calls().length === 1, "the prompt");
  box.calls()[0]!.answer({ kind: "allow", choice: null });
  await reached(() => box.saves.length === 1, "the passkey is with the server");
  box.session = null;
  box.worker.locked();
  await calm();
  assert.deepEqual(a.port.posted, [], "the lock does not end the request whose passkey is with the server");
  box.saves[0]!.answer("saved");
  await reached(() => a.port.posted.length === 1, "the site is answered");
  assert.equal(a.port.posted[0].outcome, "credential", "the site gets the passkey the server took");
  assert.deepEqual(box.windows[0]!.ends, ["saved"], "the window says saved");
});

// PROVES (a pin): the check right before the send. The page leaving, a lock, or a new session that lands after the
//   allow's own checks, while the new passkey is made: nothing is sent to the server. A page that left gets nothing;
//   after a lock or in another session the site is refused.
test("the page leaving, a lock or a new session while the passkey is made: nothing is sent", async () => {
  for (const what of ["page leaves", "lock", "new session"] as const) {
    const box = new Box();
    const a = box.ask("create", createWire());
    await reached(() => box.calls().length === 1, `${what}: the prompt`);
    // The second read of the vault's passkeys is the one handed to the make, after the allow's checks.
    box.onHeld = (n) => {
      if (n !== 2) return;
      if (what === "page leaves") a.port.close();
      else if (what === "lock") {
        box.session = null;
        box.worker.locked();
      } else box.session = box.opened(true, null);
    };
    box.calls()[0]!.answer({ kind: "allow", choice: null });
    await reached(() => box.heldReads >= 2, `${what}: the passkey is made`);
    await calm();
    assert.equal(box.saves.length, 0, `${what}: nothing is sent to the server`);
    assert.deepEqual(a.port.posted, what === "page leaves" ? [] : [NOT_ALLOWED], `${what}: the site's answer`);
  }
});
