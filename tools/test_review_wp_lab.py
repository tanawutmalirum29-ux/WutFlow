import io
import json
from unittest import TestCase
from uuid import uuid4
from zipfile import ZipFile, ZIP_DEFLATED

import review_wp_lab as lab


def uid():
    return str(uuid4())


def package(change=None, extra=None, tamper=False):
    profile = dict(schema=1, game_id="pool", version="1.0.0", coefficients=[2.1, .59, .78, .91, .095])
    model = dict(profile, coefficients=[2.18, .59, .78, .91, .095])
    groups = [uid() for _ in range(3)]
    train = [dict(id=uid(), role="TRAIN", group=groups[i//4], fingerprint=lab.sha(str(i).encode()),
                  measured_pct=52, speed_h_s=1.2, target_pct=60) for i in range(12)]
    batch = lab.sha("/".join(sorted(r["fingerprint"] for r in train)).encode())
    docs = {"manifest.json":dict(schema=1, app="1.0.14", package_id=uid(), model_id=uid(), game_id="pool",
                                kind="wp-lab-review", processor="wp-lab-v1", original=profile, files=sorted(lab.FILES)),
            "baseline_profile.json":profile, "physics_profile.json":model,
            "model_weights.json":dict(type="float64", size=5, values=model["coefficients"]),
            "compatibility.json":dict(schema=1, kind="wp-lab-review", min_app_code=109, device_controls=False,
                                      official_install=False),
            "training_summary.json":dict(batch=batch, groups=3, shots=12, source=profile, config=lab.CONFIG),
            "training_history.jsonl":train, "failure_cases.jsonl":[],
            "evaluation_config.json":lab.CONFIG, "data_manifest.json":dict(train_sha256=batch, cases=list(train)),
            "test_report.json":dict(status="PENDING"), "validation_report.json":dict(status="PENDING"),
            "parameter_diff.json":dict(field="speed", change=.08)}
    if change:
        change(docs)
    data = {}
    for name, row in docs.items():
        text = "\n".join(map(json.dumps, row)) if name.endswith("jsonl") else json.dumps(row)
        data[name] = text.encode()
    data["README_TH.md"] = "ตรวจข้อมูล".encode()
    data["checksums.sha256"] = "\n".join(lab.sha(raw)+"  "+k for k, raw in data.items()).encode()
    if tamper:
        data["README_TH.md"] += b"."
    out = io.BytesIO()
    with ZipFile(out, "w", ZIP_DEFLATED) as z:
        for name, raw in data.items():
            z.writestr(name, raw)
        if extra:
            z.writestr(extra, b"extra")
    return out.getvalue()


class ReviewTest(TestCase):
    def test_read_only_pending_and_no_approval(self):
        r = lab.review(package())
        self.assertFalse(r["approval"])
        self.assertEqual(r["test"], "PENDING")
        self.assertEqual(r["reproduced_speed"], 2.18)
        self.assertTrue(r["original_current"])

    def test_altered_zip_and_untrusted_files(self):
        for blob in [package(tamper=True), package(extra="../evil"), package(extra="run.sh"),
                     package(extra="/abs"), package(extra="other.zip")]:
            with self.assertRaises(ValueError):
                lab.review(blob)

    def test_rehashed_but_unsupported_invalid_or_not_reproducible(self):
        for change in (lambda d: d["manifest.json"].update(schema=2),
                       lambda d: d["compatibility.json"].update(min_app_code=999),
                       lambda d: d["compatibility.json"].update(device_controls=True),
                       lambda d: d["model_weights.json"].update(size=6),
                       lambda d: d["model_weights.json"].update(values=[float("inf")]*5),
                       lambda d: d["model_weights.json"].update(values=[float("nan")]*5),
                       lambda d: d["physics_profile.json"].update(coefficients=[10.0]*5),
                       lambda d: d["training_history.jsonl"][0].update(measured_pct=400),
                       lambda d: [r.update(speed_h_s=.1) for r in d["training_history.jsonl"]]):
            with self.assertRaises(ValueError):
                lab.review(package(change))

    def test_group_leakage_and_duplicate_sample(self):
        def leak(d):
            rows = d["data_manifest.json"]["cases"]
            rows.append(dict(rows[0], id=uid(), role="TEST", fingerprint="a"*64))
        with self.assertRaisesRegex(ValueError, "group leakage"):
            lab.review(package(leak))
        with self.assertRaisesRegex(ValueError, "duplicate"):
            lab.review(package(lambda d: d["data_manifest.json"]["cases"].append(d["training_history.jsonl"][0])))

    def test_duplicate_keys_and_wrong_receipt(self):
        with self.assertRaises(ValueError):
            lab.decode('{"schema":1,"schema":2}')
        with self.assertRaises(ValueError):
            lab.review(package(), uid())
