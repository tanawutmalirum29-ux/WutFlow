"""Validate private, user-confirmed WutFlow review inbox entries; never publish automatically.

List/inspect cropped PNGs privately first, then provide explicitly accepted content hashes.
Re-embed the exact crop with the release model before constructing a candidate WFAI pack.
"""
import argparse
import base64
import io
import json
from pathlib import Path
import numpy as np
from PIL import Image
from knowledge import DIM, check, fingerprint, label, pack, sha, version, write_zip, Embedder

KEYS = {"schema", "confirmed", "ai_version", "model", "label", "quality", "embedding_le_f32", "crop_png", "crop_sha256"}


def read_entry(path, spec):
    raw = path.read_bytes()
    check(len(raw) <= 3_000_000 and path.stem == sha(raw), "invalid inbox content hash")
    entry = json.loads(raw)
    check(set(entry) == KEYS and entry["schema"] == 1 and entry["confirmed"] is True, "unapproved or unsafe record")
    version(entry["ai_version"])
    check(entry["model"] == spec, "different model: re-index before accepting")
    name = label(entry["label"])
    state = entry["label"]["state"]
    check(set(entry["label"]) == set(name) | {"state"} and state in ["", *name["states"]] and state != "preview", "invalid review label")
    check(isinstance(entry["quality"], (int, float)) and .1 <= entry["quality"] <= 1., "bad quality")
    vector = np.frombuffer(base64.b64decode(entry["embedding_le_f32"], validate=True), dtype="<f4")
    check(vector.shape == (DIM,) and np.isfinite(vector).all() and abs(np.linalg.norm(vector)-1) < .001, "invalid embedding")
    png = base64.b64decode(entry["crop_png"], validate=True)
    check(len(png) <= 2_000_000 and sha(png) == entry["crop_sha256"], "invalid crop")
    image = Image.open(io.BytesIO(png))
    check(image.format == "PNG" and 12 <= min(image.size) <= max(image.size) <= 1024, "invalid crop dimensions")
    image.load()
    return name, {"id": name["id"], "state": state, "quality": entry["quality"], "confirmed": True}, vector, image


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inbox", type=Path)
    parser.add_argument("model", type=Path)
    parser.add_argument("--model-version", default="1.0.0", type=version)
    parser.add_argument("--accept", nargs="+", help="Only hashes visually reviewed by curator")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--inspect", type=Path, help="Private directory to inspect cropped images")
    args = parser.parse_args()
    spec = fingerprint(args.model.read_bytes(), args.model_version)
    if args.inspect:
        args.inspect.mkdir(mode=0o700, parents=True, exist_ok=True)
    engine = Embedder(args.model) if args.accept else None
    names, samples, vectors = {}, [], []
    accepted = set(args.accept or [])
    for path in sorted(args.inbox.glob("*.json")):
        name, sample, old, image = read_entry(path, spec)
        print(path.stem, name["id"], name["name_th"], sample["state"], image.size)
        if args.inspect:
            image.save(args.inspect / (path.stem + ".png"))
        if path.stem not in accepted:
            continue
        check(name["category"] in {"animal", "building", "machine", "crop", "product"}, "new custom type requires curator mapping before public AI")
        vector = engine(image)
        check(float(vector @ old) >= .995, "image and device vector do not agree")
        check(name["id"] not in names or names[name["id"]] == name, "conflicting labels")
        names[name["id"]] = name
        samples.append(sample); vectors.append(vector)
        accepted.remove(path.stem)
    if args.accept:
        check(not accepted and args.out and samples, "missing accepted entries or output")
        write_zip(args.out, pack(spec, list(names.values()), samples, vectors))
        print("Candidate pack only. Requires review, regression testing, signing and publishing separately.")


if __name__ == "__main__":
    main()
