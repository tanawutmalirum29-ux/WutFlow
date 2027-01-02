import json
from pathlib import Path
import tempfile
import unittest
from publish_wp_formula import package, publish, verify, REQUEST
from publish_wp_snapshot import command

class FormulaTests(unittest.TestCase):
    def setUp(self):
        self.req=json.loads(REQUEST.read_bytes())

    def test_complete_data_only_registry(self):
        v,manifest,data,index=package(self.req)
        self.assertEqual(v,self.req["formula"]["version"])
        self.assertEqual(len(json.loads(data)["values"]),16)
        self.assertEqual(json.loads(index)["min_app_version_code"],self.req["min_app_version_code"])

    def test_unknown_out_of_range_and_incompatible_rejected(self):
        for key,value in [("unknown",1),("release_25",9),("roll_drag",float("nan")),("speed","2.1")]:
            bad=json.loads(REQUEST.read_bytes())
            bad["formula"]["values"][key]=value
            with self.assertRaises(ValueError):package(bad)
        self.req["min_app_version_code"]=178
        with self.assertRaises(ValueError):package(self.req)

    def test_signed_publish_and_immutability(self):
        with tempfile.TemporaryDirectory() as tmp:
            t=Path(tmp); key=t/"key.pem"; pin=t/"pin.der"; root=t/"channel"; request=t/"request.json"
            command("ecparam","-name","prime256v1","-genkey","-noout","-out",key)
            pin.write_bytes(command("pkey","-in",key,"-pubout","-outform","DER"))
            request.write_text(json.dumps(self.req))
            publish(request,root,pin,key)
            version=self.req["formula"]["version"]
            self.assertEqual(verify(root/"releases"/version,pin),(root/"latest-v1.json").read_bytes())
            self.req["formula"]["values"]["roll_drag"]=.1
            request.write_text(json.dumps(self.req))
            with self.assertRaises(ValueError):publish(request,root,pin,key)
            major,minor,patch=map(int,version.split("."))
            next_version=f"{major}.{minor}.{patch+1}"
            self.req["formula"]["version"]=next_version;request.write_text(json.dumps(self.req))
            publish(request,root,pin,key)
            self.assertEqual(json.loads((root/"latest-v1.json").read_bytes())["version"],next_version)
if __name__=="__main__":unittest.main()
