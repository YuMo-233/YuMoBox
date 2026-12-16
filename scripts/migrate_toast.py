#!/usr/bin/env python3
"""One-shot: migrate Toast.makeText(ctx, MSG, LEN).show() -> AppMessageBus.show(MSG).

Bracket/quote aware so multi-line calls and interpolated strings survive.
Skips files that clearly cannot reach the bus (pure View/Activity without Compose)? No:
AppMessageBus is a plain Kotlin object, usable from anywhere, so all files qualify.

Run from repo root. Prints per-file counts. Does not git-commit.
"""
import io
import os
import sys

PKG = "app/src/main/java/com/example/yumoflatimagemanager"
IMPORT = "import com.example.yumoflatimagemanager.ui.components.AppMessageBus"


def find_matching(s, start, open_ch="(", close_ch=")"):
    """Return index just past the matching close for the open at `start`."""
    depth = 0
    i = start
    in_str = None
    while i < len(s):
        c = s[i]
        if in_str:
            if c == "\\":
                i += 2
                continue
            if c == in_str:
                in_str = None
        else:
            if c in ('"', "'"):
                in_str = c
            elif s.startswith('"""', i):
                # raw string; skip to closing triple quote
                j = s.find('"""', i + 3)
                if j == -1:
                    return -1
                i = j + 3
                continue
            elif c == open_ch:
                depth += 1
            elif c == close_ch:
                depth -= 1
                if depth == 0:
                    return i + 1
        i += 1
    return -1


def split_top_level_args(argtext):
    """Split a comma-separated arg list at top level (respect (), [], {}, quotes)."""
    args = []
    depth = 0
    cur = []
    in_str = None
    i = 0
    while i < len(argtext):
        c = argtext[i]
        if in_str:
            cur.append(c)
            if c == "\\":
                if i + 1 < len(argtext):
                    cur.append(argtext[i + 1])
                    i += 2
                    continue
            elif c == in_str:
                in_str = None
        else:
            if c in ('"', "'"):
                in_str = c
                cur.append(c)
            elif c in "([{":
                depth += 1
                cur.append(c)
            elif c in ")]}":
                depth -= 1
                cur.append(c)
            elif c == "," and depth == 0:
                args.append("".join(cur).strip())
                cur = []
            else:
                cur.append(c)
        i += 1
    if "".join(cur).strip():
        args.append("".join(cur).strip())
    return args


def migrate(src):
    out = []
    i = 0
    count = 0
    while True:
        idx = src.find("Toast.makeText(", i)
        if idx == -1:
            out.append(src[i:])
            break
        out.append(src[i:idx])
        open_paren = idx + len("Toast.makeText")
        end = find_matching(src, open_paren)
        if end == -1:
            out.append(src[idx:])
            break
        argtext = src[open_paren + 1:end - 1]
        args = split_top_level_args(argtext)
        # Expect: context, message[, duration]
        if len(args) >= 2:
            message = args[1]
        else:
            # Cannot parse safely: leave as-is
            out.append(src[idx:end])
            i = end
            continue
        # Skip trailing `.show()` if present
        after = end
        m = src[after:after + 8]
        # allow whitespace then .show()
        j = after
        while j < len(src) and src[j] in " \t\r\n":
            j += 1
        tail = ""
        if src.startswith(".show()", j):
            j += len(".show()")
            tail = ""  # consumed
        replacement = f"AppMessageBus.show({message})"
        out.append(replacement)
        count += 1
        i = j
    return "".join(out), count


def ensure_import(text):
    if IMPORT in text:
        return text
    lines = text.split("\n")
    idx = None
    for i, l in enumerate(lines):
        if l.startswith("import com.example.yumoflatimagemanager."):
            idx = i
            break
    if idx is None:
        for i, l in enumerate(lines):
            if l.startswith("import "):
                idx = i
                break
    if idx is None:
        for i, l in enumerate(lines):
            if l.startswith("package "):
                idx = i
                break
    lines.insert(idx + 1, IMPORT)
    return "\n".join(lines)


def main():
    targets = []
    for root, _, files in os.walk(PKG):
        for f in files:
            if f.endswith(".kt"):
                p = os.path.join(root, f)
                if "Toast.makeText" in io.open(p, encoding="utf-8").read():
                    targets.append(p)
    total = 0
    for p in targets:
        s = io.open(p, encoding="utf-8").read()
        new, n = migrate(s)
        if n:
            new = ensure_import(new)
            io.open(p, "w", encoding="utf-8", newline="\n").write(new)
            total += n
            print(f"{n:3d}  {p}")
    print(f"--- total migrated: {total}, files: {len(targets)}")
    # Report leftovers that could not be parsed
    left = 0
    for root, _, files in os.walk(PKG):
        for f in files:
            if f.endswith(".kt"):
                p = os.path.join(root, f)
                c = io.open(p, encoding="utf-8").read().count("Toast.makeText")
                left += c
    print(f"--- leftover Toast.makeText: {left}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
