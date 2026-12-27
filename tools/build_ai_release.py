"""Build a new immutable, signed release. Keep signing keys outside the repository."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from knowledge import ROOT, DEFAULTS, PRE, Embedder, fingerprint, version, encode, check, label, pack, merge

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("version", type=version)
parser.add_argument("model", type=Path)
parser.add_argument("sources", nargs="*")
parser.add_argument("--model-version", type=version, default="1.0.0")
parser.add_argument("--database-version", type=version)
parser.add_argument("--key", required=True, type=Path)
parser.add_argument("--license", type=Path, default=ROOT / "wutflow-vision/MODEL-LICENSE")
parser.add_argument("--root", type=Path, default=ROOT / "wutflow-vision")
parser.add_argument("--thresholds", type=Path)
args = parser.parse_args()
model = args.model.read_bytes()
spec = fingerprint(model, args.model_version)
Embedder(args.model)
catalog = {}
for path in sorted((ROOT / "vision-library/hayday").rglob("object.json")):
    obj = label(json.loads(path.read_text()))
    catalog[obj["id"]] = obj
samples, vectors = [], []
if args.sources:
    source, labels, samples, vectors = merge(args.sources)
    check(source == spec, "re-embed reviewed crops using new model first")
    for obj in labels:
        check(catalog.setdefault(obj["id"], obj) == obj, "label conflict: " + obj["id"])
thresholds = json.loads(args.thresholds.read_bytes()) if args.thresholds else DEFAULTS
check(0 < thresholds["medium"] < thresholds["high"] <= 1 and 0 < thresholds["margin"] <= 1, "thresholds")
files = pack(spec, list(catalog.values()), samples, vectors, {
    "model.tflite": model, "preprocessing.json": encode(PRE),
    "thresholds.json": encode(thresholds), "LICENSE": args.license.read_bytes()},
    ai_version=args.version, database_version=args.database_version or args.version)
dest = args.root / "releases" / args.version
dest.parent.mkdir(exist_ok=True, parents=True)
check(not dest.exists(), "version already exists")
with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
    for name, data in files.items():
        (Path(tmp) / name).write_bytes(data)
    subprocess.run(["openssl", "dgst", "-sha256", "-sign", args.key, "-out", Path(tmp) / "manifest.sig",
                    Path(tmp) / "manifest.json"], check=True)
    Path(tmp).rename(dest)
(args.root / "latest.json").write_bytes(encode({"version": args.version}))
print(dest, len(samples), "vectors")
