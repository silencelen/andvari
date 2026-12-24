// node --test. A new passkey takes the place of the one a login holds, while the server marks that login: another device's
// save had replaced a version of it. Before its save takes the mark off, andvari reads the login's history, and a pull that
// comes meanwhile lists the login anew. The next sign-in at that site has to use the passkey the site was given: it
// knows no other one any more.
// The REAL page script, relay and worker, through testing/pkxrig.ts.
import "./testing/pkxon.ts";
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { reached, settle } from "./testing/bgharness.ts";
import { PkxRig, createOptions, getOptions, gotCredential, rand, siteReads } from "./testing/pkxrig.ts";

for (const pulled of [true, false]) {
  // Would catch: the new passkey written into the list that the pull has just replaced.
  test(`${pulled ? "" : "control: "}a passkey is replaced in a login that the server marked${pulled ? ", and a pull comes while andvari reads that login's history" : ""}: the next sign-in there uses the new one`, async () => {
    const userHandle = rand(16);
    const rig: any = await PkxRig.make({ passkeys: [{ rpId: "example.com", userName: "sam@example.com", userHandle }] });
    try {
      const row = rig.acct.items.find((i: any) => i.itemId === rig.seeded[0].itemId);
      const below = { rev: row.rev, blob: row.blob, formatVersion: row.formatVersion, archivedAt: Date.now() };
      Object.assign(row, { rev: ++rig.acct.rev, conflict: true });
      await rig.w.alarm("resync");
      await settle(80);
      let asked = false;
      let release!: () => void;
      const released = new Promise<void>((r) => (release = r));
      const inner = rig.server.override;
      rig.server.override = (method: string, path: string, ...rest: unknown[]) => {
        if (method !== "GET" || path !== `/api/v1/items/${row.itemId}/versions`) return inner(method, path, ...rest);
        asked = true;
        return released.then(() => new Response(JSON.stringify({ itemId: row.itemId, versions: [below] }), { status: 200, headers: { "content-type": "application/json" } }));
      };
      const f = await rig.frame({ url: "https://login.example.com/join" });
      const c = f.call("create", createOptions({ rpId: "example.com", userName: "sam@example.com", userId: userHandle }));
      (await rig.desk.nth(1, "andvari's prompt for the create")).answer({ kind: "allow", choice: null });
      await reached(() => asked, "rig: andvari reads the login's history");
      if (pulled) await rig.w.alarm("resync");
      await settle(80);
      release();
      await reached(() => c.settled, "the site is answered");
      assert.ok(gotCredential(c), `the site gets its passkey: ${c.how} ${String(c.error?.name ?? "")}`);
      const id = siteReads(c.value).id;
      assert.ok(rig.serverHolds(id), "rig: the server holds it");
      const signIn = f.call("get", getOptions({ rpId: "example.com" }));
      const p = await rig.desk.nth(2, "andvari's prompt for the sign-in");
      p.answer({ kind: "allow", choice: p.call.candidates[0]?.ref });
      await reached(() => signIn.settled, "the sign-in is answered");
      assert.equal(siteReads(signIn.value).id, id);
    } finally {
      rig.close();
    }
  });
}
