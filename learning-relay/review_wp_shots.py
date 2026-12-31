#!/usr/bin/env python3
"""Review only real WP streaming release pairs, no Cloudflare raw storage."""
import argparse, hashlib, json, os, pathlib, re, subprocess, tempfile
REPO="tanawutmalirum29-ux/WutFlow-Learning"
BASE=f"repos/{REPO}"
NAME=re.compile(r"^wp-([a-f0-9-]{36})\.(mp4|json|reviewed\.json|part-\d{1,4})$")

def api(path,*args):
    return subprocess.check_output(["gh","api",path,*args])
def data(path,*args):
    return json.loads(api(path,*args))
def pages(path):
    glue="&" if "?" in path else "?"
    for page in range(1,100000):
        rows=data(f"{path}{glue}per_page=100&page={page}")
        yield from rows
        if len(rows)<100:return
def verify_private():
    if data(BASE).get("private") is not True: raise RuntimeError("private repository required")
def pairs():
    for release in pages(BASE+"/releases"):
        if not release["tag_name"].startswith("wp-shots-"):continue
        grouped={}
        for asset in pages(BASE+f"/releases/{release['id']}/assets"):
            match=NAME.fullmatch(asset["name"])
            if match and asset["state"]=="uploaded":
                grouped.setdefault(match[1],{})[match[2]]=asset
        for id,files in grouped.items():
            if "reviewed.json" in files or "json" in files and ("mp4" in files or any(k.startswith("part-") for k in files)):
                yield id,release,files
def download(asset,dest):
    with dest.open("wb") as f:
        subprocess.run(["gh","api",BASE+f"/releases/assets/{asset['id']}","-H","Accept: application/octet-stream"],stdout=f,check=True)
    with dest.open("rb") as f: digest=hashlib.file_digest(f,"sha256").hexdigest()
    if dest.stat().st_size!=asset["size"] or asset.get("digest")!="sha256:"+digest:raise RuntimeError("asset integrity failure")
    return digest
def checked(id,files,directory):
    directory.mkdir(mode=0o700,parents=True,exist_ok=True)
    video=directory/f"wp-{id}.mp4";report=directory/f"wp-{id}.json"
    jd=download(files["json"],report)
    row=json.loads(report.read_text())
    parts=row.get("video_parts")
    if parts:
        with video.open("wb") as out:
            for i,part in enumerate(parts):
                if part["index"]!=i or part["offset"]!=out.tell():raise RuntimeError("part sequence")
                temp=directory/f"wp-{id}.part-{i}"
                try:
                    if download(files[f"part-{i}"],temp)!=part["sha256"] or temp.stat().st_size!=part["bytes"]:
                        raise RuntimeError("part mismatch")
                    with temp.open("rb") as inp:
                        import shutil
                        shutil.copyfileobj(inp,out)
                finally:
                    temp.unlink(missing_ok=True)
        with video.open("rb") as f:vd=hashlib.file_digest(f,"sha256").hexdigest()
    else:vd=download(files["mp4"],video)
    if row.get("source")!="real_screen" or row.get("game_id")!="pool" or row.get("shot_id")!=id or row.get("video_sha256")!=vd or row.get("video_bytes")!=video.stat().st_size:
        raise RuntimeError("report/clip mismatch")
    return vd,jd,video,report
def main():
    p=argparse.ArgumentParser()
    p.add_argument("action",choices=["list","download","consume"])
    p.add_argument("shot",nargs="?")
    p.add_argument("--directory",type=pathlib.Path)
    p.add_argument("--finding",type=pathlib.Path,help="Verified non-media JSON analysis; required for consume")
    a=p.parse_args();verify_private()
    for id,release,files in pairs():
        if a.action=="list":
            raw=[a for k,a in files.items() if k=="mp4" or k.startswith("part-")]
            if raw or "json" in files:
                print(json.dumps({"shot_id":id,"tag":release["tag_name"],"bytes":sum(x["size"] for x in raw),"reviewed_receipt":"reviewed.json" in files}))
            continue
        if a.shot!=id:continue
        if a.action=="download":
            if not a.directory:p.error("--directory required")
            vd,jd,*_=checked(id,files,a.directory)
            print(json.dumps({"shot_id":id,"video_sha256":vd,"report_sha256":jd}));return
        if "reviewed.json" in files:
            # Resume only an already-verified cleanup. No new analysis inferred.
            saved=files["reviewed.json"]
            with tempfile.TemporaryDirectory() as tmp:
                path=pathlib.Path(tmp)/"receipt.json";download(saved,path)
                receipt=json.loads(path.read_text());finding=receipt["finding"]
                if receipt["shot_id"]!=id or not finding.get("verified") or saved.get("label")!=receipt["video_sha256"]+":"+receipt["report_sha256"]:
                    raise RuntimeError("review receipt mismatch")
                raw_ids=receipt["raw_asset_ids"]
                for ext,asset in files.items():
                    if ext=="reviewed.json":continue
                    if raw_ids.get(ext)!=asset["id"]:raise RuntimeError("asset identity changed")
                    api(BASE+f"/releases/assets/{asset['id']}","-X","DELETE")
                remaining={x["id"] for x in pages(BASE+f"/releases/{release['id']}/assets")}
                if any(i in remaining for i in raw_ids.values()):raise RuntimeError("raw assets remain")
            print(json.dumps({"shot_id":id,"deleted":True,"receipt":"previous verified receipt"}));return
        if not a.finding:p.error("--finding required")
        finding=json.loads(a.finding.read_text())
        if finding.get("shot_id")!=id or not finding.get("finding") or not finding.get("verified"):raise RuntimeError("verified finding required")
        with tempfile.TemporaryDirectory() as tmp:
            vd,jd,_,_=checked(id,files,pathlib.Path(tmp))
            if finding.get("video_sha256")!=vd or finding.get("report_sha256")!=jd:raise RuntimeError("finding digest mismatch")
            receipt={"shot_id":id,"video_sha256":vd,"report_sha256":jd,"finding":finding,"raw_asset_ids":{k:a["id"] for k,a in files.items() if k!="reviewed.json"}}
            filename=f"wp-{id}.reviewed.json"
            if "reviewed.json" not in files:
                path=pathlib.Path(tmp)/filename;path.write_text(json.dumps(receipt,ensure_ascii=False))
                # gh release upload supports label, and metadata remains private.
                subprocess.run(["gh","release","upload",release["tag_name"],str(path)+"#"+vd+":"+jd,"-R",REPO],check=True)
            assets=list(pages(BASE+f"/releases/{release['id']}/assets"))
            saved=next((x for x in assets if x["name"]==filename and x["state"]=="uploaded"),None)
            if not saved or saved.get("label")!=vd+":"+jd:raise RuntimeError("review receipt not verified")
            raw_ids=[a["id"] for k,a in files.items() if k!="reviewed.json"]
            for asset_id in raw_ids:api(BASE+f"/releases/assets/{asset_id}","-X","DELETE")
            remaining={x["id"] for x in pages(BASE+f"/releases/{release['id']}/assets")}
            if any(i in remaining for i in raw_ids):raise RuntimeError("raw assets remain")
        print(json.dumps({"shot_id":id,"deleted":True,"receipt":filename}));return
    if a.action!="list":raise RuntimeError("complete shot pair not found")
if __name__=="__main__":main()
