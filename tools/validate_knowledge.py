"""Validate an archive or a signed release with its pinned public key."""
import argparse
from pathlib import Path
import subprocess
import json
from knowledge import ROOT, load, Embedder, check, dedup

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("path", type=Path)
parser.add_argument("--public-key", type=Path)
args = parser.parse_args()
path = args.path
if path.is_dir():
    manifest=json.loads((path / "manifest.json").read_text())
    modern=tuple(map(int,manifest["ai_version"].split("."))) >= (1,2,0)
    epoch3=tuple(map(int,manifest["ai_version"].split("."))) >= (1,6,3)
    key=args.public_key or ROOT / "wutflow-vision" / ("release-public-v3.der" if epoch3 else "release-public-v2.der" if modern else "release-public.der")
    subprocess.run(["openssl", "dgst", "-sha256", "-keyform", "DER", "-verify", key,
                    "-signature", path / "manifest.sig", path / "manifest.json"], check=True)
spec, labels, samples, vectors = load(path)
check(len(dedup(samples, vectors)[0]) == len(samples), "duplicate")
if path.is_dir():
    Embedder(path / "model.tflite")
print(spec, len(labels), "labels", len(samples), "vectors")
