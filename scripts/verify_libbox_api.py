#!/usr/bin/env python3
"""Verify the gomobile-generated libbox Java API against an exact expected surface.

Unlike an embedded `grep` on raw javap output, this normalizer is independent of
javap's formatting quirks, so it does not break when javap:
  * indents every member line (it uses two spaces),
  * separates parameters with ", " (comma + space),
  * appends a " throws java.lang.Exception;" clause,
  * orders modifiers as "public static native" / "public final native".

What it still asserts exactly (the important part):
  * the member exists at all,
  * its exact return type,
  * its exact parameter type list and arity,
  * for fields, the exact declared type.

Usage:
  verify_libbox_api.py <classes.jar> <spec.json>

Exit 0 = all expected signatures present; exit 1 = one or more missing, and the
full javap dump for the offending class is printed to stderr.
"""
import json
import re
import subprocess
import sys

MODIFIERS = ("public", "protected", "private", "static", "final", "native",
             "synchronized", "abstract", "transient", "volatile")


def strip_javap_noise(line):
    """Normalize one javap member line to: <return/type> <name>(<params>);

    Returns None for blank lines, class headers, and static initializers.
    """
    s = line.strip()
    if not s or s.startswith("//") or s.endswith("{") or s == "static {};" \
            or s.startswith("Compiled from") or s.startswith("public abstract class") \
            or s.startswith("public final class") or s.startswith("public class"):
        return None
    # Drop a trailing "throws ..." clause but KEEP the terminating ";". The
    # previous regex (\s+throws\s+.*$) consumed the ";" too, so the later
    # `s.endswith(";")` guard rejected every method that throws -- silently
    # dropping setup(), newService(), openTun(), and all interface methods.
    s = re.sub(r"\s+throws\s+[^;]+(?=;)", "", s)
    if not s.endswith(";"):
        return None
    s = s[:-1].strip()
    # Drop leading modifiers.
    while True:
        first = s.split(" ", 1)
        if len(first) == 2 and first[0] in MODIFIERS:
            s = first[1].strip()
        else:
            break
    # Normalize parameter separators: javap uses ", ".
    s = s.replace(", ", ",")
    return s


def member_signature(line):
    """Extract 'name(params)' or 'name' (field) plus the declared type.

    Returns (name, kind, signature_key, declared_type):
      kind is 'method' or 'field'.
    """
    s = strip_javap_noise(line)
    if s is None:
        return None
    if "(" in s:
        m = re.match(r"^(.*\S)\s+(\w+)\((.*)\)$", s)
        if not m:
            return None
        decl, name, params = m.group(1), m.group(2), m.group(3)
        # Collapse whitespace inside parameter list (arrays, generics).
        params = re.sub(r"\s+", "", params)
        return name, "method", f"{name}({params})", decl
    m = re.match(r"^(.*\S)\s+(\w+)$", s)
    if not m:
        return None
    decl, name = m.group(1), m.group(2)
    return name, "field", name, decl


def collect_members_from_text(text):
    """Same parsing as collect_members, but from an existing javap dump.

    Used by the local test harness (no JDK required) and by
    --javap-dump mode.
    """
    members = {}
    for line in text.splitlines():
        parsed = member_signature(line)
        if parsed:
            _name, _kind, key, decl = parsed
            members[key] = decl
    return members


def collect_members_all(classes_jar, classes):
    """Run javap ONCE for all classes and return {fqcn: {sig_key: decl}}.

    Handles the real javap formatting quirks (indent, ', ' separators,
    ' throws ...;' clauses) via the shared normalizer.
    """
    out = subprocess.run(
        ["javap", "-classpath", classes_jar] + list(classes),
        capture_output=True, text=True)
    if out.returncode != 0:
        print(f"ERROR: javap failed: {out.stderr.strip()}", file=sys.stderr)
        sys.exit(1)
    return parse_javap_dump(out.stdout)


def verify(classes_jar, spec):
    dump = collect_members_all(classes_jar, list(spec.keys()))
    failures = []
    for cls, expected in spec.items():
        members = dump.get(cls, {})
        if not members:
            failures.append((cls, "<class not found in classes.jar>"))
            continue
        for entry in expected:
            sig = entry["sig"]
            if sig not in members:
                failures.append((cls, sig))
            else:
                want = entry.get("returns")
                if want is not None and want != "?" and members[sig] != want:
                    failures.append((cls, f"{sig} (declared '{members[sig]}', "
                                          f"expected '{want}')"))
    return failures


def parse_javap_dump(text):
    """Parse a multi-class javap dump into {fqcn: {sig_key: declared_type}}."""
    result = {}
    cur = None
    for line in text.splitlines():
        # Class header: may be "public class X {", "public final class X {",
        # "public interface X {", and may carry "extends ..."/"implements ..."
        # clauses (gomobile proxy classes implement go.Seq$Proxy) plus
        # generics. The old regex only allowed "extends" and failed on
        # "implements", so classes like BoxService parsed as "not found".
        m = re.match(
            r"^\s*(?:(?:public|protected|private|abstract|final|static|strictfp)\s+)*"
            r"(class|interface)\s+([^\s<{]+)"
            r"(?:\s*<[^>{}]*>)?"
            r"(?:\s+(?:extends|implements)\s+[^{}]+)?\s*\{\s*$",
            line)
        if m:
            cur = m.group(2)
            result[cur] = {}
            continue
        parsed = member_signature(line)
        if parsed and cur:
            _name, _kind, key, decl = parsed
            result[cur][key] = decl
    return result


def main():
    # Modes:
    #   verify_libbox_api.py <classes.jar> <spec.json>
    #   --javap-dump <javap.txt> <spec.json>   (text mode, no JDK needed)
    args = sys.argv[1:]
    text_mode = args and args[0] == "--javap-dump"
    if text_mode:
        if len(args) != 3:
            print(__doc__, file=sys.stderr)
            sys.exit(2)
        text = open(args[1], encoding="utf-8").read()
        spec = json.loads(open(args[2], encoding="utf-8").read())
        dump = parse_javap_dump(text)
        failures = []
        total = 0
        for cls, expected in spec.items():
            members = dump.get(cls, {})
            if not members:
                failures.append((cls, "<class not found in dump>"))
                continue
            total += len(expected)
            for entry in expected:
                sig = entry["sig"]
                if sig not in members:
                    failures.append((cls, sig))
                else:
                    want = entry.get("returns")
                    if want is not None and want != "?" and members[sig] != want:
                        failures.append((cls, f"{sig} (declared '{members[sig]}', "
                                              f"expected '{want}')"))
        if failures:
            for cls, sig in failures:
                print(f"ERROR: {cls} is missing required API: {sig}", file=sys.stderr)
            sys.exit(1)
        print(f"libbox API verified (text mode): all {total} expected "
              f"signatures present across {len(spec)} classes.")
        sys.exit(0)
    if len(args) != 2:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
    classes_jar, spec_path = args[0], args[1]
    spec = json.loads(open(spec_path, encoding="utf-8").read())
    failures = verify(classes_jar, spec)
    if failures:
        for cls, sig in failures:
            print(f"ERROR: {cls} is missing required API: {sig}", file=sys.stderr)
        # Dump the full API of each affected class to aid diagnosis.
        for cls, _ in failures:
            print(f"--- javap {cls} ---", file=sys.stderr)
            subprocess.run(["javap", "-classpath", classes_jar, cls],
                           stderr=subprocess.STDOUT, stdout=sys.stderr)
        sys.exit(1)
    print(f"libbox API verified: all {sum(len(v) for v in spec.values())} "
          "expected signatures present across "
          f"{len(spec)} classes.")
    sys.exit(0)


if __name__ == "__main__":
    main()