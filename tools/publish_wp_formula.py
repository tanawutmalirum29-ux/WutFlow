#!/usr/bin/env python3
"""Publish immutable WP formula data; no APK or model-code build."""
import argparse
import hashlib
import json
from pathlib import Path
import tempfile
from publish_wp_snapshot import command, encoded, version, PIN, ROOT

REQUEST=ROOT/"tools/wp-formula-request.json"
CHANNEL=ROOT/"pool-vision/formulas"
ENGINE="wp-formula-v1"
MIN_APP=179
RANGES={
    "speed":(1,3),"drag":(.25,1.2),"cushion":(.5,1),"restitution":(.65,1),"spin":(0,.25),
    "release_offset":(0,.1485),"centre_slide_drag":(1.1,2.1),"roll_drag":(.025,.25),
    "impact_normal":(.25,1),"impact_tangent":(.25,1),"square_return":(.35,.75),
    "release_25":(.60,.83),"release_30":(.84,1.10),"release_50":(1.11,2),
    "release_75":(2.01,3.5),"release_100":(3.51,6),
}

def package(request):
    if set(request)!={"min_app_version_code","formula"}:
        raise ValueError("unexpected formula request")
    code,formula=request["min_app_version_code"],request["formula"]
    if type(code) is not int or code<MIN_APP or code>2_100_000_000:
        raise ValueError("invalid minimum app code")
    if (set(formula)!={"game_id","schema","engine","version","values"} or
        formula["game_id"]!="pool" or type(formula["schema"]) is not int or formula["schema"]!=1 or formula["engine"]!=ENGINE):
        raise ValueError("unknown formula engine")
    v=formula["version"];version(v)
    vals=formula["values"]
    if set(vals)!=set(RANGES) or any(type(x) not in (int,float) or not RANGES[k][0]<=x<=RANGES[k][1] or round(x,5)!=x for k,x in vals.items()):
        raise ValueError("invalid or unknown formula values")
    data=encoded(formula)
    index=dict(game_id="pool",schema=1,engine=ENGINE,version=v,min_app_version_code=code)
    manifest=encoded(index|{"payload":dict(bytes=len(data),sha256=hashlib.sha256(data).hexdigest())})
    return v,manifest,data,encoded(index)

def verify(folder,pin):
    if {p.name for p in folder.iterdir()}!={"manifest.json","manifest.sig","formula.json"}:
        raise ValueError("unexpected formula files")
    command("dgst","-sha256","-verify",pin,"-keyform","DER","-signature",folder/"manifest.sig",folder/"manifest.json")
    m=json.loads((folder/"manifest.json").read_bytes()); f=json.loads((folder/"formula.json").read_bytes())
    v,manifest,data,index=package(dict(min_app_version_code=m["min_app_version_code"],formula=f))
    if folder.name!=v or manifest!=(folder/"manifest.json").read_bytes() or data!=(folder/"formula.json").read_bytes():
        raise ValueError("formula content mismatch")
    return index

def publish(request=REQUEST,root=CHANNEL,pin=PIN,key=None):
    v,manifest,data,index=package(json.loads(request.read_bytes()))
    folder=root/"releases"/v;latest=root/"latest-v1.json"
    if latest.exists():
        old=json.loads(latest.read_bytes())["version"]
        if verify(root/"releases"/old,pin)!=latest.read_bytes() or version(v)<version(old):
            raise ValueError("invalid formula channel or downgrade")
    if folder.exists():
        if verify(folder,pin)!=index or (folder/"manifest.json").read_bytes()!=manifest or (folder/"formula.json").read_bytes()!=data:
            raise ValueError("formula versions immutable")
    elif key is not None:
        if command("pkey","-in",key,"-pubout","-outform","DER")!=pin.read_bytes():raise ValueError("wrong WP signing key")
        (root/"releases").mkdir(parents=True,exist_ok=True)
        with tempfile.TemporaryDirectory(dir=root/"releases") as temporary:
            candidate=Path(temporary)/v;candidate.mkdir()
            (candidate/"manifest.json").write_bytes(manifest)
            (candidate/"formula.json").write_bytes(data)
            (candidate/"manifest.sig").write_bytes(command("dgst","-sha256","-sign",key,candidate/"manifest.json"))
            if verify(candidate,pin)!=index:raise ValueError("formula signature verification mismatch")
            candidate.rename(folder)
    if key is not None:
        temp=latest.with_suffix(".tmp");temp.write_bytes(index);temp.replace(latest)
    print("WP formula",v,"validated" if key is None else "signed and verified")

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--key",type=Path)
    args=parser.parse_args()
    publish(key=args.key)
