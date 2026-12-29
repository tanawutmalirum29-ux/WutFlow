"""Exercise candidate validation and transactional signing in an isolated root."""
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from knowledge import ROOT, encode, load
from publish_ai_snapshot import prepare, request, verify

class ReleaseTests(unittest.TestCase):
    def test_signer_and_immutable_snapshot(self):
        data=request(ROOT)
        version=data["version"]
        base=data["base_version"]
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            vision=root/"wutflow-vision"
            dest=vision/"releases"/version
            old=vision/"releases"/base
            public=vision/"release-public-v2.der"
            old.parent.mkdir(parents=True)
            shutil.copytree(ROOT/"wutflow-vision/releases"/base,old)
            shutil.copy2(ROOT/"wutflow-vision/release-public-v2.der",public)
            pointer=vision/"latest-v3.json"
            req=ROOT/"tools/ai-release-request.json"
            (root/"tools/ai-candidates").mkdir(parents=True)
            shutil.copy2(req,root/"tools/ai-release-request.json")
            shutil.copytree(ROOT/"tools/ai-candidates"/version,root/"tools/ai-candidates"/version)
            pointer.write_bytes(encode({"schema":3,"version":base,"min_app_version_code":data["min_app_version_code"]}))
            # Original signed baseline must verify without any private key.
            self.assertFalse(prepare(root))
            key=root/"ephemeral-test-only.pem"
            subprocess.run(["openssl","ecparam","-genkey","-name","prime256v1","-noout","-out",str(key)],check=True)
            baseline=pointer.read_bytes()
            with self.assertRaisesRegex(ValueError,"does not match pinned"):
                prepare(root,key)
            self.assertEqual(pointer.read_bytes(),baseline)
            self.assertFalse(dest.exists())
            # This substitution lives exclusively in a discarded temporary
            # test root; production key, source history and APK never change.
            subprocess.run(["openssl","pkey","-in",str(key),"-pubout","-outform","DER","-out",str(public)],check=True)
            subprocess.run(["openssl","dgst","-sha256","-sign",str(key),"-out",str(old/"manifest.sig"),str(old/"manifest.json")],check=True)
            old_files={p.name:p.read_bytes() for p in old.iterdir()}
            self.assertTrue(prepare(root,key))
            verify(dest,public)
            self.assertEqual(json.loads(pointer.read_text())["version"],version)
            self.assertEqual({p.name:p.read_bytes() for p in old.iterdir()},old_files)
            self.assertEqual((dest/"embeddings.bin").read_bytes(),(old/"embeddings.bin").read_bytes())
            self.assertEqual(load(dest/"reviewed.wfai")[0],load(old/"reviewed.wfai")[0])
            self.assertFalse(prepare(root,key))
