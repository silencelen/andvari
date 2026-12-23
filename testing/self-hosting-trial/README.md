# Self-hosting trial

andvari's operator's guide, `docs/self-hosting.md`, is a list of command lines. Before you trust
the guide, or a change to it, try its lines in order on a throwaway machine with Docker. These
scripts type each line you give them there and keep what it printed, so the trial leaves a record.
Which lines apply, and whether each did what the guide says, is yours to judge, from the guide's
own words and the record. A line's exit status alone does not show it: `docker compose ps` ends
with 0 whatever it shows.

A line that does not do what the guide says is a finding about the guide. Mend the guide, not the
machine: nothing is repaired on the machine to make a line pass, unless the guide itself says what
to do next. A line refused in the very words the guide gives for that case did what the guide
says. Where the guide says a line shows something only after a while (the server `healthy` within
about a minute), type it again after that while, with the next letter (see the label below).

Mark each line of your list: tried (its record), stood in for, or not tried, with the reason. The
trial types something other than the guide's line in these places only, each a step with a record
of its own, which the line's mark names:
- the source arrives by `send-trial.sh`, in place of the guide's `git clone` (step 4);
- a program a line needs and the host does not have is installed just before the first line that
  needs it;
- for a commit that is not released, its compose files are copied in place of the guide's two
  `curl` lines (step 4);
- a line that waits for input, or a block whose lines hand a variable on, is typed as what it does
  (below);
- a file the guide gives no line for is copied with `put-trial.sh` (step 5);
- after the guide's **Updates**, the server is started again where a later line needs it (below).

A line the guide gives for a case the trial is not in is not typed: mark it not tried, with the
case. Among them:
- the caddy overlay's `.env` line, where the trial runs without the overlay, and the line for a
  second server on the same host;
- the lines under **If setup went wrong**, unless it did, and the line that makes a new setup link,
  which is only for a lost or expired link while no operator account exists;
- the mail block, which is step 4 of **Install** with the mail options, and the lines that add mail
  to a server already set up: a trial without mail types step 4 as the guide gives it. To try mail,
  make a second trial that types the mail block in place of step 4's two lines (below);
- the `ANDVARI_STRICT_ENV` lines, which are for a settings file without that line (setup writes
  it), and the lines under **Changing `andvari.env` later**, which follow an edit of that file;
- the section **Moving a server with operator recovery to 1.0.0**, which is for a server built
  before 1.0.0 (its first line names the image by a placeholder).

The lines of the guide's **Updates** that cannot show an update on this machine are not typed
either; mark them not tried too (below).

The trial types no app's part. **Install**'s step 6 makes the operator account in an app, from the
setup link, and that link names the address setup was given, which nothing on the trial machine
answers. So no operator account is made, and the lines that need one would only be refused (step
7's enrol link is "refused until card 0 is signed", as the guide says): do not type them, and mark
them not tried, with that reason.

**No secret is held here.** The scripts hold no key, password, token or address. You make an SSH
key for the trial machine only. The machine holds no data of a real vault, and nothing in the
trial talks to a real andvari server or points anything outside at the one it runs.

## What you need

- **A machine you can throw away**, running Debian, with about 4 cores, 8 GB of memory and 32 GB
  of disk (building the server image is the heavy part). It needs a root log-in over SSH by key, on
  port 22 at the address you give, with no jump host: the scripts read none of your own ssh
  settings. It must hold nothing you want to keep. Its short host name is the "machine name" below.
- **On your own computer:** bash, ssh, scp, git, and a clone of the andvari repository.
- **Your list of lines to try:** the guide's command lines, numbered in the guide's order. You
  write it from `docs/self-hosting.md`; it is not in this folder. Keep it outside the trial folder.

The scripts on your computer keep their files in one trial folder, `$TRIAL_DIR`, by default
`~/andvari-trial`. Its path must hold no space, quote, backslash, `%` or `$`: ssh may not take them
as part of the path. If you change it, set it the same for every script.

## The steps

1. **A key for the trial machine only**, on your computer:
   `mkdir -p ~/andvari-trial && ssh-keygen -t ed25519 -N '' -C self-hosting-trial -f ~/andvari-trial/id_ed25519`
2. **Make the machine** and add `~/andvari-trial/id_ed25519.pub` to root's authorized keys on it
   (with a cloud image, give it to cloud-init with `disable_root: false`; without that, a log-in as
   root only prints which user to log in as).
3. **Find it:** `bash find-trial.sh <machine name> <address>`
   It logs in once and keeps the machine's host key, name and address in the trial folder. Every
   later script refuses a machine with another host key or another name. If you only know its MAC
   address and it is on your local network:
   `bash find-trial.sh <machine name> <MAC address> <your network interface>`
4. **Send the source and set the machine up:** `bash send-trial.sh <your andvari repository> <commit under test>`
   It packs that commit with `git archive`, copies it and `setup-in-vm.sh` to the machine and runs
   the setup once: Docker and Docker Compose from Debian, nothing else by name. The setup's output
   goes to `log/`. The source arrives as an archive of one commit, not by the guide's `git clone`,
   so a trial can test a commit that is not released. For such a commit, the guide's two `curl`
   lines would fetch the compose files of the version the guide names, or fail while that version
   is not released. Type this in their place, after the guide's line that makes the `andvari`
   folder:

   ```sh
   DIR=andvari bash on-trial.sh pre-compose <<'GUIDE'
   cp ../andvari-src/deploy/docker-compose.yml ../andvari-src/deploy/docker-compose.caddy.yml .
   GUIDE
   ```
5. **Optional, a file the guide gives no line for**, which a step of yours needs on the machine:
   `bash put-trial.sh put-<word> <local path> <path under root's home on the machine>`
6. **The trial:** `bash on-trial.sh <label>`, with the line on standard input, once for each line
   of your list (next section).
7. **Tear down:** destroy the machine with its disks. Move `log/` out of the trial folder, into a
   folder named for the commit under test. Then delete what the steps made in the trial folder: the
   key pair, `known_hosts` (and a `known_hosts.try`), `address`, `name`, `stamp/` and the
   `andvari-src-*.tar` archive. A new trial in a folder whose `log/` holds an earlier trial's
   records would find its labels taken.

## Recording a line

```sh
DIR=andvari bash on-trial.sh 12 <<'GUIDE'
docker compose ps
GUIDE
```

This types the line into a root login shell on the machine, as an operator has one after
`sudo -i`, and writes `log/12.txt` in the trial folder: the line, its folder, when it started,
everything it printed, its exit status and when it ended. The last 40 lines are shown, and the
script ends with the line's own status.

The line comes on standard input, as the guide writes it, so that no shell on your computer
changes it on the way: in a here-document whose end word is quoted (`<<'GUIDE'`, as here), or
from a file (`bash on-trial.sh 12 < line.txt`). A line given as an argument is refused: one that
holds a quote or a `$` would reach the machine changed. Before you judge a record, check the line
it holds against the guide's, character for character.

- **The shell:** each line starts in a new shell, in root's home folder, so nothing a line sets
  carries over to the next: not a `cd`, and not a variable. Where the guide has moved into a folder
  with an earlier `cd`, give that folder as `DIR`, relative to root's home folder (`DIR=andvari`).
  Where that folder is not there, nothing is typed, and the record says so (status 91).
- **A block whose lines hand a variable on** is typed as one line, its commands joined with `&&`
  (a command the guide continues with a backslash stays whole), so that the line's status is that
  of the first command that fails; its label is the number of the block's first line. The mail
  block is one: in a trial for mail, type it in place of **Install**'s step 4 (the setup line and
  its `mv`), with a made-up password set in place of its `read`. Typed later, in the guide's
  order, it would meet a server already set up, and setup refuses.
- **The guide's Updates:** only step 1 can be tried on this machine: type its snapshot line and,
  only if that printed nothing, the line with its copy and the stop. Steps 2 to 4 cannot show an
  update here: step 3's two `git -C ../andvari-src` lines fail, as there is no clone; its `docker
  compose pull` finds no image of a version that is not released; its `docker build` line would
  only build the commit under test again under the new version's name; and with no new image, a
  pass of step 2's `sed` line, of step 3's `docker compose up -d` or of step 4's `logs` line says
  nothing about an update. Keep their numbers in your list, marked not tried. Where a later line
  needs the server running, start it again as a step of your own, with `docker compose up -d` on
  standard input: `DIR=andvari bash on-trial.sh pre-restart`.

- **The label** is the line's number in your list. Add a letter when a line takes several steps
  (`12b`). A step of your own, such as installing a program just before the first line that
  needs it, takes a word starting with `pre` (`pre-sqlite3`).
- **A label is used once.** A second try of the same line takes the next letter, so the first
  result stays on record.
- **A line that wants a terminal:** `TTY=1 bash on-trial.sh <label>`, with the line on standard
  input as above.
- **Nothing can be typed into a line once it runs.** A line that waits for input, such as
  `crontab -e`, gets none, so it hangs or fails: type what it does as a step of your own instead
  (for the guide's crontab line, one that installs it with `crontab -`: root's crontab is empty on
  a new machine).
- **A long line** (the image build) can run in the background, but type the next line only once
  its record has its `ended:` line: a line that uses the image while it is still being built makes
  Docker try to download it instead.
