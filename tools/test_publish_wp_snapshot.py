import copy
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

from publish_wp_snapshot import package, publish, verify, ROOT


class WPReleaseTests(unittest.TestCase):
    def test_strict_package_and_version(self):
        request=json.loads((ROOT/"tools/wp-release-request.json").read_bytes())
        self.assertEqual(package(request)[0],"1.0.0")
        for field,value in [("game_id","hayday"),("version","01.0.1"),("coefficients",[2.1,.59,.78,.91,1.0])]:
            bad=copy.deepcopy(request)
            bad["model"][field]=value
            with self.assertRaises(ValueError): package(bad)
        bad=copy.deepcopy(request)
        bad["min_app_version_code"]=51
        with self.assertRaises(ValueError): package(bad)

    def test_fixture_sign_verify_immutable_and_downgrade(self):
        # Ephemeral test-only key; never the production trust anchor.
        with tempfile.TemporaryDirectory() as d:
            d=Path(d)
            key=d/"test-only.pem"
            pin=d/"test-only.der"
            subprocess.run(["openssl","genpkey","-algorithm","EC","-pkeyopt","ec_paramgen_curve:P-256","-out",key],check=True,capture_output=True)
            subprocess.run(["openssl","pkey","-in",key,"-pubout","-outform","DER","-out",pin],check=True,capture_output=True)
            req=d/"request.json"
            req.write_bytes((ROOT/"tools/wp-release-request.json").read_bytes())
            root=d/"wp"
            publish(req,root,pin,key)
            old=root/"releases/1.0.0"
            self.assertEqual(verify(old,pin),(root/"latest-v1.json").read_bytes())
            sig=(old/"manifest.sig").read_bytes()
            publish(req,root,pin,key)
            self.assertEqual(sig,(old/"manifest.sig").read_bytes())
            model=json.loads(req.read_bytes())
            model["model"]["coefficients"][0]=2.2
            req.write_text(json.dumps(model))
            with self.assertRaises(ValueError): publish(req,root,pin,key)
            model["model"]["version"]="1.0.1"
            req.write_text(json.dumps(model))
            publish(req,root,pin,key)
            self.assertEqual("1.0.1",json.loads((root/"latest-v1.json").read_bytes())["version"])
            req.write_bytes((ROOT/"tools/wp-release-request.json").read_bytes())
            with self.assertRaises(ValueError): publish(req,root,pin,key)
            m=root/"releases/1.0.1/model.json"
            m.write_bytes(m.read_bytes()+b" ")
            with self.assertRaises(ValueError): verify(m.parent,pin)
