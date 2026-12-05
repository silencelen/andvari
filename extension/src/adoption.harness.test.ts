// A shared vault's key in the real worker: taken at unlock only after the card and the wake's log read, from the
// state held as verified; judged again at each resync after its pull, and after a worker restart before a key from
// the session's snapshot is used.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { originKeyFor } from "./serverurl.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const SITE = "https://shop.example";
const login = (name: string) => ({ type: "login", name, login: { username: name, password: `${name}-pw`, uris: [SITE] } });
type W = { popup(m: unknown): Promise<Record<string, unknown>>; alarm(n: string): Promise<void> };
type Acct = { userId: string; personalVaultId: string; addSharedVault(o?: object): string; addItem(v: string, d: unknown): string; addLogEntry(v: string, kind: string, role?: string): void };
const names = async (w: W): Promise<string[]> => ((await w.popup({ type: "allItems" })).items as { name: string }[]).map((i) => i.name).sort();
const LOG = /\/api\/v1\/vaults\/[0-9a-f-]{36}\/log/;

async function sharedWorld() {
  let v = "";
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      v = acct.addSharedVault();
      acct.addItem(acct.personalVaultId, login("own"));
      acct.addItem(v, login("shared"));
    },
  });
  await settle(80);
  return { ...made, acct: made.acct as Acct, w: made.w as W, v };
}

test("at unlock the shared vault opens after the card and its log's read, from the verified state", async () => {
  const { world, w } = await sharedWorld();
  assert.deepEqual(await names(w), ["own", "shared"]);
  const dialed: string[] = world.dialed();
  const card = dialed.findIndex((l) => l.includes("/api/v1/instance"));
  const log = dialed.findIndex((l) => LOG.test(l));
  assert.ok(card > -1 && log > card, "the card is read before the log");
});

test("a vault whose log is not served opens nothing, although its wrap and its records are in order", async () => {
  const made = await signedInWorld({
    setup: ({ acct, server }: { acct: Acct; server: { override: unknown } }) => {
      const v = acct.addSharedVault();
      acct.addItem(acct.personalVaultId, login("own"));
      acct.addItem(v, login("shared"));
      server.override = (_m: string, path: string) => (LOG.test(path) ? new Response("{}", { status: 404 }) : null);
    },
  });
  await settle(80);
  assert.deepEqual(await names(made.w as W), ["own"]);
});

test("removed in the verified log: the held key is dropped at the next resync and its items go", async () => {
  const { acct, w, v } = await sharedWorld();
  acct.addLogEntry(v, "remove");
  await w.alarm("resync");
  await settle(80);
  assert.deepEqual(await names(w), ["own"]);
});

test("a key from the session's snapshot is not used after the vault's held log turned failed", async () => {
  const { world, server, acct, v } = await sharedWorld();
  const name = vaultLogRecordName(originKeyFor((server as { origin: string }).origin), acct.userId, v);
  const rec = world.trusted().get(name) as Record<string, unknown>;
  assert.ok(rec, "the log is held");
  world.trusted().set(name, { ...rec, flag: "failed:bad_signature" });
  const next = (await world.start()) as W;
  assert.deepEqual(await names(next), ["own"], "the restored session shows none of the vault's items");
});

test("a key from the session's snapshot is kept while the held log still verifies", async () => {
  const { world } = await sharedWorld();
  const next = (await world.start()) as W;
  assert.deepEqual(await names(next), ["own", "shared"]);
});

test("the role comes from the verified state, never from the served grant row", () => {
  const bg = readFileSync(new URL("./background.ts", import.meta.url), "utf-8");
  assert.ok(!bg.includes("session.vaultRoles.set(g.vaultId, g.role)"), "no role from a served row");
});
