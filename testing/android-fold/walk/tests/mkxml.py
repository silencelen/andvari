#!/usr/bin/env python3
"""mkxml.py <case> [crlf|linker-crlf]: ONE synthetic uiautomator window dump on stdout as BYTES (no trailing newline, as
uiautomator writes it), for the walk's offline tests. Made-up labels only; every one holds a marker word the tests
look for in the output. "crlf" puts CRLF between the tags (as a pty stream would carry it); "linker-crlf" adds a
linker warning line before it. A \\udcff in a case becomes the raw byte 0xff (invalid UTF-8)."""
import sys

HEAD = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"
ACC, SRV = "Account, drill-a@example.test", "Server, staging.example.test"
BOTH = "Master password for drill-a@example.test on staging.example.test"
TV, ED, V = "android.widget.TextView", "android.widget.EditText", "android.view.View"


def node(cls, desc="", text="", focused="false", password="false", hint=None, kids=""):
    pw = password
    h = "" if hint is None else f' hint="{hint}"'
    return (f'<node index="0" text="{text}" resource-id="" class="{cls}" package="com.andvaripass.app.dev" '
            f'content-desc="{desc}" checkable="false" checked="false" clickable="false" enabled="true" '
            f'focusable="true" focused="{focused}" scrollable="false" long-clickable="false" password="{pw}" '
            f'selected="false"{h} bounds="[0,0][904,2316]">{kids}</node>')


def tree(*kids):
    return HEAD + '<hierarchy rotation="0">' + node("android.widget.FrameLayout", kids="".join(kids)) + "</hierarchy>"


def deep(n):
    o = '<node index="0" class="android.view.View" text="" content-desc="">'
    inner = "".join(LABELS) + node(ED, desc=BOTH, password="true")
    return HEAD + '<hierarchy rotation="0">' + o * n + inner + "</node>" * n + "</hierarchy>"


LABELS = (node(TV, desc=ACC), node(TV, desc=SRV))
PW = node(ED, desc=BOTH, password="true")
TYPED = node(ED, desc=BOTH, password="true", text="SECRET-WORD-17")
OVER_ACC, OVER_SRV = "Account, drill@staging.example.test", "Server, staging.example.test"
CASES = {
    "lock-yes": tree(*LABELS, PW),
    "lock-hint": tree(*LABELS, node(ED, password="true", hint=BOTH)),
    "lock-no": tree(*LABELS, node(ED, desc="Master password for drill-a@example.test", password="true")),
    "lock-absent": tree(*LABELS, node(ED, password="true")),
    "lock-nolabel": tree(node(TV, desc=ACC), PW),
    "dup-labels": tree(*LABELS, *LABELS, PW),
    "no-pw": tree(*LABELS, node("android.widget.Button", text="Unlock with fingerprint")),
    "focused-other": tree(*LABELS, PW, node("android.widget.Button", text="Unlock", focused="true")),
    "nested": tree(node(V, kids=node(V, kids=node(TV, desc=ACC))), node(V, kids=node(TV, desc=SRV)), node(V, kids=PW)),
    "deep": deep(2000),
    "focused-edit": tree(*LABELS, node(ED, password="true", focused="true")),
    "compat-edit": tree(*LABELS, node("androidx.appcompat.widget.AppCompatEditText", focused="true")),
    "edit-text": tree(*LABELS, node(ED, text="drill-a@example.test")),
    "pw-edit-text": tree(*LABELS, TYPED),
    "pw-view-text": tree(*LABELS, node(V, password="true", text="SECRET-WORD-17")),
    "hint-as-text": tree(*LABELS, node(ED, password="true", text="Master password")),
    "actv-focused": tree(*LABELS, node("android.widget.AutoCompleteTextView", focused="true"), PW),
    "mactv-text": tree(*LABELS, node("android.widget.MultiAutoCompleteTextView", text="drill-a@example.test"), PW),
    "two-pw": tree(*LABELS, PW, PW),
    "two-pw-nosrv": tree(node(TV, desc=ACC), node(ED, password="true"), node(ED, password="true")),
    "two-pw-nolabels": tree(node(ED, password="true"), node(V, password="true")),
    "two-pw-text": tree(*LABELS, node(ED, password="true"), node(V, password="true", text="SECRET-WORD-17")),
    "empty-acc": tree(node(TV, desc="Account, "), node(TV, desc=SRV), PW),
    "blank-acc": tree(node(TV, desc="Account,    "), node(TV, desc=SRV), PW),
    "empty-srv": tree(node(TV, desc=ACC), node(TV, desc="Server, "), PW),
    "acc-on-pw": tree(node(TV, desc=SRV),
                      node(ED, desc="Account, drill-a@example.test, Server, staging.example.test", password="true")),
    "overlap": tree(node(TV, desc=OVER_ACC), node(TV, desc=OVER_SRV),
                    node(ED, desc="Master password for drill@staging.example.test", password="true")),
    "overlap-both": tree(node(TV, desc=OVER_ACC), node(TV, desc=OVER_SRV),
                         node(ED, desc="Master password for drill@staging.example.test on staging.example.test",
                              password="true")),
    "text-not-desc": tree(node(TV, text=ACC), node(TV, text=SRV), PW),
    "none": tree(node(TV, text="SECRET-WORD-17"), node(TV, desc="Accounts, drill-a@example.test")),
    "malformed": HEAD + '<hierarchy rotation="0"><node class="x" content-desc="' + ACC + '"></hierarchy>',
    "truncated": HEAD + '<hierarchy rotation="0">' + node(TV, desc=ACC)[:-7],
    "doctype": HEAD + '<!DOCTYPE hierarchy [<!ENTITY a "' + ACC + '">]><hierarchy rotation="0">'
               + node(TV, desc="&a;") + "</hierarchy>",
    "badbytes": tree(*LABELS).replace("drill-a@", "drill-a\udcff@"),
    "wrong-root": HEAD + "<dump>" + node(TV, desc=ACC) + "</dump>",
    "typed-tail": tree(*LABELS, node(V, password="true", text="SECRET-WORD-17")) + "\nGARBAGE",
    "typed-trunc": tree(*LABELS, TYPED, node(TV, desc="Server, tail.example.test"))[:-60],
    "typed-bad-after": tree(*LABELS, TYPED, node(TV, desc="x\udcffy")),
    "typed-bad-inside": tree(*LABELS, node(ED, desc=BOTH, password="true", text="SECRET\udcff-WORD-17")),
    "typed-wrong-root": HEAD + "<dump>" + TYPED + "</dump>",
    "focused-tail": tree(*LABELS, node(ED, password="true", focused="true")) + "\nGARBAGE",
    "typed-first": HEAD + '<hierarchy rotation="0">' + TYPED + "".join(LABELS) + "</hierarchy>",
    "typed-doctype": HEAD + "<!DOCTYPE hierarchy>" + '<hierarchy rotation="0">' + TYPED + "</hierarchy>",
    # sq-*: single-quoted attributes, well-formed XML that the raw-tag scan does not read, so only the parser can refuse
    "sq-typed-tail": tree(*LABELS, "<node class='android.view.View' password='true' text='SECRET-WORD-17'></node>")
                     + "\nGARBAGE",
    "sq-typed-trunc": tree(*LABELS, "<node class='android.widget.EditText' focused='true' text=''></node>",
                           node(TV, desc="Server, tail.example.test"))[:-60],
    "sq-typed-bad-after": tree(*LABELS, "<node class='android.view.View' password='true' text='SECRET-WORD-17'></node>",
                               node(TV, desc="x\udcffy")),
    "sq-plain-tail": tree(*LABELS, "<node class='android.widget.TextView' text='x'></node>") + "\nGARBAGE",
    "noxml": "ERROR: could not get idle state.",
}

if __name__ == "__main__":
    out = CASES[sys.argv[1]]
    mode = sys.argv[2] if len(sys.argv) > 2 else ""
    if mode in ("crlf", "linker-crlf"):
        out = out.replace("><", ">\r\n<")
    if mode == "linker-crlf":
        out = "WARNING: linker: libfoo.so has text relocations\r\n" + out
    sys.stdout.buffer.write(out.encode("utf-8", "surrogateescape"))
