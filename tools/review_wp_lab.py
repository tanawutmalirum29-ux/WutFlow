#!/usr/bin/env python3
"""Read-only WP Lab review. No extraction, execution, approval or publication."""
import argparse
import hashlib
import io
import json
import math
import os
from pathlib import Path
import re
import stat
import sys
import subprocess
from publish_wp_snapshot import verify, PIN
from urllib.request import Request, HTTPRedirectHandler, build_opener
from uuid import UUID
import zipfile

ROOT = Path(__file__).resolve().parents[1]
LIMIT = 8 * 1024 * 1024
FILES = set("""manifest.json model_weights.json physics_profile.json baseline_profile.json
parameter_diff.json training_summary.json training_history.jsonl validation_report.json
test_report.json failure_cases.jsonl data_manifest.json evaluation_config.json
compatibility.json README_TH.md checksums.sha256""".split())
BOUNDS = ((1., 3.), (.25, 1.2), (.5, 1.), (.65, 1.), (0., .25))
CONFIG = dict(schema=1, metric="paired_cue_stop_h", min_groups=3, min_shots=12, min_gain_h=.006,
              max_p95_regression_h=.01, max_step_h_s=.08, min_coverage=.8, max_frame_age_ms=200,
              bootstrap_groups=2000, seed=1701, independent_unit="group")


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def number(n, low, high):
    return type(n) in (int, float) and math.isfinite(n) and low <= n <= high


def sha(data):
    return hashlib.sha256(data).hexdigest()


def uid(s):
    return isinstance(s, str) and str(UUID(s)) == s


def decode(raw):
    def unique(items):
        result = dict(items)
        require(len(result) == len(items), "duplicate key")
        return result

    def finite(s):
        x = float(s)
        require(math.isfinite(x), "nonfinite")
        return x

    out = json.loads(raw, object_pairs_hook=unique, parse_constant=finite, parse_float=finite)
    require(isinstance(out, dict), "expected object")
    return out


def unpack(data):
    require(len(data) <= LIMIT and data.startswith(b"PK\x03\x04"), "archive")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        entries = z.infolist()
        require(len(entries) == len(FILES) and {e.filename for e in entries} == FILES, "inventory")
        require(sum(e.file_size for e in entries) <= LIMIT, "size")
        files = {}
        for e in entries:
            mode = e.external_attr >> 16
            require(e.filename == e.orig_filename and not (mode & 0o111) and
                    stat.S_IFMT(mode) in (0, stat.S_IFREG) and not (e.flag_bits & 1) and
                    e.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED), "entry type")
            raw = z.read(e)
            require(b"\0" not in raw and len(raw) == e.file_size, "unexpected binary")
            files[e.filename] = raw
    checks = files.pop("checksums.sha256").decode("ascii").splitlines()
    require(sorted(checks) == sorted(sha(v)+"  "+k for k, v in files.items()), "hash")
    out = {}
    for name, blob in files.items():
        content = blob.decode("utf-8")
        if name.endswith(".json"):
            out[name] = decode(content)
        elif name.endswith(".jsonl"):
            out[name] = [decode(line) for line in content.splitlines()]
    return out


def profile(doc):
    # New active WP profiles carry bounded data-only formula values.
    base={"game_id","schema","coefficients","version"}
    if doc.get("schema")==2:
        from publish_wp_formula import RANGES
        allowed=base | {"parameters","formula_version"}
        require(base | {"parameters"} <= set(doc) <= allowed, "formula profile fields")
        params=doc["parameters"]
        require(isinstance(params,dict) and all(k in RANGES and k not in ("speed","drag","cushion","restitution","spin")
                and number(v,*RANGES[k]) for k,v in params.items()), "formula parameters")
        if "formula_version" in doc:
            require(isinstance(doc["formula_version"],str) and re.fullmatch(r"[0-9]{1,5}(\.[0-9]{1,5}){2}",doc["formula_version"]), "formula version")
    else:
        require(set(doc)==base and type(doc.get("schema")) is int and doc["schema"]==1,"profile")
    require(doc["game_id"]=="pool" and re.fullmatch(r"[0-9]{1,5}(\.[0-9]{1,5}){2}",doc["version"]), "profile")
    v=doc["coefficients"]
    require(isinstance(v,list) and len(v)==len(BOUNDS) and all(number(x,a,b) for x,(a,b) in zip(v,BOUNDS)), "coefficient")
    return v


def split(items):
    groups, seen, index = {}, set(), {}
    for item in items:
        key, group, role, fp = (item[k] for k in ("id", "group", "role", "fingerprint"))
        require(uid(key) and uid(group) and re.fullmatch("[0-9a-f]{64}", fp), "identity")
        require(role in {"TRAIN", "VALIDATION", "TEST"} and groups.setdefault(group, role) == role, "group leakage")
        require(fp not in seen and key not in index, "duplicate evidence")
        seen.add(fp)
        index[key] = (fp, group, role)
    return index


def verify_rows(rows, role, index):
    require(len(rows) == sum(v[2] == role for v in index.values()), "missing cases")
    require(len({r["id"] for r in rows}) == len(rows), "repeated row")
    for r in rows:
        require(index.get(r["id"]) == (r["fingerprint"], r["group"], role) and r["role"] == role, "wrong split")
        for key, low, high in (("measured_pct", 0, 100), ("speed_h_s", .03, 10), ("error_h", 0, 3),
                               ("candidate_error_h", 0, 3), ("target_pct", 1, 100), ("power_delta_pp", -100, 100)):
            require(key not in r or number(r[key], low, high), "invalid "+key)


EFFECTS = {"LAUNCH": (.03, 10.), "DRAG": (.05, 1.2), "TRANSFER": (0., 1.), "REBOUND": (0., 1.),
           "SIDE": (-1., 1.), "FOLLOW": (-1., 1.), "RESIDUAL": (-1., 1.)}


def probe_fit(rows, family):
    weights = {"LINEAR": [0., 0.], "QUADRATIC": [0., 0., 0.],
               "TINY": [0., 1.3, -.9, .1, -1.1, -.3, .1, 1.1, .3, -.1, -1.3, .9, -.1]}[family]
    counts = {}
    for group, _, _ in rows:
        counts[group] = counts.get(group, 0) + 1
    rate = .09 if family == "TINY" else .22
    for _ in range(80):
        gradient = [0.] * len(weights)
        for group, x, y in rows:
            pred, grad = forward(weights, x)
            error = (pred-y) / len(counts) / counts[group]
            for j, value in enumerate(grad):
                gradient[j] += value * error
        for j, value in enumerate(gradient):
            weights[j] -= rate * (value + (.001 * weights[j] if j else 0))
    return weights


def forward(w, power):
    x = 2*power - 1
    if len(w) <= 3:
        grad = [1., x, x*x][:len(w)]
        return sum(a*b for a, b in zip(w, grad)), grad
    pred, grad = w[0], [1.]
    for i in range(1, 11, 3):
        h = math.tanh(w[i]*x+w[i+1])
        delta = (1-h*h)*w[i+2]
        grad.extend((delta*x, delta, h))
        pred += w[i+2]*h
    return pred, grad


def check_probes(report):
    if report is None:
        return []
    require(report["control"] is False and report["scope"] == "TRAIN_DEVELOPMENT" and report["schema"] == 1,
            "probe scope")
    extra = report["inputs"]
    require(0 < len(extra) <= 512 and len(split(extra)) == len(extra), "probe samples")
    require(sha("/".join(row["fingerprint"] for row in extra).encode()) == report["batch"], "probe batch")
    for r in extra:
        require(r["role"] == "TRAIN" and set(r["signals"]) <= EFFECTS.keys(), "probe leakage")
        for key, pair in r["signals"].items():
            require(len(pair) == 2 and number(pair[0], 0, 1) and number(pair[1], *EFFECTS[key]), "probe inputs")
    for name, (lo, hi) in EFFECTS.items():
        model = report[name]
        data = [(r["group"], *r["signals"][name]) for r in extra if name in r["signals"]][-256:]
        groups = list(dict.fromkeys(r[0] for r in data))
        require(model["samples"] == len(data) and model["groups"] == len(groups), "probe counts")
        if model["status"] == "INSUFFICIENT":
            require(not model.get("fits"), "unexpected fit")
            continue
        require(model["status"] == "DEVELOPMENT" and len(groups) >= 4 and model["holdout"] == groups[-1], "holdout")
        train = [r for r in data if r[0] != groups[-1]]
        held = [r for r in data if r[0] == groups[-1]]
        require(len(held) == model["holdout_n"] and len(held) >= 4 and 3 <= len(model["fits"]) <= 9, "comparison")
        sizes = sorted(set((12, len(train)//2, len(train))))
        expected = [(size, family) for size in sizes if size >= 12 and len({r[0] for r in train[:size]}) >= 3
                    and len({int(r[1]*20) for r in train[:size]}) >= 3
                    for family in ("LINEAR", "QUADRATIC", "TINY")]
        require([(fit["n"], fit["family"]) for fit in model["fits"]] == expected, "probe selection")
        for trial in model["fits"]:
            w = probe_fit(train[:trial["n"]], trial["family"])
            require(len(trial["weights"]) == len(w) and all(number(v, -100, 100) and abs(u-v) < 1.e-7
                    for u, v in zip(w, trial["weights"])), "probe weights")
            errors = sorted(abs(min(hi, max(lo, forward(w, x)[0])) - y) for _, x, y in held)
            require(abs(trial["mae"] - sum(errors)/len(errors)) < .0000051 and
                    abs(trial["p95"] - errors[math.ceil(.95*len(errors))-1]) < .0000051, "probe accuracy")
    return extra


def fit(rows, speed):
    by_group = {}
    for r in rows:
        require(number(r["measured_pct"], 10, 100) and number(r["speed_h_s"], .03, 10), "training inputs")
        x = .01*r["measured_pct"]
        cross, square = by_group.get(r["group"], (0., 0.))
        by_group[r["group"]] = cross+x*r["speed_h_s"], square+x*x
    require(len(by_group) >= 3 and len(rows) >= 12, "minimum training evidence")
    mean = sum(x/y for x, y in by_group.values()) / len(by_group)
    return max(1., min(3., speed + max(-.08, min(.08, mean-speed))))


def check_report(report, role, index):
    require(report["status"] in {"PENDING", "PASS", "REGRESSION", "INSUFFICIENT", "COVERAGE"}, "status")
    size = sum(entry[2] == role for entry in index.values())
    if report["status"] == "PENDING":
        require(size == 0 and "cases" not in report, "missing evaluation")
        return
    require(report["role"] == role and report["config"] == CONFIG and report["total"] == size, "evaluation")
    require(number(report["pairs"], 0, size) and number(report["groups"], 0, size), "coverage")
    if role == "VALIDATION":
        rows = report["cases"]
        verify_rows(rows, role, index)
        pairs = [r for r in rows if "error_h" in r and "candidate_error_h" in r]
        require(report["pairs"] == len(pairs) and report["groups"] == len({r["group"] for r in pairs}), "pair count")
        if pairs:
            deltas = {}
            for r in pairs:
                deltas.setdefault(r["group"], []).append(r["error_h"]-r["candidate_error_h"])
            gains = [sum(group)/len(group) for group in deltas.values()]
            require(abs(sum(gains)/len(gains)-report["gain_h"]) < 1e-7, "paired evaluation")
        if report["status"] == "PASS":
            require(not any(r.get("unsafe") or r.get("candidate_scratch") for r in rows)
                    and len(pairs) == sum("error_h" in r for r in rows), "safety or abstention")
    else:
        require("cases" not in report and "group_gains" not in report, "hidden test exposure")
    if report["status"] == "PASS":
        require(report["groups"] >= 3 and report["pairs"] >= 12 and report["pairs"] >= .8*size and
                report["ci95"][0] > .006 and report["p95_regression_h"] <= .01, "unsubstantiated pass")


def review(data, expected_id=None):
    docs = unpack(data)
    manifest, weights = docs["manifest.json"], docs["model_weights.json"]
    require(manifest["schema"] == 1 and manifest["game_id"] == "pool" and manifest["kind"] == "wp-lab-review" and
            manifest["processor"] == "wp-lab-v1" and sorted(manifest["files"]) == sorted(FILES), "manifest")
    require(uid(manifest["model_id"]) and uid(manifest["package_id"]) and
            (expected_id is None or manifest["package_id"] == expected_id), "package id")
    compatibility = docs["compatibility.json"]
    require(compatibility["schema"] == 1 and compatibility["kind"] == "wp-lab-review" and
            compatibility["min_app_code"] == 109 and compatibility["device_controls"] is False and
            compatibility["official_install"] is False, "unsupported compatibility")
    model = profile(docs["physics_profile.json"])
    parent = profile(docs["baseline_profile.json"])
    original = profile(manifest["original"])
    require(weights == {"type":"float64", "size":5, "values":model} and
            all(type(v) in (float, int) for v in weights["values"]), "weights")
    diff = docs["parameter_diff.json"]
    require(model[1:] == parent[1:] == original[1:] and diff["field"] == "speed" and
            abs(model[0]-parent[0]-diff["change"]) < 1e-7 and abs(diff["change"]) <= .080001, "parameter diff")
    index = split(docs["data_manifest.json"]["cases"])
    history = docs["training_summary.json"]
    train = docs["training_history.jsonl"]
    extra = check_probes(history.get("experiments"))
    require(12 <= len(train) <= 512 and len(split(train)) == len(train), "training rows")
    combined = {r["id"]: r for r in train}
    for row in extra:
        previous = combined.setdefault(row["id"], row)
        require(previous["fingerprint"] == row["fingerprint"] and previous["group"] == row["group"] and
                previous.get("signals") == row["signals"], "inconsistent probe row")
    verify_rows(list(combined.values()), "TRAIN", index)
    digest = sha("/".join(sorted(r["fingerprint"] for r in train)).encode())
    require(digest == history["batch"] == docs["data_manifest.json"]["train_sha256"], "training hash")
    require(history["source"] == docs["baseline_profile.json"] and len(train) == history["shots"] and
            len({r["group"] for r in train}) == history["groups"] and
            history["config"] == docs["evaluation_config.json"] == CONFIG, "training metadata")
    fitted = fit(train, parent[0])
    require(abs(fitted-model[0]) <= .0000051, "training not reproducible")
    val, test = docs["validation_report.json"], docs["test_report.json"]
    check_report(val, "VALIDATION", index)
    check_report(test, "TEST", index)
    require(test["status"] == "PENDING" or val["status"] == "PASS", "test without locked validation")
    for case in docs["failure_cases.jsonl"]:
        require(case in val.get("cases", []), "failure not in development data")
    latest = decode((ROOT/"pool-vision/latest-v1.json").read_bytes())["version"]
    require(re.fullmatch(r"[0-9]+(\.[0-9]+){2}", latest), "local reference version")
    channel = verify(ROOT/"pool-vision/releases"/latest, PIN)
    require(channel == (ROOT/"pool-vision/latest-v1.json").read_bytes(), "local reference signature")
    official = decode((ROOT/"pool-vision/releases"/latest/"model.json").read_bytes())
    current = manifest["original"] == official
    compatible = current and test["status"] == val["status"] == "PASS"
    return {"package_id":manifest["package_id"], "sha256":sha(data), "original_current":current,
            "version":latest, "source_speed":parent[0], "reproduced_speed":round(fitted, 5),
            "train":len(train), "development_inputs":len(extra), "validation":val["status"], "test":test["status"],
            "result":"เข้ากันได้กับช่องเดิม" if compatible else "ใช้เป็นหลักฐานเท่านั้น",
            "approval":False, "test_verified_independently":False,
            "next":"ตรวจซ้ำกับข้อสอบอิสระของผู้ตรวจ" if current else "ประเมินใหม่กับรุ่นทางการล่าสุด"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def retrieve(code):
    require(uid(code), "id")
    token = os.getenv("WP_LAB_REVIEW_KEY", "")
    require(re.fullmatch("[a-zA-Z0-9_-]{32,180}", token), "missing WP_LAB_REVIEW_KEY")
    url = "https://wutflow-learning-inbox.tanawutmalirum29.workers.dev/v1/wp-lab/review/"+code
    with build_opener(NoRedirect).open(Request(url, headers={"Authorization":"Bearer "+token}), timeout=30) as r:
        data = r.read(LIMIT+1)
        require(r.status == 200 and sha(data) == r.headers["X-WP-SHA256"], "receipt")
        return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", nargs="?", type=Path)
    parser.add_argument("--id")
    parser.add_argument("--sha256", help="digest from an independent receipt")
    args = parser.parse_args()
    if (args.id is None) == (args.file is None):
        parser.error("specify a file or --id")
    if args.id:
        data = retrieve(args.id)
    else:
        require(args.file.is_file() and args.file.stat().st_size <= LIMIT, "file")
        with args.file.open("rb") as f:
            data = f.read(LIMIT+1)
    require(args.sha256 is None or sha(data) == args.sha256, "receipt mismatch")
    print(json.dumps(review(data, args.id), ensure_ascii=False, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, TypeError, KeyError, IndexError, ArithmeticError, RecursionError,
            zipfile.BadZipFile, RuntimeError, subprocess.CalledProcessError) as error:
        print("ไม่ผ่าน", type(error).__name__, file=sys.stderr)
        sys.exit(1)
