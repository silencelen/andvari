<!--
Thank you for helping. Fill in each part below, and delete these hints as you go.
A security bug never goes in a pull request or an issue: report it privately, as SECURITY.md says.
AGENTS.md has the rules for every change and how to prove one.
-->

## What changed

<!-- One topic. Say what the change does and why, in a few lines. -->

Fixes <!-- the issue's number; for one item of an issue's list, write "Part of" and the number -->

## How it is proved

<!--
A change in behavior needs a test that fails without the change and passes with it.
For a change to the docs only, say what a reader can now check, and where.
-->

- The test (file and name):
- It fails on `main` without this change (paste the lines that show it):
- What I ran with the change, and what it reported:

## Security paths

<!--
docs/REVIEWING.md lists the security paths. If this pull request touches any of them, list each
path here, and say which items of the checklist in docs/REVIEWING.md apply and how the change
meets them. If it touches none, write: none.
-->

## Checklist

- [ ] One topic, sent to `main`.
- [ ] No existing test edited, skipped or deleted (or the reason is given above).
- [ ] No secrets, real vault data, private addresses or personal paths, in the code, the commits or this description.
- [ ] Generated files were made by their generator, not by hand.
- [ ] Nothing new is sent off the device (no new network call or telemetry), or the description says what and why.
- [ ] This doesn't fix a security bug: those are reported privately, as SECURITY.md says.
