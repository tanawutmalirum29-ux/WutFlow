"""Convert an explicitly reviewed list of private object crops to WFAI."""
import argparse
import json
from pathlib import Path

from PIL import Image
import numpy as np

from knowledge import Embedder, check, label, pack, fingerprint, write_zip


def quality(image):
    a = np.asarray(image.convert("RGB"), dtype=np.int32)
    check(min(a.shape[:2]) >= 6, "too small")
    gray = (a[:, :, 0] + 2*a[:, :, 1] + a[:, :, 2]) // 4
    diff = (4*gray[1:-1, 1:-1] - gray[1:-1, :-2] - gray[1:-1, 2:]
            - gray[:-2, 1:-1] - gray[2:, 1:-1])
    return min(1., float(np.mean(diff.astype(float)**2)) / 160.)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("review", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--model-version", default="1.0.0")
    args = parser.parse_args()
    embed = Embedder(args.model)
    labels, samples, vectors = {}, [], []
    for entry in json.loads(args.review.read_text()):
        check(entry["confirmed"] is True, "confirmation required")
        obj = label(entry["label"])
        check(labels.setdefault(obj["id"], obj) == obj, "label conflict")
        with Image.open(args.review.parent / entry["image"]) as image:
            samples.append(dict(id=obj["id"], state=entry.get("state", ""),
                                confirmed=True, quality=quality(image)))
            vectors.append(embed(image))
    write_zip(args.output, pack(fingerprint(args.model.read_bytes(), args.model_version),
                                list(labels.values()), samples, vectors))


if __name__ == "__main__":
    main()
