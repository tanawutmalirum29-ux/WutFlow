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
        version,base=data["version"],data["base_version"]
        new_schema=5 if data["min_app_version_code"]>=34 else 4
        base_schema=5 if tuple(map(int,base.split(".")))>=(1,6,5) else 4 if tuple(map(int,base.split(".")))>=(1,6,3) else 3
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);vision=root/"wutflow-vision"
            dest=vision/"releases"/version;old=vision/"releases"/base
            public=vision/"release-public-v3.der"
            old.parent.mkdir(parents=True)
            shutil.copytree(ROOT/"wutflow-vision/releases"/base,old)
            shutil.copy2(ROOT/"wutflow-vision/release-public-v3.der",public)
            shutil.copy2(ROOT/"wutflow-vision/release-public-v2.der",vision/"release-public-v2.der")
            pointer=vision/f"latest-v{base_schema}.json";new_pointer=vision/f"latest-v{new_schema}.json"
            req=ROOT/"tools/ai-release-request.json"
            (root/"tools/ai-candidates").mkdir(parents=True)
            shutil.copy2(req,root/"tools/ai-release-request.json")
            shutil.copytree(ROOT/"tools/ai-candidates"/version,root/"tools/ai-candidates"/version)
            base_min=json.loads((old/"manifest.json").read_text())["min_app_version_code"]
            pointer.write_bytes(encode({"schema":base_schema,"version":base,"min_app_version_code":base_min}))
            self.assertFalse(prepare(root))
            if data.get("layout_only"):
                candidate=root/"tools/ai-candidates"/version/"layout.json"
                original=candidate.read_bytes()
                no_change=json.loads((old/"layout.json").read_text())
                no_change["version"]=version
                candidate.write_bytes(encode(no_change))
                with self.assertRaisesRegex(ValueError,"must change geometry"):
                    prepare(root)
                candidate.write_bytes(original)
                correction=root/"tools/ai-release-request.json"
                original_request=correction.read_bytes()
                correction.write_bytes(encode(dict(data,reviewed=["invalid.wfai"])))
                with self.assertRaisesRegex(ValueError,"layout-only cannot modify"):
                    prepare(root)
                correction.write_bytes(original_request)
            if data.get("remove_reviewed_ids"):
                correction=root/"tools/ai-release-request.json"
                original=correction.read_bytes()
                correction.write_bytes(encode(dict(data,remove_reviewed_ids=["crop.corn"])))
                with self.assertRaisesRegex(ValueError,"read-only recognized"):
                    prepare(root)
                correction.write_bytes(original)
            key=root/"ephemeral-test-only.pem"
            subprocess.run(["openssl","ecparam","-genkey","-name","prime256v1","-noout","-out",str(key)],check=True)
            baseline=pointer.read_bytes()
            with self.assertRaisesRegex(ValueError,"does not match pinned"):
                prepare(root,key)
            self.assertEqual(pointer.read_bytes(),baseline)
            self.assertEqual(new_pointer.exists(),new_pointer==pointer)
            self.assertFalse(dest.exists())
            # Only this discarded test root gets an ephemeral signer.
            subprocess.run(["openssl","pkey","-in",str(key),"-pubout","-outform","DER","-out",str(public)],check=True)
            if base_schema>=4:
                subprocess.run(["openssl","dgst","-sha256","-sign",str(key),"-out",str(old/"manifest.sig"),str(old/"manifest.json")],check=True)
            old_files={p.name:p.read_bytes() for p in old.iterdir()}
            self.assertTrue(prepare(root,key))
            verify(dest,public)
            self.assertEqual(json.loads(new_pointer.read_text())["version"],version)
            self.assertEqual(json.loads(new_pointer.read_text())["schema"],new_schema)
            if new_pointer!=pointer:self.assertEqual(pointer.read_bytes(),baseline)
            self.assertEqual({p.name:p.read_bytes() for p in old.iterdir()},old_files)
            self.assertEqual((dest/"embeddings.bin").read_bytes(),(old/"embeddings.bin").read_bytes())
            self.assertEqual(load(dest/"reviewed.wfai")[0],load(old/"reviewed.wfai")[0])
            if data.get("layout_only"):
                self.assertEqual((dest/"reviewed.wfai").read_bytes(),(old/"reviewed.wfai").read_bytes())
                self.assertEqual((dest/"labels.json").read_bytes(),(old/"labels.json").read_bytes())
            removed=set(data.get("remove_reviewed_ids",[]))
            if removed:
                import collections,hashlib
                _,old_labels,old_records,old_vectors=load(old/"reviewed.wfai")
                _,new_labels,new_records,new_vectors=load(dest/"reviewed.wfai")
                def identities(records,vectors):
                    return collections.Counter((json.dumps(r,sort_keys=True),hashlib.sha256(v.tobytes()).hexdigest())
                        for r,v in zip(records,vectors) if r["id"] not in removed)
                self.assertFalse(any(r["id"] in removed for r in new_records))
                self.assertFalse(any(x["id"] in removed for x in new_labels))
                self.assertFalse(any(x["id"] in removed for x in load(dest)[1]))
                self.assertFalse(identities(old_records,old_vectors)-identities(new_records,new_vectors))
            self.assertFalse(prepare(root,key))
