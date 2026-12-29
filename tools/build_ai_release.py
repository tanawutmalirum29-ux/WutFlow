"""Build a new immutable, signed release. Keep signing keys outside the repository."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from knowledge import ROOT, DEFAULTS, PRE, Embedder, fingerprint, version, encode, check, label, pack, merge, add_label, write_zip, validate_proposals, validate_layout, load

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
parser.add_argument("--reviewed", nargs="+", help="complete set of read-only WFAI training packs")
parser.add_argument("--proposals", type=Path, help="trained proposal coefficients, schema 1")
parser.add_argument("--min-app-code", type=int, default=15)
parser.add_argument("--layout", type=Path, help="reviewed standard layout JSON (requires app code >=16)")
args = parser.parse_args()
modern = tuple(map(int,args.version.split("."))) >= (1,2,0)
epoch3 = tuple(map(int,args.version.split("."))) >= (1,6,3)
check(not epoch3 or args.min_app_code>=31,"AI v3 signing epoch requires app code 31+")
check(not modern or (args.reviewed and args.min_app_code>=18), "new signing epoch requires app code 18+ and full snapshot")
check(bool(args.reviewed)==bool(args.proposals), "OTA requires both reviewed knowledge and proposals")
check(not args.layout or (args.reviewed and args.min_app_code>=16), "layout requires full OTA snapshot and app code 16+")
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
        add_label(catalog, obj)
thresholds = json.loads(args.thresholds.read_bytes()) if args.thresholds else DEFAULTS
check(0 < thresholds["medium"] < thresholds["high"] <= 1 and 0 < thresholds["margin"] <= 1, "thresholds")
extra = {}
if args.reviewed:
    rmodel, rlabels, rsamples, rvectors = merge(args.reviewed)
    check(rmodel == spec and rsamples and all(x["state"] != "preview" for x in rsamples)
          and all(x["category"] in {"animal","building","machine","crop","product"} for x in rlabels), "invalid review-only data")
    validate_proposals(json.loads(args.proposals.read_bytes()))
    # A layout-only release can reuse the already validated immutable review pack.
    # Keeping its exact SHA-256 avoids redownloading the vector database on device.
    if len(args.reviewed)==1 and Path(args.reviewed[0]).is_file() and len(load(args.reviewed[0])[2])==len(rsamples):
        extra["reviewed.wfai"] = Path(args.reviewed[0]).read_bytes()
    else:
        with tempfile.TemporaryDirectory() as tmp:
            review = Path(tmp) / "reviewed.wfai"
            write_zip(review, pack(spec, rlabels, rsamples, rvectors))
            extra["reviewed.wfai"] = review.read_bytes()
    extra["proposals.json"] = args.proposals.read_bytes()
    check(args.min_app_code >= 15, "OTA minimum app code")
    if args.layout:
        validate_layout(json.loads(args.layout.read_bytes()))
        extra["layout.json"]=args.layout.read_bytes()
files = pack(spec, list(catalog.values()), samples, vectors, {
    "model.tflite": model, "preprocessing.json": encode(PRE),
    "thresholds.json": encode(thresholds), "LICENSE": args.license.read_bytes(), **extra},
    ai_version=args.version, database_version=args.database_version or args.version,
    **({"min_app_version_code": args.min_app_code} if args.reviewed else {}))
dest = args.root / "releases" / args.version
dest.parent.mkdir(exist_ok=True, parents=True)
check(not dest.exists(), "version already exists")
with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
    for name, data in files.items():
        (Path(tmp) / name).write_bytes(data)
    subprocess.run(["openssl", "dgst", "-sha256", "-sign", args.key, "-out", Path(tmp) / "manifest.sig",
                    Path(tmp) / "manifest.json"], check=True)
    # Fail before publication if the configured release key is not the pinned key.
    subprocess.run(["openssl","dgst","-sha256","-keyform","DER","-verify",
        args.root/("release-public-v3.der" if epoch3 else "release-public-v2.der" if modern else "release-public.der"),"-signature",Path(tmp)/"manifest.sig",Path(tmp)/"manifest.json"],check=True)
    Path(tmp).rename(dest)
if epoch3:
    schema=5 if args.min_app_code>=34 else 4
    (args.root / f"latest-v{schema}.json").write_bytes(encode({"schema":schema,"version":args.version,"min_app_version_code":args.min_app_code}))
elif modern:
    (args.root / "latest-v3.json").write_bytes(encode({"schema":3,"version":args.version,"min_app_version_code":args.min_app_code}))
elif args.reviewed:
    (args.root / "latest-v2.json").write_bytes(encode({"schema":2,"version":args.version,"min_app_version_code":args.min_app_code}))
else:
    (args.root / "latest.json").write_bytes(encode({"version": args.version}))
print(dest, len(samples), "vectors")
