// node --test. A passkey record whose private key is a blank text (empty, white space, or padding with nothing before
// it) cannot sign. A save the worker makes of a login that already holds one (a one-time code added, a site linked)
// drops that dead record and saves the login, every other field kept. No put the worker sends ever carries such a
// record, a conflict copy of a displaced version included. A record with its key, a record with no key or a null key,
// and a value that is no record are written as before. The real background.ts, driven through testing/bgharness.ts;
// what was sent is opened here with the vault's own key.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { signedInWorld } from "./testing/bgharness.ts";
import { adItem, fromB64, open, seal, toB64 } from "./crypto.ts";

const KEY = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgE_PhbalxIB7TzmK4HQbU04-_WjAEjjB3Qdo3fV4axzqhRANCAAR9nOgbIlZQ9pHoepzgaaUkREYx2IWT1lVapWWEkkax3r5B8NIpa0j4FCmAJgfEyrirgjnlGZtxQdxbJRuO2y1e";
const RECORD: Record<string, unknown> = {
  credentialId: "X1yz3kOC7zdKePj0iIWgVA",
  rpId: "example.com",
  rpName: "Example",
  userHandle: "UsDL98hOkjE",
  userName: "sam@example.com",
  userDisplayName: "Sam Example",
  alg: -7,
  privateKey: KEY,
  createdAt: 1764979200000,
};
const CODE_KEY = "JBSWY3DPEHPK3PXP";
const URIS = ["https://example.com/"];
const NOTES = "the spare key is under the pot";

const withKey = (privateKey: unknown): Record<string, unknown> => ({ ...RECORD, privateKey });
const withoutKey = (): Record<string, unknown> => {
  const out = { ...RECORD };
  delete out.privateKey;
  return out;
};
const BLANK: [string, Record<string, unknown>][] = [
  ["an empty key", withKey("")],
  ["a key of one space", withKey(" ")],
  ["a key of a tab and a line break", withKey("\t\n")],
  ["a key of a no-break space", withKey("\u00A0")],
  ["a key of one padding sign", withKey("=")],
  ["a key of two padding signs", withKey("==")],
];
/** No passkey by the shape rule: kept on rewrite exactly as written. */
const KEPT: [string, Record<string, unknown>][] = [
  ["no key at all", withoutKey()],
  ["a null key", withKey(null)],
];

const shedDoc = (passkey: unknown, password = "pw-shed") => ({ type: "login", name: "shed", notes: NOTES, login: { username: "sam", password, uris: URIS, passkey } });

/** An unlocked worker whose personal vault holds one login, "shed", carrying [passkey]; its item id. */
async function shedWorld(passkey: unknown) {
  const made = await signedInWorld({ setup: ({ acct }) => void acct.addItem(acct.personalVaultId, shedDoc(passkey)) });
  const items = (await made.w.popup({ type: "allItems" })).items as { itemId: string; name: string }[];
  const itemId = items.find((i) => i.name === "shed")!.itemId;
  return { ...made, itemId };
}
type Made = Awaited<ReturnType<typeof shedWorld>>;

/** Every put sent to the server, opened with the vault's key. */
function sentDocs(made: Made): { itemId: string; doc: { name: string; notes?: string; login: Record<string, unknown> } }[] {
  const out = [];
  for (const body of made.server.pushes as { mutations: { itemId: string; vaultId: string; item?: { blob: string; formatVersion: number } }[] }[]) {
    for (const m of body.mutations) {
      if (!m.item) continue;
      const plain = open(made.acct.vaultKeys.get(m.vaultId), fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion));
      out.push({ itemId: m.itemId, doc: JSON.parse(new TextDecoder().decode(plain)) });
    }
  }
  return out;
}

const blankKeyed = (login: Record<string, unknown>): boolean => {
  const p = login.passkey as Record<string, unknown> | undefined | null;
  return typeof p === "object" && p !== null && typeof p.privateKey === "string" && /^[\s=]*$/.test(p.privateKey);
};

for (const [what, passkey] of BLANK) {
  test(`a one-time code added to a login whose passkey has ${what}: saved, the dead record dropped, every other field kept`, async () => {
    const made = await shedWorld(passkey);
    const r = await made.w.popup({ type: "setTotp", itemId: made.itemId, totp: CODE_KEY });
    assert.deepEqual(r, { ok: true }, JSON.stringify(r));
    const sent = sentDocs(made);
    assert.equal(sent.length, 1, "one put was sent");
    const { doc } = sent[0]!;
    assert.equal("passkey" in doc.login, false, "the sent login has no passkey field");
    assert.ok(typeof doc.login.totp === "string" && doc.login.totp !== "", "the code key was saved");
    assert.deepEqual(
      { name: doc.name, notes: doc.notes, username: doc.login.username, password: doc.login.password, uris: doc.login.uris },
      { name: "shed", notes: NOTES, username: "sam", password: "pw-shed", uris: URIS },
    );
  });
}

test("a site linked to a login whose passkey has an empty key: saved, the dead record dropped, every other field kept", async () => {
  const made = await shedWorld(withKey(""));
  const r = await made.w.popup({ type: "linkUri", itemId: made.itemId, host: "login.example.com" });
  assert.equal(r?.ok, true, JSON.stringify(r));
  const sent = sentDocs(made);
  assert.equal(sent.length, 1, "one put was sent");
  const { doc } = sent[0]!;
  assert.equal("passkey" in doc.login, false, "the sent login has no passkey field");
  assert.equal((doc.login.uris as string[]).length, 2, "the site was linked");
  assert.deepEqual({ notes: doc.notes, password: doc.login.password }, { notes: NOTES, password: "pw-shed" });
});

test("a conflict copy of a displaced version holding an empty key never carries that record", async () => {
  const made = await shedWorld(RECORD);
  const v = made.acct.personalVaultId as string;
  const dead = shedDoc(withKey(""), "pw-shed-old");
  const losing = {
    itemId: made.itemId,
    vaultId: v,
    rev: 1,
    createdAt: 0,
    updatedAt: 1764979200000,
    deleted: false,
    conflict: false,
    formatVersion: 1,
    attachmentIds: [],
    blob: toB64(seal(made.acct.vaultKeys.get(v), new TextEncoder().encode(JSON.stringify(dead)), adItem(v, made.itemId, 1))),
  };
  let first = true;
  (made.server as unknown as { override: (m: string, p: string, body?: any) => Response | null }).override = (m, p, body) => {
    if (m !== "POST" || p !== "/api/v1/sync/push") return null;
    made.server.pushes.push(body);
    const conflict = first;
    first = false;
    const results = body.mutations.map((x: { mutationId: string }) =>
      conflict ? { mutationId: x.mutationId, status: "conflict", newItemRev: 9, serverItem: losing } : { mutationId: x.mutationId, status: "applied", newItemRev: 10 },
    );
    return new Response(JSON.stringify({ rev: 10, results }), { status: 200, headers: { "content-type": "application/json" } });
  };
  const r = await made.w.popup({ type: "setTotp", itemId: made.itemId, totp: CODE_KEY });
  assert.deepEqual(r, { ok: true }, "the code was saved: a conflict is a write that landed");
  const sent = sentDocs(made);
  assert.ok(sent.length >= 1, "the code's put was sent");
  assert.deepEqual(sent.filter((s) => blankKeyed(s.doc.login)).map((s) => s.itemId), [], "no put carried a record with an empty key");
  assert.deepEqual(sent[0]!.doc.login.passkey, RECORD, "the code's put kept the login's own passkey whole");
});

test("control: a login whose passkey has its key takes the one-time code, and the record is sent whole", async () => {
  const made = await shedWorld(RECORD);
  assert.deepEqual(await made.w.popup({ type: "setTotp", itemId: made.itemId, totp: CODE_KEY }), { ok: true });
  const sent = sentDocs(made);
  assert.equal(sent.length, 1);
  assert.deepEqual(sent[0]!.doc.login.passkey, RECORD);
});

test("control: a record with no key or a null key, and a value that is no record, travel as written", async () => {
  for (const [what, value] of [...KEPT, ["a string", "X1yz3kOC7zdKePj0iIWgVA"] as [string, unknown], ["an alg that is a string", { ...RECORD, alg: "-7" }] as [string, unknown]]) {
    const made = await shedWorld(value);
    assert.deepEqual(await made.w.popup({ type: "setTotp", itemId: made.itemId, totp: CODE_KEY }), { ok: true }, what);
    const sent = sentDocs(made);
    assert.equal(sent.length, 1, what);
    assert.deepEqual(sent[0]!.doc.login.passkey, value, what);
  }
});
