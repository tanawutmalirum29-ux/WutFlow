"""Run with python -m unittest discover -s tools. No network or game data required."""
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

import numpy as np
from knowledge import DIM, ROOT, load, merge, pack, write_zip, encode, sha


class KnowledgeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name)
        self.model, names, _, _ = load(ROOT / "wutflow-vision/releases/1.0.0")
        self.labels = names[:1]
        self.record = dict(id=names[0]["id"], state="", quality=.9, confirmed=True)
        self.vector = np.eye(1, DIM, dtype="<f4")

    def bundle(self, **kwargs):
        return pack(self.model, self.labels, [{**self.record, **kwargs}], self.vector)

    def test_reject_private_and_unconfirmed_records(self):
        for patch in (dict(confirmed=False), dict(quality=0), dict(grid_coordinates=[2, 7]),
                      dict(image_path="private.png"), dict(username="secret"), dict(state="absent")):
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                self.bundle(**patch)

    def test_deduplicate_and_require_same_version(self):
        a = self.path / "a.wfai"
        b = self.path / "b.wfai"
        write_zip(a, self.bundle(quality=.2))
        write_zip(b, self.bundle())
        spec, names, samples, vectors = merge([a, b])
        self.assertEqual(samples, [self.record])
        c = self.path / "c.wfai"
        write_zip(c, pack(dict(spec, model_version="1.0.1"), names, samples, vectors))
        with self.assertRaises(ValueError):
            merge([a, c])

    def test_fail_closed_even_when_checksums_match(self):
        files = self.bundle()
        files["objects.json"] = encode([dict(self.record, confirmed=False)])
        m = json.loads(files["manifest.json"])
        data = files["objects.json"]
        m["files"]["objects.json"] = dict(bytes=len(data), sha256=sha(data))
        files["manifest.json"] = encode(m)
        path = self.path / "bad.wfai"
        write_zip(path, files)
        with self.assertRaises(ValueError):
            load(path)


class ReleaseSigningEpochTest(unittest.TestCase):
    def test_legacy_and_new_keys_are_distinct_and_not_interchangeable(self):
        root=ROOT / "wutflow-vision"
        old=root / "release-public.der"
        new=root / "release-public-v2.der"
        self.assertNotEqual(old.read_bytes(),new.read_bytes())
        for ver, correct, wrong in [("1.1.0",old,new),("1.2.0",new,old),("1.3.0",new,old),("1.3.1",new,old),("1.4.0",new,old),("1.5.0",new,old),("1.6.0",new,old),("1.6.1",new,old),("1.6.2",new,old)]:
            release=root/"releases"/ver
            def verify(key):
                return subprocess.run(["openssl","dgst","-sha256","-keyform","DER","-verify",str(key),
                    "-signature",str(release/"manifest.sig"),str(release/"manifest.json")],capture_output=True).returncode
            self.assertEqual(verify(correct),0)
            self.assertNotEqual(verify(wrong),0)
        _, labels, samples, _=load(root/"releases/1.2.0/reviewed.wfai")
        self.assertEqual(len(labels),23)
        self.assertEqual(len(samples),223)

    def test_followup_review_has_six_bed_layout_and_293_examples(self):
        root=ROOT / "wutflow-vision/releases/1.3.0"
        _, labels, samples, _=load(root/"reviewed.wfai")
        self.assertEqual(len(labels),23)
        self.assertEqual(len(samples),293)
        layout=json.loads((root/"layout.json").read_text())
        self.assertEqual(layout["version"],"1.2.0")
        self.assertEqual(sum(p["id"]=="plot.field" for p in layout["points"]),6)

    def test_zoom_and_partial_field_release(self):
        root=ROOT / "wutflow-vision/releases/1.3.1"
        _, labels, samples, _=load(root/"reviewed.wfai")
        self.assertEqual(len(labels),23)
        self.assertEqual(len(samples),419)
        layout=json.loads((root/"layout.json").read_text())
        self.assertEqual(layout["version"],"1.3.0")
        self.assertEqual(sum(p["id"]=="plot.field" for p in layout["points"]),8)

    def test_numbered_layout_is_signed_and_stable(self):
        root=ROOT / "wutflow-vision/releases/1.4.0"
        _, labels, samples, _=load(root/"reviewed.wfai")
        self.assertEqual(len(samples),419)
        p=json.loads((root/"layout.json").read_text())
        self.assertEqual(p["version"],"1.4.0")
        self.assertEqual({x["slot"] for x in p["points"] if x["id"]=="plot.field"},{f"field-{n:02d}" for n in range(1,9)})

    def test_separator_machine_layout_and_review(self):
        root=ROOT/"wutflow-vision/releases/1.5.0"
        _, labels, samples, _=load(root/"reviewed.wfai")
        self.assertEqual(len(samples),521)
        self.assertEqual(len(labels),25)
        self.assertTrue({"machine.sugar_mill","machine.popcorn_pot"} <= {x["id"] for x in labels})
        layout=json.loads((root/"layout.json").read_text())
        self.assertEqual(layout["version"],"1.5.0")
        self.assertEqual(sum(p["id"]=="plot.field" for p in layout["points"]),8)

    def test_dairy_rotation_and_new_layout_release(self):
        root=ROOT/"wutflow-vision/releases/1.6.0"
        _, labels, samples, _=load(root/"reviewed.wfai")
        self.assertEqual(len(samples),595)
        self.assertEqual(len(labels),27)
        self.assertEqual(sum(x["id"]=="machine.dairy" for x in samples),56)
        self.assertEqual(sum(x["id"]=="crop.corn" and x["state"]=="ripe" for x in samples),18)
        layout=json.loads((root/"layout.json").read_text())
        self.assertEqual(layout["version"],"1.6.0")
        self.assertEqual(len(layout["points"]),16)
        self.assertEqual(sum(p["id"]=="machine.dairy" for p in layout["points"]),1)
        self.assertEqual({p["slot"] for p in layout["points"] if p["id"]=="plot.field"},{f"field-{n:02d}" for n in range(1,9)})

    def test_ai_only_updates_keep_permanent_layout_and_old_model(self):
        root=ROOT/"wutflow-vision/releases"
        for ver,count in [("1.6.1",665),("1.6.2",693)]:
            _, labels, samples, _=load(root/ver/"reviewed.wfai")
            self.assertEqual(len(samples),count)
            self.assertEqual(len(labels),27)
            self.assertEqual((root/ver/"layout.json").read_bytes(),(root/"1.6.0"/"layout.json").read_bytes())
            self.assertEqual((root/ver/"model.tflite").read_bytes(),(root/"1.6.0"/"model.tflite").read_bytes())
