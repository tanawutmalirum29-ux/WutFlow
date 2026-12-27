"""Run with python -m unittest discover -s tools. No network or game data required."""
import json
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
