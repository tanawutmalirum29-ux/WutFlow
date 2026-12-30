"""Validate an approved AI request and create an immutable signed OTA snapshot.

Only the main-branch release workflow supplies the existing private key.
No private key enters the checkout, generated package, or log.
"""
import argparse
import json
import re
import subprocess
import tempfile
from pathlib import Path
from knowledge import (ROOT, add_label, canonical_label, check, encode, load, merge, pack,
                       validate_layout, validate_proposals, version, write_zip)

def verify(path, public):
    subprocess.run(["openssl", "dgst", "-sha256", "-keyform", "DER", "-verify",
                    str(public), "-signature", str(path / "manifest.sig"),
                    str(path / "manifest.json")], check=True)
    return load(path)

def request(root):
    data=json.loads((root/"tools/ai-release-request.json").read_text())
    required={"version","base_version","min_app_version_code","database_version","reviewed"}
    check(required<=set(data)<=required|{"remove_reviewed_ids","layout_only"},"invalid release request")
    target=version(data["version"]); base=version(data["base_version"])
    version(data["database_version"])
    check(tuple(map(int,target.split(".")))>tuple(map(int,base.split("."))), "release must advance")
    check(isinstance(data["min_app_version_code"],int) and data["min_app_version_code"]>=31,
          "invalid minimum app code")
    names=data["reviewed"]
    layout_only=data.get("layout_only",False)
    check(isinstance(layout_only,bool),"invalid layout-only flag")
    removed=data.get("remove_reviewed_ids",[])
    check(isinstance(removed,list) and len(removed)==len(set(removed)) and
          all(isinstance(n,str) and re.fullmatch(r"crop\.[a-z0-9_-]{1,48}",n) for n in removed),
          "invalid reviewed removal list")
    check(isinstance(names,list) and len(names)==len(set(names)) and 0<=len(names)<=30
          and all(isinstance(n,str) and re.fullmatch(r"[a-z0-9_-]+\.wfai",n) for n in names)
          and (names or removed or layout_only),"invalid reviewed pack list")
    check(not layout_only or (not names and not removed),"layout-only cannot modify reviewed data")
    return data

def prepare(root, key=None):
    req=request(root)
    vision=root/"wutflow-vision"; public=vision/"release-public-v3.der"
    schema=5 if req["min_app_version_code"]>=34 else 4
    latest=vision/f"latest-v{schema}.json"
    fallback=vision/("latest-v4.json" if schema==5 else "latest-v3.json")
    channel=json.loads((latest if latest.is_file() else fallback).read_text())
    target=req["version"]; base=req["base_version"]
    dest=vision/"releases"/target
    if key is not None:
        actual=subprocess.check_output(["openssl","pkey","-in",str(key),"-pubout","-outform","DER"])
        check(actual==public.read_bytes(),"existing signing key does not match pinned public key")
    if channel["version"]==target:
        verify(dest,public)
        check(channel["schema"]==schema,"incorrect signing epoch channel")
        print("Already published:",target);return False
    check(channel["schema"] in (schema-1,schema) and channel["version"]==base,"base is no longer latest; rebase request")
    check(not dest.exists(),"target already exists")
    old=vision/"releases"/base
    old_public=vision/("release-public-v3.der" if tuple(map(int,base.split("."))) >= (1,6,3) else "release-public-v2.der")
    spec, labels, samples, vectors=verify(old,old_public)
    oldmanifest=json.loads((old/"manifest.json").read_text())
    check(req["min_app_version_code"]>=oldmanifest["min_app_version_code"],"minimum app code regression")
    candidate=root/"tools/ai-candidates"/target
    reviewed=[candidate/name for name in req["reviewed"]]
    layout=(candidate/"layout.json").read_bytes();l=json.loads(layout)
    validate_layout(l);check(l["version"]==target,"layout version mismatch")
    proposals=(old/"proposals.json").read_bytes();validate_proposals(json.loads(proposals))
    layout_only=req.get("layout_only",False)
    if layout_only:
        prior_layout=json.loads((old/"layout.json").read_text())
        check(l["points"]!=prior_layout["points"],"layout-only release must change geometry")
        rs,rl,records,rv=load(old/"reviewed.wfai")
    else:
        rs,rl,records,rv=merge([old/"reviewed.wfai",*reviewed])
    removed=set(req.get("remove_reviewed_ids",[]))
    if removed:
        # Corrections must remove exactly named read-only recognized entries,
        # never the action index, signed historical files, or a mapped item.
        _,_,old_records,_=load(old/"reviewed.wfai")
        targets=[r for r in old_records if r["id"] in removed]
        check({r["id"] for r in targets}==removed and all(r["state"]=="recognized" for r in targets),
              "removal requires existing read-only recognized id")
        check(not any(r["id"] in removed for r in samples),"cannot remove action sample")
        check(not any(p["id"] in removed for p in l["points"]),"cannot remove mapped identity")
        check(not any(r["id"] in removed for path in reviewed for r in load(path)[2]),"cannot re-add removed identity")
        keep=[i for i,r in enumerate(records) if r["id"] not in removed]
        records=[records[i] for i in keep];rv=rv[keep]
        rl=[label for label in rl if label["id"] not in removed]
        print("Removed read-only records:",len(targets),sorted(removed))
    check(rs==spec and records and all(x["state"]!="preview" for x in records),"invalid reviewed data")
    # Preserve original action-authorizing samples exactly; add only catalog
    # metadata from approved read-only review files, never their vectors.
    catalog={x["id"]:canonical_label(x) for x in labels if x["id"] not in removed}
    for path in reviewed:
        _, names, _, _=load(path)
        for name in names:add_label(catalog,name)
    print("Candidate",target,len(records),"reviewed vectors",len(rl),"classes")
    if key is None:return False
    with tempfile.TemporaryDirectory(dir=vision/"releases") as tmp:
        stage=Path(tmp)/"snapshot";stage.mkdir()
        review=Path(tmp)/"reviewed.wfai"
        if layout_only: review.write_bytes((old/"reviewed.wfai").read_bytes())
        else: write_zip(review,pack(spec,rl,records,rv))
        extras={name:(old/name).read_bytes() for name in
                ["model.tflite","preprocessing.json","thresholds.json","LICENSE","proposals.json"]}
        extras.update({"reviewed.wfai":review.read_bytes(),"layout.json":layout})
        files=pack(spec,list(catalog.values()),samples,vectors,extras,
                   ai_version=target,database_version=req["database_version"],
                   min_app_version_code=req["min_app_version_code"])
        for name,data in files.items():(stage/name).write_bytes(data)
        subprocess.run(["openssl","dgst","-sha256","-sign",str(key),"-out",
                        str(stage/"manifest.sig"),str(stage/"manifest.json")],check=True)
        verify(stage,public)
        check(load(stage/"reviewed.wfai")[0]==spec,"review model mismatch")
        # Only now move a complete verified version into the release tree.
        stage.rename(dest)
    latest.write_bytes(encode({"schema":schema,"version":target,"min_app_version_code":req["min_app_version_code"]}))
    print("Signed and verified",target)
    return True

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root",type=Path,default=ROOT)
    parser.add_argument("--key",type=Path)
    args=parser.parse_args()
    prepare(args.root.resolve(),args.key)
