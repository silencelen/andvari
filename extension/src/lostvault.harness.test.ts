// node --test. A new login whose first try lost its answer keeps that try's item id and mutation id only for the vault
// the first try was sent to. The server answers a replayed mutation id from its journal without looking at the vault
// (spec 03 §5), so the same ids sent into another vault would be answered "applied" while the login sits in the first
// vault. A send into another vault (the personal vault instead, or the switch moved on) takes fresh ids: the server
// makes a new item there, and the worker lists and names only the vault it was answered for. The real background.ts,
// driven through testing/bgharness.ts, with the push played by a server that keeps a journal by mutation id.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { originKeyFor } from "./serverurl.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const SITE = "https://shop.example";
const TAB = 4;
const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

type Sent = { mutationId: string; itemId: string; vaultId: string };

/** A shared vault "Team" the person may write in, the switch set to it, and one login caught on [SITE]. */
async function teamWorld() {
  const v: Record<string, string> = {};
  const made: any = await signedInWorld({
    setup: ({ acct }: { acct: any }) => {
      v.team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[v.team, "Team"]]);
    },
  });
  await settle(80);
  const { w, world } = made;
  world.tabs.set(TAB, { id: TAB, url: `${SITE}/login`, active: true });
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.pending?.vaultName, "Team");
  // The press on that banner sends back the number it was drawn with.
  return { ...made, team: v.team!, seq: caught.pending?.offerSeq };
}

/** A push route that stores each new mutation once in the vault it names, answers a replayed id from its journal
 *  whatever vault the replay names, and loses the first answer. */
function journalled(server: { override: unknown }) {
  const journal = new Map<string, unknown>();
  const storedIn = new Map<string, string>();
  const seen: Sent[] = [];
  server.override = (method: string, path: string, body: unknown) => {
    if (method !== "POST" || path !== "/api/v1/sync/push") return null;
    const m = (body as { mutations: Sent[] }).mutations[0]!;
    seen.push({ mutationId: m.mutationId, itemId: m.itemId, vaultId: m.vaultId });
    const done = journal.get(m.mutationId);
    if (done !== undefined) return Promise.resolve(json(200, { rev: 9, results: [done] }));
    const r = { mutationId: m.mutationId, status: "applied", newItemRev: 1 };
    journal.set(m.mutationId, r);
    storedIn.set(m.itemId, m.vaultId);
    if (seen.length === 1) return Promise.reject(new TypeError("Failed to fetch"));
    return Promise.resolve(json(200, { rev: 9, results: [r] }));
  };
  return { seen, storedIn };
}

const listedIds = async (w: any) => (await w.popup({ type: "allItems" })).items.map((i: { itemId: string }) => i.itemId);

test("a lost try to a shared vault, that vault turns refused, saved in the personal vault instead: new ids there, and the toast is true", async () => {
  const { w, acct, server, world, team, seq } = await teamWorld();
  const push = journalled(server);
  const first = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: seq }, TAB, SITE);
  assert.equal(first.code, "cannot_tell");
  assert.equal(push.seen[0]!.vaultId, team);
  // Team turns refused: the next press sends nothing and offers the refused banner.
  const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, team);
  const rec = world.trusted().get(name) as Record<string, unknown>;
  world.trusted().set(name, { ...rec, flag: "frozen:2" });
  const second = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(second.ok, false);
  assert.equal(second.pending?.vaultRefused, true);
  assert.equal(push.seen.length, 1, "nothing sent to a refused vault");
  const third = await w.page({ type: "resolvePendingSave", action: "savePersonal" }, TAB, SITE);
  assert.equal(push.seen.length, 2);
  const [a, b] = push.seen as [Sent, Sent];
  assert.equal(b.vaultId, acct.personalVaultId);
  // On the code before: the first try's ids, which the server answered from its journal (the login stays in Team).
  assert.notEqual(b.mutationId, a.mutationId, "a new mutation id for the personal vault");
  assert.notEqual(b.itemId, a.itemId, "a new item id for the personal vault");
  assert.equal(push.storedIn.get(b.itemId), acct.personalVaultId, "the server holds a login in the personal vault");
  assert.equal(third.ok, true);
  assert.equal(third.savedIn, "Personal");
  const listed = await listedIds(w);
  assert.ok(listed.includes(b.itemId), "the personal login is listed");
  assert.ok(!listed.includes(a.itemId), "the Team copy is not listed as a personal login");
});

test("a lost try to a shared vault, the switch moved to the personal vault, the same login caught again: new ids there", async () => {
  const { w, acct, server, seq } = await teamWorld();
  const push = journalled(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: seq }, TAB, SITE)).code, "cannot_tell");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: acct.personalVaultId })).ok, true);
  const again = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(again.pending?.vaultName, "Personal");
  const saved = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(push.seen.length, 2);
  const [a, b] = push.seen as [Sent, Sent];
  assert.equal(b.vaultId, acct.personalVaultId);
  // On the code before: the first try's ids into another vault.
  assert.notEqual(b.mutationId, a.mutationId);
  assert.notEqual(b.itemId, a.itemId);
  assert.equal(saved.ok, true);
  assert.equal(saved.savedIn, "Personal");
  const listed = await listedIds(w);
  assert.ok(listed.includes(b.itemId));
  assert.ok(!listed.includes(a.itemId));
});

test("a login caught while locked and approved, the worker started again before the unlock: it lands in the default vault", async () => {
  const v: Record<string, string> = {};
  const made: any = await signedInWorld({
    setup: ({ acct }: { acct: any }) => {
      v.team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[v.team, "Team"]]);
    },
  });
  await settle(80);
  const { w, acct, server, world } = made;
  world.tabs.set(TAB, { id: TAB, url: `${SITE}/login`, active: true });
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team, asDefault: true })).ok, true);
  await w.popup({ type: "lock" });
  assert.equal((await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE)).ok, true);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE)).code, "locked");
  const n = server.pushes.length;
  const offered = world.tabMessages.length;
  const w2 = await world.start();
  await settle(40);
  assert.equal((await w2.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  await settle(120);
  const sent = server.pushes.slice(n).flatMap((p: { mutations: Sent[] }) => p.mutations);
  // On the code before: the approved save ran before the worker had read the default back, and went to the personal
  // vault. Now it is aimed at the default: sent there, or, while the gate does not let it in yet, offered again naming it.
  assert.ok(sent.every((m: Sent) => m.vaultId === v.team), "nothing sent to another vault");
  const names = world.tabMessages
    .slice(offered)
    .filter((m: any) => m.tabId === TAB && m.msg?.type === "offerPendingSave")
    .map((m: any) => m.msg.pending?.vaultName);
  assert.ok(sent.length === 1 || names.includes("Team"), "saved in the default, or its banner names it");
});

test("a lost try to a shared vault, tried again into the same vault: the same item under the same ids", async () => {
  const { w, server, team, seq } = await teamWorld();
  const push = journalled(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: seq }, TAB, SITE)).code, "cannot_tell");
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: seq }, TAB, SITE);
  assert.equal(push.seen.length, 2);
  assert.deepEqual(push.seen[1], push.seen[0], "same item id, same mutation id, same vault");
  assert.equal(push.seen[1]!.vaultId, team);
  assert.equal(push.storedIn.size, 1, "the server holds it once");
  assert.equal(saved.ok, true);
  assert.equal(saved.savedIn, "Team");
  assert.deepEqual(await listedIds(w), [push.seen[0]!.itemId]);
});
