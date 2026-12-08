import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { BackupError, ERR_WRONG_PASSPHRASE_OR_CORRUPT, openBackup } from "./export";

/**
 * The two backup files the released 0.30.0 apps wrote (spec/test-vectors/backups: one by the web app, one by the
 * desktop app) open whole with this version's reader, the one the web app runs after it writes a backup: the account's
 * vault, the login with its attached file, the note and the card come back field by field, and the attached file's bytes
 * are the original's. A wrong passphrase opens neither file.
 */

const backupsDir = fileURLToPath(new URL("../../../spec/test-vectors/backups/", import.meta.url));

// Made-up values, as the 0.30.0 apps were given them when the files were made.
const WEB_PHRASE = "web030-tO7j-XpcC-WIB8-MwwD-HwpD";
const DESKTOP_PHRASE = "desk030-8I02-UGvt-jkPl-M2jh-2fOI";
const ORIGIN = "http://127.0.0.1:23131";
const LOGIN_WORD = "Trellis-Marigold-42-Fern";
const FILE_NAME = "garden-notes.txt";
const FILE_SIZE = 135;
const FILE_SHA256 = "aec1b6cfb1288d0ae675122af41fb9a5ed032b763c799a2d79e7342a09f458e7";

const files = [
  {
    name: "web-0.30.0-andvari-backup-2026-12-07.andvari",
    sha256: "7c8888d83b7db671bc87ad07be06c497826feefa8c9d3eb504a3921fed7588a4",
    phrase: WEB_PHRASE,
    otherPhrase: DESKTOP_PHRASE,
  },
  {
    name: "desktop-0.30.0-andvari-backup-2026-12-07.andvari",
    sha256: "c6a1825af60745f8ce219b96219c2a30f25a77fb167df49987df16ff4ef04aeb",
    phrase: DESKTOP_PHRASE,
    otherPhrase: WEB_PHRASE,
  },
];

const sha = (b: Uint8Array): string => createHash("sha256").update(b).digest("hex");

function bytesOf(f: (typeof files)[number]): Uint8Array {
  const bytes = new Uint8Array(readFileSync(backupsDir + f.name));
  expect(sha(bytes), `${f.name} is the file 0.30.0 wrote, byte for byte`).toBe(f.sha256);
  return bytes;
}

beforeAll(async () => {
  await initSodium();
});

describe.each(files)("the 0.30.0 file $name", (f) => {
  it("opens whole: the vault, the login and its file, the note and the card", async () => {
    const opened = await openBackup(f.phrase, bytesOf(f));
    const p = opened.payload;
    expect(p.v).toBe(1);
    expect(p.origin).toBe(ORIGIN);
    expect(p.userId).not.toBe("");
    expect(p.vaults).toHaveLength(1);
    const vault = p.vaults[0]!;
    expect([vault.name, vault.type, vault.role]).toEqual(["Personal", "personal", "owner"]);
    expect(p.items).toHaveLength(3);
    expect(p.items.every((i) => i.vaultId === vault.vaultId)).toBe(true);
    expect(p.skipped).toEqual({ undecryptable: [], attachmentsOverCap: [], attachmentFetchFailed: [] });

    const login = p.items.find((i) => i.doc.type === "login")!;
    expect(login.doc.name).toBe("Example Garden Club");
    expect(login.doc.login?.username).toBe("rowan.ashby");
    expect(login.doc.login?.password).toBe(LOGIN_WORD);
    expect(login.doc.login?.uris).toEqual(["https://garden-club.example.com"]);
    expect(login.doc.notes).toBe("Made-up test login for the andvari 0.30.0 backup files.");
    expect(login.doc.attachments?.map((a) => [a.name, a.size])).toEqual([[FILE_NAME, FILE_SIZE]]);

    const note = p.items.find((i) => i.doc.type === "note")!;
    expect(note.doc.name).toBe("Allotment plan");
    expect(note.doc.notes).toBe("Plot 14: tomatoes, runner beans, marigolds. Made-up test note for the andvari 0.30.0 backup files.");

    const card = p.items.find((i) => i.doc.type === "card")!;
    expect(card.doc.name).toBe("Test Visa");
    const c = card.doc.card!;
    expect([c.cardholderName, c.number, c.expMonth, c.expYear, c.securityCode]).toEqual([
      "Rowan Ashby",
      "4111111111111111",
      "12",
      "2031",
      "123",
    ]);
    expect(card.doc.notes).toBe("The standard test card number; made-up test card for the andvari 0.30.0 backup files.");

    expect(p.attachments).toHaveLength(1);
    const entry = p.attachments[0]!;
    expect([entry.itemId, entry.name, entry.size]).toEqual([login.itemId, FILE_NAME, FILE_SIZE]);
    const plain = opened.readAttachment(entry);
    expect(plain.length).toBe(FILE_SIZE);
    expect(sha(plain)).toBe(FILE_SHA256);
  });

  it("is refused under the other file's passphrase", async () => {
    const bytes = bytesOf(f);
    await expect(openBackup(f.otherPhrase, bytes)).rejects.toBeInstanceOf(BackupError);
    await expect(openBackup(f.otherPhrase, bytes)).rejects.toMatchObject({ code: ERR_WRONG_PASSPHRASE_OR_CORRUPT });
  });
});
