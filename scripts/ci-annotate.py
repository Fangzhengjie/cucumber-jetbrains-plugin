#!/usr/bin/env python3
"""Turns CI failures into GitHub annotations and a job summary, so the cause is visible on the
check itself, not only in the raw log.

  ci-annotate.py core <log>       FAIL: lines of scripts/run-core-tests.sh
  ci-annotate.py junit <dir>...   failed test cases of JUnit XML reports
  ci-annotate.py format           files spotlessApply changed (run after a failed spotlessCheck)
"""
import glob
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

TEST_ROOT = "src/test/kotlin"


def escape(text):
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(text):
    # In a property value the separators themselves have to go as well, or a test name holding a
    # colon or an equals sign would truncate the annotation.
    return escape(text).replace(":", "%3A").replace("=", "%3D")


def annotate(message, title, file=None, line=None):
    location = ""
    if file:
        location = " file=" + escape_property(file) + (",line=" + escape_property(str(line)) if line else "") + ","
    print(f"::error{location or ' '}title={escape_property(title)}::{escape(message)}")


def summary(text):
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as out:
            out.write(text + "\n")
    else:
        print(text)


def core(log):
    with open(log, encoding="utf-8", errors="replace") as f:
        lines = f.read().splitlines()
    failures = [l[len("FAIL: "):] for l in lines if l.startswith("FAIL: ")]
    totals = [l for l in lines if " checks, " in l and l.endswith("failures")]
    for failure in failures[:50]:
        annotate(failure, "CoreTests", f"{TEST_ROOT}/io/github/fangzhengjie/cucumber/CoreTests.kt")
    if failures or not totals:
        body = "\n".join(f"- `{f}`" for f in failures[:50]) or "(no FAIL lines: compilation or setup failed, see the log)"
        summary(f"### Core logic tests failed\n\n{totals[-1] if totals else ''}\n\n{body}\n")
        if not failures:
            tail = "\n".join(lines[-40:])
            annotate(tail, "Core logic tests did not finish")


def junit(dirs):
    failed = []
    for d in dirs:
        for report in sorted(glob.glob(os.path.join(d, "*.xml"))):
            try:
                root = ET.parse(report).getroot()
            except (ET.ParseError, OSError) as error:
                # A report cut short by a crashed JVM says more than a missing annotation does.
                annotate(f"{report}: {error}", "Unreadable test report")
                continue
            for case in root.iter("testcase"):
                problem = case.find("failure")
                if problem is None:
                    problem = case.find("error")
                if problem is None:
                    continue
                cls = case.get("classname", "")
                name = case.get("name", "")
                text = (problem.get("message") or "") + "\n" + (problem.text or "")
                file = f"{TEST_ROOT}/{cls.replace('.', '/')}.kt"
                line = None
                simple = cls.rsplit(".", 1)[-1]
                for trace in (problem.text or "").splitlines():
                    if f"{simple}.kt:" in trace:
                        line = trace.rsplit(f"{simple}.kt:", 1)[1].rstrip(")")
                        break
                annotate(text.strip()[:3000], f"{simple}.{name}", file if os.path.exists(file) else None, line)
                failed.append(f"- `{simple}.{name}`: {(problem.get('message') or '').splitlines()[0][:300] if problem.get('message') else ''}")
    if failed:
        summary("### IDE-layer tests failed\n\n" + "\n".join(failed) + "\n")


def format_diff():
    changed = subprocess.run(["git", "diff", "--name-only"], capture_output=True, text=True).stdout.split()
    diff = subprocess.run(["git", "diff", "--stat", "--patch"], capture_output=True, text=True).stdout
    for file in changed:
        annotate("Not ktfmt-formatted: run ./gradlew spotlessApply", "Formatting", file)
    if not changed:
        annotate("spotlessCheck failed without a formatting diff (setup or download problem); see the log", "Formatting")
    summary("### Formatting check failed\n\nRun `./gradlew spotlessApply`.\n\n```diff\n" + diff[:60000] + "\n```\n")


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "core":
        core(sys.argv[2])
    elif mode == "junit":
        junit(sys.argv[2:])
    elif mode == "format":
        format_diff()
