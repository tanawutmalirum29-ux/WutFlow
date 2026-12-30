"""Restore exact retired signed packs temporarily for regression tests, from Git history.

Only an explicit test fixture set is materialized; never run during publishing.
The current signed release and live download channels are not changed.
"""
import json
import subprocess
import tarfile
import io
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VISION = ROOT / "wutflow-vision"
FIXTURES = {"1.0.0", "1.1.0", "1.2.0", "1.3.0", "1.3.1", "1.4.0",
            "1.5.0", "1.6.0", "1.6.1", "1.6.2", "1.7.1", "1.7.6", "1.7.12"}

def main():
    retirement = json.loads((VISION / "retired-downloads.json").read_text())
    commit = retirement["archive_commit"]
    retired = set(retirement["versions"])
    for version in sorted(FIXTURES & retired):
        folder = VISION / "releases" / version
        if folder.is_dir():
            continue
        relative = folder.relative_to(ROOT).as_posix()
        data = subprocess.check_output(["git", "archive", commit, relative], cwd=ROOT)
        with tarfile.open(fileobj=io.BytesIO(data)) as archive:
            archive.extractall(ROOT, filter="data")
        print("Restored historical test fixture:", version)

if __name__ == "__main__":
    main()
