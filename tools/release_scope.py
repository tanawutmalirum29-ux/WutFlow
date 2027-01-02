#!/usr/bin/env python3
"""Classify a narrow WP formula-only diff; uncertainty always uses full CI."""
import argparse
import re
import subprocess
import sys
from pathlib import PurePosixPath

POOL = "app/src/main/java/com/wutflow/app/pool/"
TEST = "app/src/test/java/com/wutflow/app/pool/"
FORMULAS = {POOL + x for x in ("PoolPhysics.kt", "PoolReleaseCurve.kt")}
TARGETED_TEST_CLASSES = (
    "PoolRealCueCalibrationTest", "PoolBankTest", "PoolReplayBankTest",
    "PoolContactTest", "PoolPreviewTest", "PoolPhysicsProfileTest",
)
TARGETED_TESTS = {TEST + x + ".kt" for x in TARGETED_TEST_CLASSES}
VERSION_FILE = "app/build.gradle.kts"
# The infrastructure itself is never fast when it is part of this event.
# These exact non-shipped files may already be in main since the last APK.
INFRA = {
    ".github/workflows/android.yml", ".github/workflows/device-smoke.yml",
    "tools/release_scope.py", "tools/test_release_scope.py",
}


def git(*args):
    return subprocess.check_output(("git", *args), stderr=subprocess.PIPE)


def valid_ref(ref):
    return bool(ref and re.fullmatch(r"(?:[0-9a-f]{40}|v\d+\.\d+\.\d+)", ref))


def doc(path):
    return path in {"README.md", "AGENTS.md"} or path.startswith("docs/") and PurePosixPath(path).suffix == ".md"


def version_info(data):
    text = data.decode("utf-8")
    code = re.findall(r'(?m)^\s*versionCode\s*=\s*(\d+)\s*$', text)
    name = re.findall(r'(?m)^\s*versionName\s*=\s*"(\d+\.\d+\.\d+)"\s*$', text)
    if len(code) != 1 or len(name) != 1:
        raise ValueError("unexpected version declarations")
    normalized = re.sub(r'(?m)^(\s*versionCode\s*=\s*)\d+(\s*)$', r'\g<1>VERSION\2', text)
    normalized = re.sub(r'(?m)^(\s*versionName\s*=\s*")\d+\.\d+\.\d+("\s*)$', r'\g<1>VERSION\2', normalized)
    return int(code[0]), tuple(map(int, name[0].split("."))), normalized


def only_version_bump(old, new):
    a, v, raw = version_info(old)
    b, w, after = version_info(new)
    return raw == after and b > a and w > v


def entries(base, head):
    if not valid_ref(base) or not valid_ref(head):
        raise ValueError("missing or invalid revision")
    subprocess.run(("git", "merge-base", "--is-ancestor", base, head),
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    parts = git("diff", "--name-status", "-z", "--no-renames", base, head, "--").decode("utf-8").split("\0")
    if not parts or parts[-1] != "" or (len(parts)-1) % 2:
        raise ValueError("invalid diff")
    return list(zip(parts[0:-1:2], parts[1:-1:2]))


def classify(base, head, *, cumulative=False):
    changes = entries(base, head)
    formula = False
    incremented = False
    for status, path in changes:
        if doc(path):
            continue
        if cumulative and path in INFRA:
            # Already reviewed workflow-only commit; not part of the APK.
            continue
        if path in FORMULAS and status == "M":
            formula = True
            continue
        if path in TARGETED_TESTS and status in {"A", "M"}:
            continue
        if path == VERSION_FILE and status == "M":
            if not only_version_bump(git("show", f"{base}:{path}"), git("show", f"{head}:{path}")):
                return False, "Gradle changed beyond versionName/versionCode"
            incremented = True
            continue
        return False, f"other change: {path} ({status})"
    if not formula:
        return False, "no formula change"
    if cumulative and not incremented:
        return False, "no new app version relative to published APK"
    return True, "only WP solver/release-curve, targeted tests and version metadata"


def decide(event, base, head, published=None):
    if event not in {"pull_request", "push"}:
        return False, "manual or unsupported event uses full verification"
    try:
        fast, reason = classify(base, head)
        if not fast or event == "pull_request":
            return fast, reason
        if not published or not re.fullmatch(r"v\d+\.\d+\.\d+", published):
            return False, "latest official APK tag unavailable"
        return classify(published, head, cumulative=True)
    except (subprocess.SubprocessError, OSError, ValueError, UnicodeError) as exc:
        # A missing tag, truncated checkout, or malformed input must not skip tests.
        return False, f"could not establish scope ({type(exc).__name__})"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--event", required=True)
    parser.add_argument("--base", default="")
    parser.add_argument("--head", required=True)
    parser.add_argument("--published", default="")
    args = parser.parse_args()
    fast, reason = decide(args.event, args.base, args.head, args.published)
    print(reason, file=sys.stderr)
    print("fast" if fast else "full")


if __name__ == "__main__":
    main()
