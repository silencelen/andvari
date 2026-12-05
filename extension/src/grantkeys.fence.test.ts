// Security review 2026-10, root cause A, branch A6 (DESIGN-A §1.7): source fence. The
// extension takes UVK wraps only; nothing in its key-building path opens a grant seal (v1 `sealedVk` or v2
// `signedGrant`), and no new curve dependency arrives to make that possible. Behaviour: grantkeys.test.ts.
import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const read = (f: string) => readFileSync(new URL(f, import.meta.url), "utf-8");

test("Q8 fence: background.ts never opens a grant seal", () => {
  const bg = read("./background.ts");
  assert.ok(!/\bopenSharedGrant\s*\(/.test(bg), "background.ts must not call openSharedGrant");
  assert.ok(!/\bsealOpen\s*\(/.test(bg), "background.ts must not call sealOpen");
  assert.ok(/const settleSharedKeys = sharedKeySettler<Session>\(\{/.test(bg), "the keys are settled by the settle leaf");
  const from = bg.indexOf("const settleSharedKeys = sharedKeySettler<Session>({");
  const span = bg.slice(from, bg.indexOf("\n});", from));
  assert.ok(span.includes("judgements: heldJudgements"), "the settle's whole span is read");
  assert.ok(!/\badopt\s*:/.test(span), "background.ts passes no adopt of its own: the settle keeps the UVK-wraps-only leaf");
  const settle = read("./sharedsettle.ts");
  assert.ok(!/\bopenSharedGrant\s*\(|\bsealOpen\s*\(/.test(settle));
  assert.ok(/const adopt = deps\.adopt \?\? adoptVaultKeys;/.test(settle) && /uvk: s\.uvk \?\? null/.test(settle), "the key map is built by the UVK-wraps-only leaf");
});

test("Q8 fence: the leaf opens UVK wraps only, and no new dependency", () => {
  const leaf = read("./grantkeys.ts");
  assert.ok(!/\bopenSharedGrant\s*\(|\bsealOpen\s*\(/.test(leaf));
  assert.ok(!/@noble\/curves/.test(leaf));
  const pkg = JSON.parse(read("../package.json"));
  assert.ok(!("@noble/curves" in (pkg.dependencies ?? {})), "Q8: no curve dependency to verify grants in-extension");
});

test("§15 fence: the personal change and proposal code is gone (one personal wrap ever exists, §5.3)", () => {
  const bg = read("./background.ts");
  for (const gone of ["acceptPersonalChange", "readPersonalChange", "personalChangeNotice", "pickPersonal", "personalChange:"]) assert.ok(!bg.includes(gone), gone);
  assert.ok(!read("./grantkeys.ts").includes("sealedVk"), "no v1-seal counting");
});
