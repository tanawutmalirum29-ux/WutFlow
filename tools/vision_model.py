#!/usr/bin/env python3
"""Inspect the versioned Google MediaPipe Image Embedder and package only a pinned release."""
import argparse
import hashlib
import os
from pathlib import Path
import struct
from urllib.request import urlopen

URL = ("https://storage.googleapis.com/mediapipe-models/image_embedder/"
       "mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite")


def info(blob):
    """Read Tensor shapes and the embedded TFLite normalization metadata."""
    def value(pos, fmt="I"):
        return struct.unpack_from("<" + fmt, blob, pos)[0]

    def field(obj, n):
        vt = obj - value(obj, "i")
        if 4 + 2 * n >= value(vt, "H"):
            return 0
        off = value(vt + 4 + n * 2, "H")
        return obj + off if off else 0

    def indirect(pos):
        return pos + value(pos)

    def vec(obj, n):
        start = indirect(field(obj, n))
        return start + 4, value(start)

    def entry(obj, n, index=0):
        p, count = vec(obj, n)
        assert 0 <= index < count
        return indirect(p + 4 * index)

    def numbers(obj, n, fmt="i"):
        p, count = vec(obj, n)
        assert count < 100
        return [value(p + 4*i, fmt) for i in range(count)]

    assert blob[4:8] == b"TFL3"
    root = indirect(0)
    graph = entry(root, 2)
    for role in [1, 2]:
        idx, = numbers(graph, role)
        tensor = entry(graph, 0, idx)
        dtype = field(tensor, 1)
        print("Vision tensor", role, numbers(tensor, 0), "type", value(dtype, "B") if dtype else 0, flush=True)
    for i in range(vec(root, 6)[1]):
        record = entry(root, 6, i)
        p, length = vec(record, 0)
        if blob[p:p+length] != b"TFLITE_METADATA":
            continue
        meta_start, _ = vec(entry(root, 4, value(field(record, 1))), 0)
        model = indirect(meta_start)
        graph = entry(model, 3)
        inp = entry(graph, 2)
        norm = indirect(field(entry(inp, 4), 1))
        print("Vision normalization", numbers(norm, 0, "f"), numbers(norm, 1, "f"), flush=True)
        return
    raise ValueError("Expected embedded normalization metadata")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    parser.add_argument("--sha256")
    args = parser.parse_args()
    if args.output and not args.sha256:
        parser.error("A digest is required to package a model")
    if args.output and args.output.exists():
        if hashlib.sha256(args.output.read_bytes()).hexdigest() == args.sha256:
            return
    with urlopen(URL, timeout=60) as response:
        blob = response.read(12 * 1024 * 1024)
    digest = hashlib.sha256(blob).hexdigest()
    print("Vision MobileNetV3 Small", digest, len(blob), flush=True)
    if args.output and digest != args.sha256:
        raise ValueError("Unexpected model digest")
    info(blob)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        tmp = args.output.with_suffix(".tmp")
        tmp.write_bytes(blob)
        os.replace(tmp, args.output)


if __name__ == "__main__":
    main()
