// node --test. Through the real background.ts (testing/bgharness.ts): each shared vault's log is asked for at unlock
// and at each resync, one vault at a time, never for the personal vault, never while locked, and never before the
// server's identity card verified in this worker life. Forgetting the earlier account removes its held logs at this
// server, and "Forget this server" removes every held log of the server.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { nsKey, originKeyFor } from "./serverurl.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const json = (status: number, b: unknown) => new Response(JSON.stringify(b), { status, headers: { "content-type": "application/json" } });
const LOG = /^\/api\/v1\/vaults\/([0-9a-f-]{36})\/log$/;
type W = { dialed(origin?: string): string[]; trusted(): Map<string, unknown> };
/** The vaults whose log was asked for, in order, from the [from]th request on. */
const logAsks = (world: W, from = 0): string[] => world.dialed().slice(from).map((l) => LOG.exec(l.split(" ")[1]!)?.[1]).filter((x): x is string => x !== undefined);

/** A signed-in world whose account holds two shared vaults; the server's log route answers through [log]. */
async function sharedWorld(log: () => Response | Promise<Response> = () => json(404, { error: "not_found", message: "not_found" })) {
  let shared: string[] = [];
  const t = await signedInWorld({
    setup: ({ server, acct }: { server: { override: unknown }; acct: { addSharedVault(): string } }) => {
      shared = [acct.addSharedVault(), acct.addSharedVault()];
      server.override = (_m: string, path: string) => (LOG.test(path.split("?")[0]!) ? log() : null);
    },
  });
  return { ...t, shared };
}

test("an unlock asks each shared vault's log, one vault at a time, and never the personal vault's", async () => {
  let release = (): void => {};
  const held = new Promise<void>((r) => {
    release = r;
  });
  const { world, acct, shared } = await sharedWorld(() => held.then(() => json(404, { error: "not_found", message: "not_found" })));
  await settle();
  assert.equal(logAsks(world).length, 1, "one vault's page is out; the other waits for it");
  release();
  await settle();
  assert.deepEqual([...logAsks(world)].sort(), [...shared].sort(), "then the other, each once");
  assert.ok(!logAsks(world).includes(acct.personalVaultId), "never the personal vault");
});

test("each resync asks the shared vaults' logs again; a locked session asks none", async () => {
  const { world, w, shared } = await sharedWorld();
  await settle();
  const before = world.dialed().length;
  await w.alarm("resync");
  await settle();
  assert.deepEqual([...logAsks(world, before)].sort(), [...shared].sort());
  await w.popup({ type: "lock" });
  const locked = world.dialed().length;
  await w.alarm("resync");
  await settle();
  const w2 = await world.start(); // a new worker life, still locked
  await w2.alarm("resync");
  await settle();
  assert.deepEqual(logAsks(world, locked), [], "locked: no log request");
});

for (const [what, instance] of [
  ["no card at all (404)", () => json(404, { error: "not_found", message: "not_found" })],
  ["an empty chain", () => json(200, { cards: [] })],
] as const) {
  test(`a card read that finds ${what}: no log request, in this worker life or the next`, async () => {
    const { world, server, w } = await sharedWorld();
    await settle();
    const before = world.dialed().length;
    const s = server as unknown as { override: (m: string, p: string) => Response | null };
    s.override = (_m: string, path: string) => (path === "/api/v1/instance" ? instance() : LOG.test(path.split("?")[0]!) ? json(404, {}) : null);
    await w.alarm("resync");
    await settle();
    const w2 = await world.start(); // the session comes back from its snapshot; the card has not verified in this life
    assert.equal((await w2.popup({ type: "status" })).unlocked, true);
    await w2.alarm("resync");
    await settle();
    assert.deepEqual(logAsks(world, before), [], "the card did not verify: no log request");
  });
}

test("forgetting the earlier account removes its held logs at this server; another account's and another server's are kept", async () => {
  const { world, w, server, acct } = await signedInWorld({
    setup: ({ server: s }: { server: { override: unknown } }) => {
      s.override = (method: string, path: string, body: { refreshToken?: string } | undefined) =>
        method === "POST" && path === "/api/v1/auth/refresh" ? json(200, { accessToken: String(body?.refreshToken).replace(/^rt-/, "at-"), refreshToken: String(body?.refreshToken) }) : null;
    },
  });
  const u = acct as { email: string; password: string; userId: string };
  await w.popup({ type: "lock" });
  const srv = server as unknown as { accounts: unknown[]; addAccount(o: object): { userId: string } };
  srv.accounts.length = 0;
  const v = srv.addAccount({ email: u.email, password: u.password });
  const here = originKeyFor(server.origin);
  const VAULT_A = "a0a0a0a0-0000-4000-8000-00000000000a";
  const VAULT_B = "b0b0b0b0-0000-4000-8000-00000000000b";
  const mine = [vaultLogRecordName(here, u.userId, VAULT_A), vaultLogRecordName(here, u.userId, VAULT_B)];
  const kept = [vaultLogRecordName(here, v.userId, VAULT_A), vaultLogRecordName("fedcba9876543210", u.userId, VAULT_A)];
  for (const name of [...mine, ...kept]) world.trusted().set(name, { v: 1 });
  assert.equal((await w.popup({ type: "unlock", email: u.email, password: u.password })).code, "remade_account");
  assert.deepEqual(await w.popup({ type: "forgetEarlierAccount", email: u.email }), { ok: true });
  for (const name of mine) assert.equal(world.trusted().has(name), false, `removed: ${name}`);
  for (const name of kept) assert.equal(world.trusted().has(name), true, `kept: ${name}`);
});

test("\"Forget this server\" removes every held log of that server and keeps another server's", async () => {
  const { world, w, server, acct } = await signedInWorld();
  const here = originKeyFor(server.origin);
  const VAULT_A = "a0a0a0a0-0000-4000-8000-00000000000a";
  const ours = [vaultLogRecordName(here, acct.userId, VAULT_A), vaultLogRecordName(here, "c0c0c0c0-0000-4000-8000-00000000000c", VAULT_A)];
  const other = vaultLogRecordName("fedcba9876543210", acct.userId, VAULT_A);
  for (const name of [...ours, other]) world.trusted().set(name, { v: 1 });
  assert.equal((await w.popup({ type: "forgetServer" })).ok, true);
  const prefix = nsKey(here, "vaultLog:");
  assert.deepEqual([...world.trusted().keys()].filter((k) => k.startsWith(prefix)), [], "every held log of the server");
  assert.equal(world.trusted().has(other), true, "another server's is kept");
});
