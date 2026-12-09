import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { NOTE_WORDS_INFO, noteWordKey, noteWords, wordMark } from "./itemclosed";

// The same spec/test-vectors/note-words.json the shared engine checks: one cut into words and one keyed mark for both.
const vectorsDir = fileURLToPath(new URL("../../../spec/test-vectors/", import.meta.url));
const v = JSON.parse(readFileSync(vectorsDir + "note-words.json", "utf-8")) as {
  uvkHex: string;
  info: string;
  keyHex: string;
  cases: { text: string; words: string[]; marks: string[] }[];
};
const fromHex = (h: string) => Uint8Array.from(h.match(/../g)!.map((b) => parseInt(b, 16)));

describe("note-words.json: the notes word index", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it("cuts each text into the same whole words", () => {
    for (const c of v.cases) expect(noteWords(c.text), c.text).toEqual(c.words);
  });

  it("derives the index key from the UVK under the same label and marks each word the same", async () => {
    expect(NOTE_WORDS_INFO).toBe(v.info);
    const key = await noteWordKey(fromHex(v.uvkHex));
    expect(key.extractable).toBe(false);
    const fixed = await crypto.subtle.importKey("raw", fromHex(v.keyHex) as BufferSource, { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
    for (const c of v.cases) {
      for (let i = 0; i < c.words.length; i++) {
        expect(await wordMark(fixed, c.words[i]!)).toBe(c.marks[i]);
        expect(await wordMark(key, c.words[i]!)).toBe(c.marks[i]);
      }
    }
  });
});
