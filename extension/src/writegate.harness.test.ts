// node --test. The one write gate, in the real worker (testing/bgharness.ts): a shared vault is written only as the web
// would write it (a verified log, owner or writer in its state, no deletion, a key that works and is not read-only),
// every write to it carries its verified head inside the seal, and a vault the gate refuses gets nothing.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld, utf8 } from "./testing/bgharness.ts";
import { adItem, fromB64, open, seal, toB64 } from "./crypto.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import { originKeyFor } from "./serverurl.ts";
import { frameHash } from "./statement.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const SITE = "https://shop.example";
const PAN = "4242424242424242";
const CODE_URI = "otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP";

type Msg = { type: string; [k: string]: unknown };
type W = { popup(m: Msg): Promise<any>; page(m: Msg, tab: number, origin: string): Promise<any>; alarm(n: string): Promise<void> };
type Mutation = { mutationId: string; itemId: string; vaultId: string; item: { formatVersion: number; blob: string } };
type Acct = {
  email: string;
  password: string;
  userId: string;
  personalVaultId: string;
  vaultKeys: Map<string, Uint8Array>;
  logs: Map<string, Uint8Array[]>;
  addSharedVault(o?: object): string;
  addLogEntry(v: string, kind: string, role?: string): void;
  addItem(v: string, d: unknown, fv?: number): string;
};
type Srv = { origin: string; pushes: { mutations: Mutation[] }[]; override: ((m: string, p: string, body: any) => Response | null) | null };

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const login = (name: string) => ({ type: "login", name, login: { username: name, password: `${name}-pw`, uris: [SITE] } });

async function teamWorld(opts: { role?: string; demoted?: boolean } = {}) {
  let v = "";
  const ids: Record<string, string> = {};
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      v = acct.addSharedVault({ role: opts.role ?? "writer" });
      // The grant row still says what it said; the verified log says reader.
      if (opts.demoted === true) acct.addLogEntry(v, "role", "reader");
      ids.own = acct.addItem(acct.personalVaultId, login("own"));
      ids.team = acct.addItem(v, login("team"));
      ids.card = acct.addItem(v, { type: "card", name: "Team card", card: { number: PAN, expMonth: "01", expYear: "2030", cardholderName: "ALICE A" } }, 2);
    },
  });
  await settle(80);
  const acct = made.acct as unknown as Acct;
  const server = made.server as unknown as Srv;
  const world = made.world as unknown as { tabs: Map<number, unknown>; trusted(): Map<string, unknown> };
  const sentFrom = (n: number): Mutation[] => server.pushes.slice(n).flatMap((p) => p.mutations);
  const opened = (m: Mutation): any => JSON.parse(new TextDecoder().decode(open(acct.vaultKeys.get(m.vaultId)!, fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion))));
  const head = () => {
    const frames = acct.logs.get(v)!;
    return { seq: frames.length - 1, hash: frameHash(frames[frames.length - 1]!) };
  };
  const recordName = vaultLogRecordName(originKeyFor(server.origin), acct.userId, v);
  /** The held log's flag set to [flag], as a later read would leave it, with no settle after it. */
  const standAs = (flag: string) => {
    const rec = world.trusted().get(recordName) as Record<string, unknown>;
    assert.ok(rec !== undefined, "the vault's log is held");
    world.trusted().set(recordName, { ...rec, flag });
  };
  return { w: made.w as unknown as W, acct, server, world, v, ids, sentFrom, opened, head, standAs, recordName };
}

const listedReadOnly = async (w: W, itemId: string): Promise<boolean> => ((await w.popup({ type: "allItems" })).items as { itemId: string; readOnly: boolean }[]).find((i) => i.itemId === itemId)!.readOnly;

// ---- written, carrying the head ----

test("a writer on a verified log: a changed password is offered as an Update naming the vault, and written where the login lives, carrying the head", async () => {
  const { w, v, ids, server, sentFrom, opened, head } = await teamWorld();
  assert.equal(await listedReadOnly(w, ids.team!), false, "the shared login is writable here");
  const n = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
  assert.equal(caught.pending?.updatesItemId, ids.team, "an Update of the shared login");
  assert.equal(caught.pending?.vaultShared, false, "an Update offer, not the notice");
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending?.offerSeq }, 4, SITE)).ok, true);
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[v, ids.team]], "written in the shared vault, where it lives");
  const doc = opened(sent[0]!);
  assert.equal(doc.login.password, "team-n2");
  assert.deepEqual(doc.logHead, head(), "the write carries the vault's verified head, inside the seal");
});

test("a writer's card in a verified shared vault: the card's update is written there, carrying the head", async () => {
  const { w, world, v, ids, server, sentFrom, opened, head } = await teamWorld();
  world.tabs.set(7, { id: 7, url: `${SITE}/checkout`, active: true });
  const cap = await w.page({ type: "captureCard", fields: { number: PAN, expMonth: "12", expYear: "2031", cardholderName: "ALICE A" } }, 7, SITE);
  assert.equal(cap.pending?.updatesItemId, ids.card, "the shared card is the update target");
  const n = server.pushes.length;
  assert.equal((await w.page({ type: "resolvePendingCardSave", action: "save" }, 7, SITE)).ok, true);
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[v, ids.card]]);
  const doc = opened(sent[0]!);
  assert.equal(doc.card.expYear, "2031");
  assert.deepEqual(doc.logHead, head());
});

test("a writer's login in a verified shared vault: a one-time code added is written there, carrying the head", async () => {
  const { w, v, ids, server, sentFrom, opened, head } = await teamWorld();
  const n = server.pushes.length;
  assert.equal((await w.popup({ type: "setTotp", itemId: ids.team, totp: CODE_URI })).ok, true);
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[v, ids.team]]);
  const doc = opened(sent[0]!);
  assert.ok(String(doc.login.totp).includes("JBSWY3DPEHPK3PXP"));
  assert.deepEqual(doc.logHead, head());
});

test("a writer's login in a verified shared vault: a site linked to it is written there, carrying the head", async () => {
  const { w, v, ids, server, sentFrom, opened, head } = await teamWorld();
  const n = server.pushes.length;
  assert.equal((await w.popup({ type: "linkUri", itemId: ids.team, host: "other.example" })).ok, true);
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[v, ids.team]]);
  const doc = opened(sent[0]!);
  assert.ok((doc.login.uris as string[]).some((u) => u.includes("other.example")));
  assert.deepEqual(doc.logHead, head());
});

test("a save that clashes in a shared vault: the other version's copy goes into that same vault, as the web puts it, carrying the head", async () => {
  const { w, acct, v, ids, server, opened, head } = await teamWorld();
  const elsewhere = { type: "login", name: "team", login: { username: "team", password: "team-e2", uris: [SITE] } };
  const serverItem = { itemId: ids.team, vaultId: v, rev: 6, deleted: false, formatVersion: 1, updatedAt: Date.UTC(2026, 10, 30, 12), blob: toB64(seal(acct.vaultKeys.get(v)!, utf8(JSON.stringify(elsewhere)), adItem(v, ids.team!, 1))) };
  const writes: Mutation[] = [];
  let clashed = false;
  server.override = (m, p, body) => {
    if (m !== "POST" || p !== "/api/v1/sync/push") return null;
    writes.push(...body.mutations);
    if (clashed) return null;
    clashed = true;
    return json(200, { rev: 7, results: body.mutations.map((x: Mutation) => ({ mutationId: x.mutationId, status: "conflict", newItemRev: 7, serverItem })) });
  };
  await w.page({ type: "capturedCredential", username: "team", password: "team-n3" }, 4, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE)).ok, true);
  assert.deepEqual(writes.map((x) => [x.vaultId, x.itemId]), [[v, ids.team], [v, conflictCopyId(ids.team!, 7)]], "the login, then the copy, both in the shared vault");
  const copy = opened(writes[1]!);
  assert.equal(copy.login.password, "team-e2");
  assert.deepEqual(copy.logHead, head());
});

// ---- the personal vault: its own road, unchanged ----

test("the personal vault: a new login and an update land there as before, with no head", async () => {
  const { w, acct, ids, server, sentFrom, opened } = await teamWorld();
  let n = server.pushes.length;
  assert.equal((await w.page({ type: "capturedCredential", username: "own", password: "own-n2" }, 4, SITE)).pending?.updatesItemId, ids.own);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE)).ok, true);
  let sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[acct.personalVaultId, ids.own]]);
  assert.equal("logHead" in opened(sent[0]!), false);
  n = server.pushes.length;
  assert.equal((await w.page({ type: "capturedCredential", username: "fresh", password: "frsh-p1" }, 5, SITE)).pending?.updatesItemId, null);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 5, SITE)).pending?.offerSeq }, 5, SITE)).ok, true);
  sent = sentFrom(n);
  assert.equal(sent.length, 1);
  assert.equal(sent[0]!.vaultId, acct.personalVaultId, "a new login still goes to the personal vault");
  assert.equal("logHead" in opened(sent[0]!), false);
});

// ---- refused ----

async function refusedEverywhere(t: Awaited<ReturnType<typeof teamWorld>>): Promise<void> {
  const { w, world, v, ids, server, sentFrom } = t;
  assert.equal(await listedReadOnly(w, ids.team!), true, "listed read-only");
  const n = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
  assert.equal(caught.pending?.vaultShared, true, "the notice, not an Update");
  const saved = await w.page({ type: "resolvePendingSave", action: "save" }, 4, SITE);
  assert.equal(saved.code, "shared_vault");
  assert.equal((await w.popup({ type: "setTotp", itemId: ids.team, totp: CODE_URI })).code, "read_only");
  assert.deepEqual(await w.popup({ type: "linkUri", itemId: ids.team, host: "other.example" }), { ok: false, error: "read-only vault" });
  world.tabs.set(7, { id: 7, url: `${SITE}/checkout`, active: true });
  const cap = await w.page({ type: "captureCard", fields: { number: PAN, expMonth: "12", expYear: "2031", cardholderName: "ALICE A" } }, 7, SITE);
  assert.equal(cap.pending?.updatesItemId, undefined, "the shared card is no update target");
  await w.page({ type: "resolvePendingCardSave", action: "save" }, 7, SITE);
  assert.ok(sentFrom(n).every((m) => m.vaultId !== v), "nothing reached the shared vault");
}

test("a reader is refused on every write path", async () => {
  await refusedEverywhere(await teamWorld({ role: "reader" }));
});

test("a served grant row saying writer while the verified state says reader is refused on every write path", async () => {
  await refusedEverywhere(await teamWorld({ demoted: true }));
});

for (const flag of ["failed:bad_signature", "frozen:2", "withheld:2"]) {
  test(`a standing that turns ${flag.split(":")[0]} between the offer and the press: the press refuses`, async () => {
    const t = await teamWorld();
    const n = t.server.pushes.length;
    const caught = await t.w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
    assert.equal(caught.pending?.vaultShared, false, "offered as an Update while the log stood verified");
    t.standAs(flag);
    const saved = await t.w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending?.offerSeq }, 4, SITE);
    assert.equal(saved.ok, false);
    assert.equal(saved.code, "shared_vault");
    assert.deepEqual(t.sentFrom(n), [], "nothing was sent");
  });
}

test("a held log that is gone (unknown) between the offer and the press: the press refuses", async () => {
  const t = await teamWorld();
  const n = t.server.pushes.length;
  await t.w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
  t.world.trusted().delete(t.recordName);
  const saved = await t.w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await t.w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE);
  assert.equal(saved.code, "shared_vault");
  assert.deepEqual(t.sentFrom(n), []);
});

test("the session replaced (a lock, then a new unlock) while the press asks the gate: nothing is sent", async () => {
  const t = await teamWorld();
  await t.w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
  // The press's own read of the held log waits until the new session stands.
  const hooks = t.world as unknown as { idbHold: ((db: string, op: string, key: unknown) => Promise<void> | null) | null };
  let release: () => void = () => {};
  let asked = false;
  hooks.idbHold = (db, op, key) => {
    if (asked || db !== "andvari-trusted" || op !== "get" || key !== t.recordName) return null;
    asked = true;
    return new Promise<void>((r) => (release = r));
  };
  const n = t.server.pushes.length;
  const press = t.w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await t.w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE);
  for (let i = 0; i < 200 && !asked; i++) await settle(1);
  assert.equal(asked, true, "the press asked the gate on the held log");
  await t.w.popup({ type: "lock" });
  const again = await t.w.popup({ type: "unlock", email: t.acct.email, password: t.acct.password });
  assert.equal(again?.ok, true, "a new session stands");
  await settle(80);
  release();
  const saved = await press;
  assert.equal(saved?.ok, false, "the press under the old session is refused");
  assert.deepEqual(t.sentFrom(n), [], "nothing was sent");
});

test("structural: the conflict copy, which asks no writableItem, is still refused by putItem when the log stopped verifying", async () => {
  const { w, acct, v, ids, server, standAs } = await teamWorld();
  const elsewhere = { type: "login", name: "team", login: { username: "team", password: "team-e2", uris: [SITE] } };
  const serverItem = { itemId: ids.team, vaultId: v, rev: 6, deleted: false, formatVersion: 1, updatedAt: Date.UTC(2026, 10, 30, 12), blob: toB64(seal(acct.vaultKeys.get(v)!, utf8(JSON.stringify(elsewhere)), adItem(v, ids.team!, 1))) };
  const writes: Mutation[] = [];
  server.override = (m, p, body) => {
    if (m !== "POST" || p !== "/api/v1/sync/push") return null;
    writes.push(...body.mutations);
    // The log stops verifying while the save is on the wire.
    standAs("failed:bad_signature");
    return json(200, { rev: 7, results: body.mutations.map((x: Mutation) => ({ mutationId: x.mutationId, status: "conflict", newItemRev: 7, serverItem })) });
  };
  await w.page({ type: "capturedCredential", username: "team", password: "team-n3" }, 4, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE)).ok, true, "the save itself landed");
  assert.deepEqual(writes.map((x) => x.itemId), [ids.team], "no copy was sent into a vault the gate now refuses");
});

// ---- the residual: a delete another app holds ----

test("a delete another app holds is not seen here: the server applies a write in that window; once the delete is in the log nothing more is sent", async () => {
  const { w, acct, v, ids, server, sentFrom } = await teamWorld();
  // Another app has moved everything out and holds the vault's delete, not yet posted: the log shows nothing.
  let n = server.pushes.length;
  await w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, 4, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE)).ok, true, "the server answers applied: said as saved");
  assert.deepEqual(sentFrom(n).map((m) => m.vaultId), [v], "written into the vault being deleted");
  // The delete reaches the log, and the next pull reads it.
  acct.addLogEntry(v, "delete");
  await w.alarm("resync");
  await settle(80);
  n = server.pushes.length;
  assert.equal((await w.popup({ type: "setTotp", itemId: ids.team, totp: CODE_URI })).ok, false);
  await w.page({ type: "capturedCredential", username: "team", password: "team-n4" }, 4, SITE);
  await w.page({ type: "resolvePendingSave", action: "save" }, 4, SITE);
  assert.ok(sentFrom(n).every((m) => m.vaultId !== v), "nothing more reaches the deleted vault");
});
