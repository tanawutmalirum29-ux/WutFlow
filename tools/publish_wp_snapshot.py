#!/usr/bin/env python3
"""Validate and publish immutable WP data snapshots with the existing v3 AI key."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PIN = ROOT / "wutflow-vision/release-public-v3.der"
REQUEST = ROOT / "tools/wp-release-request.json"
CHANNEL = ROOT / "pool-vision"
RANGES = ((1, 3), (.25, 1.2), (.5, 1), (.65, 1), (0, .25))
VERSION = r"(0|[1-9][0-9]{0,4})([.](0|[1-9][0-9]{0,4})){2}"


def encoded(value):
    return (json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False) + "\n").encode()


def version(value):
    if not isinstance(value, str) or not re.fullmatch(VERSION, value):
        raise ValueError("invalid WP version")
    return tuple(map(int, value.split(".")))


def package(request):
    if set(request) != {"min_app_version_code", "model"}:
        raise ValueError("unexpected WP request")
    code, model = request["min_app_version_code"], request["model"]
    if type(code) is not int or not 52 <= code <= 2_100_000_000:
        raise ValueError("invalid WP app code")
    if (set(model) != {"game_id", "schema", "version", "coefficients"}
            or model["game_id"] != "pool" or type(model["schema"]) is not int or model["schema"] != 1):
        raise ValueError("invalid WP model format")
    v = model["version"]
    version(v)
    k = model["coefficients"]
    if (not isinstance(k, list) or len(k) != 5
            or any(type(x) not in (int, float) or not lo <= x <= hi for x, (lo, hi) in zip(k, RANGES))):
        raise ValueError("invalid WP coefficients")
    data = encoded(model)
    manifest = encoded(dict(game_id="pool", schema=1, kind="pool-physics-model", version=v,
                            min_app_version_code=code, model=dict(bytes=len(data), sha256=hashlib.sha256(data).hexdigest())))
    channel = encoded(dict(game_id="pool", schema=1, version=v, min_app_version_code=code))
    return v, manifest, data, channel


def command(*args):
    return subprocess.run(["openssl", *map(str, args)], check=True, capture_output=True).stdout


def verify(folder, pin):
    manifest_file, signature, model_file = (folder / f for f in ("manifest.json", "manifest.sig", "model.json"))
    if {f.name for f in folder.iterdir()} != {"manifest.json", "manifest.sig", "model.json"}:
        raise ValueError("unexpected WP snapshot files")
    command("dgst", "-sha256", "-verify", pin, "-keyform", "DER", "-signature", signature, manifest_file)
    manifest, model = json.loads(manifest_file.read_bytes()), json.loads(model_file.read_bytes())
    v, expected, payload, channel = package(dict(min_app_version_code=manifest["min_app_version_code"], model=model))
    if folder.name != v or expected != manifest_file.read_bytes() or payload != model_file.read_bytes():
        raise ValueError("WP snapshot content mismatch")
    return channel


def publish(request=REQUEST, root=CHANNEL, pin=PIN, key=None):
    v, manifest, data, channel = package(json.loads(request.read_bytes()))
    folder = root / "releases" / v
    latest = root / "latest-v1.json"
    if latest.exists():
        prior = json.loads(latest.read_bytes())
        old = prior["version"]
        old_version = version(old)
        if verify(root / "releases" / old, pin) != latest.read_bytes():
            raise ValueError("WP channel mismatch")
        if version(v) < old_version:
            raise ValueError("cannot downgrade WP channel")
    if folder.exists():
        if verify(folder, pin) != channel or (folder / "manifest.json").read_bytes() != manifest or (folder / "model.json").read_bytes() != data:
            raise ValueError("WP versions are immutable")
    elif key is not None:
        if command("pkey", "-in", key, "-pubout", "-outform", "DER") != pin.read_bytes():
            raise ValueError("key does not match current AI v3 public pin")
        (root / "releases").mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=root / "releases") as temporary:
            candidate = Path(temporary) / v
            candidate.mkdir()
            (candidate / "manifest.json").write_bytes(manifest)
            (candidate / "model.json").write_bytes(data)
            (candidate / "manifest.sig").write_bytes(command("dgst", "-sha256", "-sign", key, candidate / "manifest.json"))
            if verify(candidate, pin) != channel:
                raise ValueError("WP verification mismatch")
            candidate.rename(folder)
    if key is not None:
        temp = latest.with_suffix(".tmp")
        temp.write_bytes(channel)
        temp.replace(latest)
    print("WP", v, "validated" if key is None else "signed and verified")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--key", type=Path)
    args = parser.parse_args()
    publish(key=args.key)
