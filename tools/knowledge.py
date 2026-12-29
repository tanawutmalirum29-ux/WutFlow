"""WFAI v1. Archives contain only reviewed labels and unit vectors, never farm rows."""
import hashlib
import json
import re
import zipfile
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
DIM = 576
PRE = {"version": "rgb-nearest-v1", "shape": [1, 224, 224, 3], "color": "RGB",
       "resize": "nearest-half-pixel", "range": [0, 255], "dtype": "float32",
       "in_graph": "x/127.5-1", "weights": "float16", "pooling": "global_average",
       "output": [1, DIM], "normalize": "L2"}
DEFAULTS = {"high": 0.85, "medium": 0.66, "margin": 0.07}
MAX = 2048
DATA = {"labels.json", "objects.json", "embeddings.bin"}
EXTRA_RELEASE = {"reviewed.wfai", "proposals.json", "layout.json"}
RELEASE = DATA | {"model.tflite", "preprocessing.json", "thresholds.json", "LICENSE"}
INVENTORY_IDS = {"review.inventory_wheat", "review.inventory_corn", "review.inventory_soybean", "review.inventory_sugarcane", "review.inventory_carrot", "review.inventory_tomato"}
PICKER_IDS = {"review.seed_wheat", "review.seed_corn", "review.seed_soybean", "review.seed_sugarcane", "review.seed_carrot"}
KINDS = set("PLOT HOUSE BOARD BARN SILO MACHINE PEN COW_PEN CHICKEN_PEN TREE STORAGE SHOP ROAD WATER OTHER SOIL RIPE GROWING FEED_MILL BAKERY TRUCK MENU".split())


def check(ok, message):
    if not ok:
        raise ValueError(message)


def version(v):
    check(re.fullmatch(r"(0|[1-9]\d{0,5})(\.(0|[1-9]\d{0,5})){2}", v), "bad version")
    return v


def encode(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2, allow_nan=False) + "\n").encode()


def sha(data):
    return hashlib.sha256(data).hexdigest()


def fingerprint(model, model_version):
    return dict(model_id="mobilenetv3-small", model_version=version(model_version),
                model_checksum=sha(model), preprocessing_version=PRE["version"], embedding_dimension=DIM)


def label(obj):
    fields = ("id", "name_th", "name_en", "category", "kind", "states")
    clean = {key: obj[key] for key in fields}
    check(re.fullmatch(r"[a-z][a-z0-9_]{0,31}\.[a-z0-9_-]{1,48}", obj["id"]), "bad id")
    check(obj["kind"] in KINDS and isinstance(obj["states"], list) and len(obj["states"]) <= 24, "bad type")
    for text in [obj["name_th"], obj["name_en"], obj["category"], *obj["states"]]:
        check(isinstance(text, str) and 1 <= len(text.encode("utf-16-le")) <= 140
              and text.strip() and not re.search(r"[\x00-\x1f\x7f-\x9f]", text), "bad label")
    return clean


def validate(labels, samples, vectors):
    check(len(samples) <= MAX and len(labels) <= MAX and vectors.shape == (len(samples), DIM), "size")
    check(np.all(np.abs(np.linalg.norm(vectors, axis=1) - 1) < 0.001), "expected unit vectors")
    by_id = {item["id"]: label(item) for item in labels}
    check(len(by_id) == len(labels) and list(by_id.values()) == labels, "duplicate/unsafe metadata")
    for item in samples:
        check(set(item) == {"id", "state", "confirmed", "quality"} and item["confirmed"] is True, "unconfirmed")
        check(0.0 < item["quality"] <= 1.0 and item["quality"] >= .1, "poor quality")
        check(item["state"] in ["", *by_id[item["id"]]["states"]], "invalid state")
    return by_id


def dedup(samples, vectors):
    keep = []
    for i in sorted(range(len(samples)), key=lambda k: -samples[k]["quality"]):
        if keep:
            near = np.flatnonzero(np.einsum("ij,j->i", vectors[keep], vectors[i]) >= .999)
            if near.size:
                for j in near:
                    for field in ("id", "state"):
                        check(samples[keep[j]][field] == samples[i][field], "conflicting duplicates")
                continue
        keep.append(i)
    return [samples[i] for i in keep], vectors[keep]


def pack(model, labels, samples, vectors, extra=None, **versions):
    vectors = np.asarray(vectors, dtype="<f4").reshape(-1, DIM)
    validate(labels, samples, vectors)
    samples, vectors = dedup(samples, vectors)
    files = {"labels.json": encode(labels), "objects.json": encode(samples),
             "embeddings.bin": vectors.tobytes(), **(extra or {})}
    manifest = dict(schema=1, model=model, count=len(samples), **versions,
                    files={k: {"bytes": len(v), "sha256": sha(v)} for k, v in files.items()})
    files["manifest.json"] = encode(manifest)
    return files


def write_zip(path, files):
    with zipfile.ZipFile(path, "x", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in files.items():
            archive.writestr(name, data)


def load(path):
    path = Path(path)
    if path.is_dir():
        manifest = json.loads((path / "manifest.json").read_bytes())
        listed = set(manifest["files"])
        check(RELEASE <= listed <= RELEASE | EXTRA_RELEASE, "unexpected release files")
        files = {k: (path / k).read_bytes() for k in listed | {"manifest.json"}}
    else:
        with zipfile.ZipFile(path) as archive:
            check(sorted(archive.namelist()) == sorted(DATA | {"manifest.json"}), "unexpected files")
            check(sum(i.file_size for i in archive.infolist()) <= 10_000_000, "archive too large")
            files = {k: archive.read(k) for k in archive.namelist()}
    manifest = json.loads(files.pop("manifest.json"))
    check(manifest["schema"] == 1 and set(manifest["files"]) == set(files), "schema")
    for name, content in files.items():
        check(manifest["files"][name] == dict(bytes=len(content), sha256=sha(content)), "checksum: " + name)
    model = manifest["model"]
    expected = fingerprint(b"", model["model_version"])
    check(model == dict(expected, model_checksum=model["model_checksum"])
          and re.fullmatch("[a-f0-9]{64}", model["model_checksum"]), "incompatible model")
    if path.is_dir():
        check(sha(files["model.tflite"]) == model["model_checksum"] and
              json.loads(files["preprocessing.json"]) == PRE, "model/preprocessing mismatch")
        version(manifest["ai_version"])
        version(manifest["database_version"])
        if listed & EXTRA_RELEASE:
            check({"reviewed.wfai","proposals.json"} <= listed and isinstance(manifest.get("min_app_version_code"), int)
                  and manifest["min_app_version_code"] >= 15, "incomplete OTA snapshot")
            with zipfile.ZipFile(path / "reviewed.wfai") as archive:
                check(set(archive.namelist()) == DATA | {"manifest.json"}, "review archive")
            rmodel, rlabels, rsamples, _ = load(path / "reviewed.wfai")
            check(rmodel == model and rsamples and all(x["state"] != "preview" for x in rsamples)
                  and all(x["category"] in {"animal","building","machine","crop","product"}
                          or (manifest["min_app_version_code"] >= 34 and x["kind"] == "MENU" and
                              ((x["category"] == "picker" and x["id"] in PICKER_IDS) or
                               (x["category"] == "inventory" and x["id"] in INVENTORY_IDS)))
                          for x in rlabels), "review snapshot")
            validate_proposals(json.loads(files["proposals.json"]))
            if "layout.json" in listed:
                check(manifest["min_app_version_code"] >= 16, "layout requires app 0.6.5+")
                validate_layout(json.loads(files["layout.json"]))
        t = json.loads(files["thresholds.json"])
        check(0 < t["medium"] < t["high"] <= 1 and 0 < t["margin"] <= 1, "thresholds")
    labels = json.loads(files["labels.json"])
    samples = json.loads(files["objects.json"])
    vectors = np.frombuffer(files["embeddings.bin"], dtype="<f4").reshape(-1, DIM)
    check(len(samples) == manifest["count"], "count")
    validate(labels, samples, vectors)
    return model, labels, samples, vectors


def validate_proposals(obj):
    import math
    check(set(obj) == {"schema","coop","badge"} and obj["schema"] == 1, "proposal schema")
    for kind in ("coop","badge"):
        p = obj[kind]
        check(set(p) == {"weights","bias","cutoff"} and len(p["weights"]) == 9, "proposal shape")
        check(all(isinstance(x,(float,int)) and math.isfinite(x) and -100 <= x <= 100
                  for x in p["weights"]+[p["bias"]]), "proposal coefficients")
        check(.10 <= p["cutoff"] <= .99, "proposal cutoff")

def validate_layout(root):
    import math
    check(set(root)=={"schema","version","points"} and root["schema"]==1, "layout schema")
    version(root["version"])
    points=root["points"]
    check(isinstance(points,list) and 2<=len(points)<=80, "layout size")
    slots=set()
    for p in points:
        check(set(p)=={"slot","id","name","x","y","w","h"} and re.fullmatch(r"[a-z0-9_-]{1,32}",p["slot"])
              and p["slot"] not in slots and re.fullmatch(r"[a-z][a-z0-9_]{0,31}\.[a-z0-9_-]{1,48}",p["id"]), "layout identifiers")
        slots.add(p["slot"])
        check(isinstance(p["name"],str) and 1<=len(p["name"])<=70 and not re.search(r"[\x00-\x1f\x7f-\x9f]",p["name"]), "layout label")
        check(all(isinstance(p[k],(int,float)) and math.isfinite(p[k]) and -40<=p[k]<=40 for k in ("x","y")) and
              all(isinstance(p[k],(int,float)) and math.isfinite(p[k]) and .1<=p[k]<=12 for k in ("w","h")), "layout geometry")

def canonical_label(obj):
    # Rename only this known identity when assembling new packages.
    # Validation/verification of older immutable manifests stays byte-exact.
    return dict(obj, name_th="ยุ้งฉาง") if obj["id"]=="building.silo" else obj

def add_label(labels, obj):
    obj=canonical_label(obj)
    previous = canonical_label(labels.setdefault(obj["id"], obj))
    # A newer catalog can add states like "preview" to a known type.
    check(dict(previous, states=obj["states"]) == obj, "conflicting label: " + obj["id"])
    labels[obj["id"]] = label(dict(obj, states=list(dict.fromkeys(previous["states"] + obj["states"]))))


def merge(paths):
    model, labels, samples, matrices = None, {}, [], []
    for path in paths:
        spec, names, records, matrix = load(path)
        check(model is None or model == spec, "different model/preprocessing: re-embed originals")
        model = spec
        for obj in names:
            add_label(labels, obj)
        samples.extend(records)
        check(len(samples) <= MAX, "too many samples")
        matrices.append(matrix)
    samples, vectors = dedup(samples, np.concatenate(matrices))
    return model, list(labels.values()), samples, vectors


class Embedder:
    def __init__(self, path):
        from ai_edge_litert.interpreter import Interpreter
        self.engine = Interpreter(model_path=str(path), num_threads=1)
        self.engine.allocate_tensors()
        self.input, = self.engine.get_input_details()
        self.output, = self.engine.get_output_details()
        for tensor, shape in [(self.input, PRE["shape"]), (self.output, PRE["output"])]:
            check(list(tensor["shape"]) == shape and tensor["dtype"] == np.float32
                  and tensor["quantization"] == (0.0, 0), "unexpected tensor")
        check(not any(op["op_name"] == "SOFTMAX" for op in self.engine._get_ops_details()), "classifier")

    def __call__(self, image):
        rgb = np.asarray(image.convert("RGB"))
        sample = lambda size: (2 * np.arange(224) + 1) * size // 448
        crop = rgb[sample(rgb.shape[0])[:, None], sample(rgb.shape[1])]
        self.engine.set_tensor(self.input["index"], crop[None].astype(np.float32))
        self.engine.invoke()
        vector = self.engine.get_tensor(self.output["index"])[0]
        norm = np.linalg.norm(vector)
        check(np.isfinite(norm) and norm > 1e-6, "invalid embedding")
        return vector / norm
