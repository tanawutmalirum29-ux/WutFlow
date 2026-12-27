"""Train quantized nearest-prototype classifiers from WutFlow training exports, offline."""
import argparse
import csv
import io
import re
import struct
from itertools import groupby
from pathlib import Path
from zipfile import ZipFile

SIZE = 96


def examples(path):
    # No files extracted. The app computes the same features on the clean frame and at inference.
    with ZipFile(path) as archive:
        row_info = archive.getinfo("examples.csv")
        if row_info.file_size > 2_000_000:
            raise ValueError("Unexpected training manifest size")
        for row in csv.DictReader(io.StringIO(archive.read(row_info).decode("utf-8"))):
            vector = bytes.fromhex(row["features_u8_hex"])
            if len(vector) != SIZE or not re.fullmatch("[A-Z_]{1,32}", row["label"]):
                raise ValueError("Invalid training row")
            yield row["label"], vector


def distance(a, b):
    return sum((x-y)**2 for x, y in zip(a, b))


def cluster(points, limit):
    """Class-conditional K-means with farthest-first initialization and deterministic ties."""
    unique = sorted(set(points))
    centers = [unique[0]]
    while len(centers) < min(limit, len(unique)):
        furthest = max(unique, key=lambda p: min(distance(p, c) for c in centers))
        if min(distance(furthest, c) for c in centers) < SIZE * 8**2:
            break
        centers.append(furthest)
    for _ in range(25):
        groups = {c: [] for c in centers}
        for p in points:
            nearest = min(centers, key=lambda c: distance(c, p))
            groups[nearest].append(p)
        updated = [bytes(round(sum(column)/len(group)) for column in zip(*group))
                   for group in groups.values() if group]
        if updated == centers:
            break
        centers = updated
    return centers


def train(files, output):
    rows = sorted(example for path in files for example in examples(path))
    centers = []
    for label, group in groupby(rows, key=lambda r: r[0]):
        points = [p for _, p in group]
        learned = cluster(points, min(12, max(1, len(points)//3)))
        centers.extend((label.encode("ascii"), p) for p in learned)
        print(f"{label}   {len(points)} examples   {len(learned)} centers")
    if len(set(label for label, _ in centers)) < 2 or len(centers) > 512:
        raise ValueError("Teach at least two different classes. Maximum 512 centers.")
    with output.open("xb") as f:
        f.write(struct.pack(">4sH", b"WFM1", len(centers)))
        for label, vector in centers:
            f.write(bytes([len(label)]) + label + vector)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("exports", type=Path, nargs="+")
    parser.add_argument("-o", "--output", type=Path, required=True)
    args = parser.parse_args()
    train(args.exports, args.output)
