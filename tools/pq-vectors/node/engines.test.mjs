// Grades every JavaScript engine named by the environment (see engines.mjs) against the
// shared ML-KEM-768 and X25519 vectors. An engine that is not named is reported as skipped.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ekModulusOk, grade, loadEngines, passes, readVectors, resultLines, unhex, withInputChecks } from './engines.mjs';

const v = readVectors();
const { engines, missing } = await loadEngines();

test('the vector file holds the sections every engine reads', () => {
  assert.equal(v.cases.length, 6);
  assert.equal(v.x25519.rows.length, v.cases.length);
  assert.deepEqual(v.accumulated.rows.map((r) => r.iterations), [100, 10000]);
  assert.equal(v.refusals.mlkem.length, 13);
  assert.equal(v.refusals.x25519.length, 7);
  assert.ok(v.refusals.mlkem.every((r) => r.expect === 'refused'));
  assert.ok(Array.isArray(v.combiner));
});

test('the input checks pass every valid case and refuse every refusal row by themselves', () => {
  const accepting = { keygen: () => ({}), encaps: () => ({}), decaps: () => new Uint8Array(32) };
  const checked = withInputChecks(accepting);
  const cases = new Map(v.cases.map((c) => [c.name, c]));
  for (const c of v.cases) {
    assert.ok(ekModulusOk(unhex(c.ek)), c.name);
    checked.keygen(unhex(c.seed));
    checked.encaps(unhex(c.ek), unhex(c.m));
    checked.decaps(unhex(c.ct), unhex(c.dk));
  }
  for (const r of v.refusals.mlkem) {
    const c = cases.get(r.case);
    const attempt =
      r.op === 'keygen'
        ? () => checked.keygen(unhex(r.seed))
        : r.op === 'encaps'
          ? () => checked.encaps(unhex(r.ek ?? c.ek), unhex(r.m ?? c.m))
          : () => checked.decaps(unhex(r.ct ?? c.ct), unhex(r.dk ?? c.dk));
    assert.throws(attempt, undefined, r.name);
  }
});

for (const e of engines) {
  test(`${e.name} ${e.version} computes every value identically`, { timeout: 600_000 }, (t) => {
    const g = grade(e, v);
    for (const line of resultLines(e, g)) t.diagnostic(line);
    assert.deepEqual(g.values.misses, []);
    assert.deepEqual(g.checked.misses, []);
    assert.ok(passes(g));
  });
}

for (const m of missing) {
  test(`engine of ${m}`, { skip: `${m} is not set` }, () => {});
}
