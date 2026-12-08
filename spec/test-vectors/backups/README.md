# Backup files written by andvari 0.30.0

Two `.andvari` backup files, written on 7 December 2026 by the released 0.30.0 apps (tag `v0.30.0`), so that
every later version proves it still restores what 0.30.0 wrote. The bytes are as the apps wrote them; never
regenerate or rewrite them.

| file | writer | sha256 | bytes |
|---|---|---|---|
| `web-0.30.0-andvari-backup-2026-12-07.andvari` | the web app (TypeScript writer, Settings, "Back up vault") | `7c8888d83b7db671bc87ad07be06c497826feefa8c9d3eb504a3921fed7588a4` | 2284 |
| `desktop-0.30.0-andvari-backup-2026-12-07.andvari` | the desktop app (Kotlin writer, the shared `Backup.build`) | `c6a1825af60745f8ce219b96219c2a30f25a77fb167df49987df16ff4ef04aeb` | 2554 |

Both hold the same made-up account, made on a throwaway server at `http://127.0.0.1:23131`: one personal vault
"Personal" (role owner) with three items, and the login's attached file.

- login "Example Garden Club": user name, password, one web address, a note, and the attached file
  `garden-notes.txt` (135 bytes, sha256 `aec1b6cfb1288d0ae675122af41fb9a5ed032b763c799a2d79e7342a09f458e7`);
- secure note "Allotment plan";
- card "Test Visa": cardholder, the standard test number, expiry 12/2031, security code, a note.

All of it is made up. Each file has its own backup passphrase, also made up; the tests that read these files hold
them. The tests: core `Restore030BackupFilesTest` (the shared restore, into an account over the test server), web
`src/export/restore-030-files.test.ts` (the web app's reader) and backup-cli `Restore030FilesTest` (the reader of
record: verify, dump and extract).
