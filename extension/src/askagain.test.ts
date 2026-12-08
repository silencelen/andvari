/**
 * The ask before showing or copying in the popup: the declared messages and the worker's stub answers, which change
 * nothing until the gate is wired. The messages are not part of the worker's protocol yet, so no page can send them.
 */
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { ASK_REQ_TYPES, type AskAnswer, type AskField, type AskReq, type AskRes, type AskState, type AskUse, askStubAnswer, requestSecret } from "./askagain.ts";
import { SENDER_CLASS } from "./sendergate.ts";

type Same<A, B> = [A] extends [B] ? ([B] extends [A] ? true : false) : false;
const sameType = <T extends true>(_proof: T): void => {};

test("the messages and answers have the shapes the popup will use", () => {
  sameType<Same<AskUse, "show" | "copy">>(true);
  sameType<Same<AskAnswer, "ok" | "wrong" | "wait">>(true);
  sameType<Same<AskState, { use: AskUse | "setting-off"; itemId: string | null; wrongTries: number; waitUntil: number | null } | null>>(true);
  sameType<Same<AskField, "password" | "notes" | "totp" | "cardNumber" | "cardCode">>(true);
  sameType<Same<AskReq["type"], "askState" | "requestSecret" | "answerAsk" | "cancelAsk" | "setAskAgain">>(true);
  sameType<Same<AskRes<"answerAsk">, { answer: AskAnswer }>>(true);
  sameType<Same<AskRes<"askState">, { ask: AskState; askAgainOn: boolean }>>(true);
  sameType<Same<AskRes<"requestSecret">, { value: string | null }>>(true);
  sameType<Same<typeof requestSecret, (itemId: string, field: AskField, use: AskUse) => Promise<string | null>>>(true);
  assert.deepEqual([...ASK_REQ_TYPES].sort(), ["answerAsk", "askState", "cancelAsk", "requestSecret", "setAskAgain"]);
});

test("the popup's request hands over nothing until the gate is wired", async () => {
  assert.equal(await requestSecret("item-1", "password", "show"), null);
  assert.deepEqual(askStubAnswer({ type: "requestSecret", itemId: "item-1", field: "password", use: "copy" }), { value: null });
});

test("the stubs open nothing and change nothing", () => {
  assert.deepEqual(askStubAnswer({ type: "askState" }), { ask: null, askAgainOn: true });
  assert.deepEqual(askStubAnswer({ type: "answerAsk", password: "pw-a1" }), { answer: "wrong" });
  assert.deepEqual(askStubAnswer({ type: "cancelAsk" }), { ok: true });
  assert.deepEqual(askStubAnswer({ type: "setAskAgain", on: false }), { ok: false });
  assert.deepEqual(askStubAnswer({ type: "askState" }), { ask: null, askAgainOn: true }, "turning it off did not happen");
});

test("not wired: none of the ask's messages is in the worker's protocol yet", () => {
  for (const type of ASK_REQ_TYPES) assert.equal(Object.hasOwn(SENDER_CLASS, type), false, `${type} is not routed yet`);
});
