// The first key of a shared vault waits, as on the web, for a complete read of its log that began after this browser
// first saw the account's accept: a state verified before the accept, or a read refused or unreachable since, opens
// nothing.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { AcceptWaits } from "./acceptwait.ts";
import type { VaultState } from "./vaultlogchain.ts";

const V = "11111111-1111-4111-8111-111111111111";
const ME = "22222222-2222-4222-8222-222222222222";
const OWNER = "33333333-3333-4333-8333-333333333333";
const state = (o: { owner?: string; member?: boolean; addSeq?: number } = {}): VaultState =>
  ({
    vaultId: V,
    owner: o.owner ?? OWNER,
    members: o.member === false ? {} : { [ME]: { role: "writer", addSeq: o.addSeq ?? 1 } },
    latestAdds: o.member === false ? {} : { [ME]: { seq: o.addSeq ?? 1 } },
  }) as unknown as VaultState;
const accept = { addSeq: 1, decision: "accept" as const };

test("a state verified before the accept opens nothing until a read begun after the accept completes", () => {
  const a = new AcceptWaits();
  // A complete read before this browser saw the accept.
  a.completed(V, a.begin());
  a.sight(V, accept);
  assert.equal(a.waits(V, state(), ME, accept), true, "the earlier read does not count");
  // A read that begun after the sight and did not complete (refused, unreachable, read in part) counts for nothing.
  a.begin();
  assert.equal(a.waits(V, state(), ME, accept), true);
  // A read begun after the sight completes: the wait ends.
  a.completed(V, a.begin());
  assert.equal(a.waits(V, state(), ME, accept), false);
});

test("a read begun before the sight that completes after it does not end the wait", () => {
  const a = new AcceptWaits();
  const begun = a.begin();
  a.sight(V, accept);
  a.completed(V, begun);
  assert.equal(a.waits(V, state(), ME, accept), true);
});

test("the sight is noted at the first judgement that finds the accept, and the read after it counts", () => {
  const a = new AcceptWaits();
  assert.equal(a.waits(V, state(), ME, accept), true);
  a.completed(V, a.begin());
  assert.equal(a.waits(V, state(), ME, accept), false);
});

test("an accept of a newer add waits again for a read of its own", () => {
  const a = new AcceptWaits();
  a.sight(V, accept);
  a.completed(V, a.begin());
  assert.equal(a.waits(V, state(), ME, accept), false);
  const again = { addSeq: 4, decision: "accept" as const };
  assert.equal(a.waits(V, state({ addSeq: 4 }), ME, again), true);
  a.completed(V, a.begin());
  assert.equal(a.waits(V, state({ addSeq: 4 }), ME, again), false);
});

test("no wait where the web has none: the owner, a non-member, no accept or one of another add (the rule refuses those)", () => {
  const a = new AcceptWaits();
  assert.equal(a.waits(V, state({ owner: ME }), ME, accept), false);
  assert.equal(a.waits(V, state({ member: false }), ME, accept), false);
  assert.equal(a.waits(V, state(), ME, null), false);
  assert.equal(a.waits(V, state(), ME, { addSeq: 1, decision: "decline" }), false);
  assert.equal(a.waits(V, state({ addSeq: 2 }), ME, accept), false);
});

test("a decline forgets the sight: an accept after it waits for a read after it", () => {
  const a = new AcceptWaits();
  a.sight(V, accept);
  a.completed(V, a.begin());
  a.sight(V, { addSeq: 1, decision: "decline" });
  assert.equal(a.waits(V, state(), ME, accept), true);
});
