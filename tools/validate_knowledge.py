"""Validate an archive or a signed release with its pinned public key."""
import argparse
from pathlib import Path
import subprocess
from knowledge import ROOT, load, Embedder, check, dedup

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("path", type=Path)
parser.add_argument("--public-key", default=ROOT / "wutflow-vision/release-public.der")
args = parser.parse_args()
path = args.path
if path.is_dir():
    subprocess.run(["openssl", "dgst", "-sha256", "-keyform", "DER", "-verify", args.public_key,
                    "-signature", path / "manifest.sig", path / "manifest.json"], check=True)
spec, labels, samples, vectors = load(path)
check(len(dedup(samples, vectors)[0]) == len(samples), "duplicate")
if path.is_dir():
    Embedder(path / "model.tflite")
print(spec, len(labels), "labels", len(samples), "vectors")
