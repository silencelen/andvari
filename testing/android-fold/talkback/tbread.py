#!/usr/bin/env python3
"""tbread.py: the TalkBack read of the Fold walk. Typed content always shows as "refused", never as "error". Reads ONE
uiautomator window dump
from stdin (by adb, never a file; at most 64 MiB), strips every \\r in memory (a pty sends CRLF), and prints ONLY one
of:
  refused                    refuse() holds over the nodes, tested FIRST, before any check that could say "error"
  error                      a broken, cut or unexpected dump, more than one password node, or any exception
  or the three answers:
  account: yes|no            ok(): a label's content-desc starts with "Account, " and a name follows
  server: yes|no             ok(): the same for "Server, "
  field: yes|no|absent|n/a   check 3, see field()
Order: (1) refuse() over a plain pattern scan of the raw <node ...> tags (no XML parsing, so it runs first: a bad byte
inside a typed node's own tag, or a DOCTYPE beside it, still shows it); (2) the DOCTYPE/ENTITY guard, before any XML
parsing; (3) the bytes from the first "<?xml" or "<hierarchy" through an XMLPullParser, collecting every node's
attributes up to the end or the first fault ("broken"); (4) refuse() over those; (5) only then do broken, no
</hierarchy>, a trailing line other than "UI hierchary dumped to: ..." or a root other than <hierarchy> give "error";
(6) more than one password node gives "error"; (7) the answers. Label sources are never password nodes. It never
prints a label, an attribute, a length or a count, and takes nothing from outside the dump (no argument, no file).
Exit: 0 the three answers; 2 error; 3 no XML at all (prints nothing, so tbread.sh can try its next road); 4 refused.
tbread.sh sends this script's stderr to /dev/null.
"""
import re
import sys

CAP = 64 * 1024 * 1024
TAIL = b"UI hierchary dumped to:"   # uiautomator's own spelling
END = b"</hierarchy>"
EDIT_CLASSES = ("EditText", "AutoCompleteTextView")   # the latter covers MultiAutoCompleteTextView: EditText subclasses
RAW_NODE = re.compile(rb"<node\b[^>]*>")
RAW_ATTR = re.compile(rb'([A-Za-z_][\w:.-]*)="([^"]*)"')


def is_edit(n):
    return n.get("class", "").endswith(EDIT_CLASSES)


def refuse(nodes):
    """The refusal rule, with AutoCompleteTextView classes as EditText: refuse
    if (i) an EditText is focused, (ii) an EditText has a non-empty text attribute, or (iii) a password="true" node,
    of any class, has a non-empty text attribute. An empty, unfocused password field on its own does not refuse."""
    for n in nodes:
        text = n.get("text", "")
        if is_edit(n) and (n.get("focused") == "true" or text != ""):
            return True
        if n.get("password") == "true" and text != "":
            return True
    return False


def ok(desc, prefix):
    """The one test behind checks 1, 2 and 3: the name after the prefix, or "" when the description is not the form
    (it does not start with the prefix, or nothing but blanks follows it)."""
    return desc[len(prefix):].strip() if desc.startswith(prefix) else ""


def holds(desc, names):
    """Every name in desc, longest first, each match cut out of a working copy before the next is looked for."""
    work = desc
    for name in sorted(names, key=len, reverse=True):
        i = work.find(name)
        if i < 0:
            return False
        work = work[:i] + "\0" + work[i + len(name):]
    return True


def field(pw, acc, srv):
    """Check 3, "the password field's spoken description names both":
    n/a     no password node, or check 1 or check 2 is "no";
    absent  the password node has neither a content-desc nor a hint;
    yes     its content-desc alone, or its hint alone, holds every account name and every server name;
    no      a description is there but lacks one or more."""
    if pw is None or not acc or not srv:
        return "n/a"
    held = [pw.get(a) for a in ("content-desc", "hint") if pw.get(a)]
    if not held:
        return "absent"
    return "yes" if any(holds(d, acc + srv) for d in held) else "no"


def scanned(data):
    """The raw <node ...> tags' double-quoted attributes, by plain pattern (for the refusal only; no XML parsing)."""
    return [{k.decode("utf-8", "replace"): v.decode("utf-8", "replace") for k, v in RAW_ATTR.findall(tag)}
            for tag in RAW_NODE.findall(data)]


def read(data):
    import xml.etree.ElementTree as ET
    data = data.replace(b"\r", b"")
    if refuse(scanned(data)):
        return 4, ["refused"]
    at = [i for i in (data.find(b"<?xml"), data.find(b"<hierarchy")) if i >= 0]
    if not at:
        return 3, []
    body = data[min(at):]
    if b"<!DOCTYPE" in body or b"<!ENTITY" in body:
        raise ValueError
    end = body.rfind(END)
    xml, tail = (body, b"") if end < 0 else (body[:end + len(END)], body[end + len(END):])
    parser = ET.XMLPullParser(events=("start",))
    broken = False
    try:
        parser.feed(xml)
        parser.close()
    except Exception:   # ParseError or anything else: "broken", weighed only after refuse()
        broken = True
    tags, nodes = [], []
    try:
        for _event, el in parser.read_events():
            tags.append(el.tag)
            if el.tag == "node":
                nodes.append(dict(el.attrib))
    except Exception:
        broken = True
    if refuse(nodes):
        return 4, ["refused"]
    tail = tail.strip()
    if broken or end < 0 or (tail and not tail.startswith(TAIL)) or not tags or tags[0] != "hierarchy":
        raise ValueError
    pw = [n for n in nodes if n.get("password") == "true"]
    if len(pw) > 1:
        raise ValueError
    src = [n.get("content-desc", "") for n in nodes if n.get("password") != "true"]
    acc = list(dict.fromkeys(a for a in (ok(d, "Account, ") for d in src) if a))
    srv = list(dict.fromkeys(s for s in (ok(d, "Server, ") for d in src) if s))
    return 0, ["account: " + ("yes" if acc else "no"), "server: " + ("yes" if srv else "no"),
               "field: " + field(pw[0] if pw else None, acc, srv)]


def main():
    try:
        if len(sys.argv) != 1:
            raise ValueError
        data = sys.stdin.buffer.read(CAP + 1)
        if len(data) > CAP:
            raise ValueError
        rc, out = read(data)
    except BaseException:
        rc, out = 2, ["error"]
    try:
        if out:
            sys.stdout.write("\n".join(out) + "\n")
            sys.stdout.flush()
    except BaseException:
        pass
    return rc


if __name__ == "__main__":
    sys.exit(main())
