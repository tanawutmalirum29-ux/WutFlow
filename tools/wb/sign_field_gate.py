#!/usr/bin/env python3
"""Prepare/verify/sign a separately reviewed WB device certificate.

No field results, gate or private key are bundled. This is an operator tool,
not a training promotion or automatic publishing tool. Reports must reflect
actual independently reviewed authorized device testing. A signature is an
approval by the existing WutFlow release authority, never a substitute for
field testing. Do not sign synthetic tests or inferred rule-only matches.
"""
import argparse, hashlib, json, pathlib, re, subprocess, tempfile, time, zipfile

H=re.compile(r"^[0-9a-f]{64}$")
ID=re.compile(r"^[A-Za-z0-9_.-]{1,200}$")
KINDS={"vision":"wb_vision_field_report","rules":"wb_rules_field_report",
       "simulator":"wb_simulator_field_report","live_drag":"wb_live_drag_field_report"}
ROOT=pathlib.Path(__file__).resolve().parents[2]
PINNED=ROOT/"wutflow-vision/release-public-v3.der"
def sha(b): return hashlib.sha256(b).hexdigest()
def load(p,max_size=262144):
    b=pathlib.Path(p).read_bytes()
    if not 0<len(b)<=max_size: raise ValueError("bounded input required")
    return b,json.loads(b)
def expect(v,message):
    if not v: raise ValueError(message)
def scene_ok(b,o):
    expect(len(b)<=16384 and set(o)=={"schema","kind","width","height","regions"} and o["schema"]==1 and o["kind"]=="wb_scene_guard","scene schema")
    w,h=o["width"],o["height"];expect(type(w) is int and type(h) is int and 160<=w<=768 and 160<=h<=768,"scene dimensions")
    regs=o["regions"];expect(isinstance(regs,list) and 2<=len(regs)<=12,"scene regions")
    boxes=[]
    for r in regs:
        expect(set(r)=={"left","top","right","bottom","sha256"} and H.fullmatch(r["sha256"]),"scene region schema")
        l,t,rr,bb=[r[k] for k in ("left","top","right","bottom")]
        expect(0<=l<rr<=1 and 0<=t<bb<=1 and (rr-l)*w>=12 and (bb-t)*h>=12,"scene region bounds")
        for a,b,c,d in boxes: expect(not(l<c and a<rr and t<d and b<bb),"overlapping guard regions")
        boxes.append((l,t,rr,bb))
    expect(sum((rr-l)*(bb-t) for l,t,rr,bb in boxes)>=.08,"guard area too small")
def report_ok(raw,o,kind,scope):
    expect(o.get("kind")==KINDS[kind] and o.get("source")=="real" and o.get("review_status")=="verified" and
           o.get("review_attestation")=="actual_visible_evidence_reviewed","actual reviewed field report required")
    for k,v in scope.items(): expect(o.get(k)==v,f"field report scope {k}")
    refs=o.get("evidence_sha256")
    expect(type(refs) is list and len(refs)>0 and all(type(x) is str and H.fullmatch(x) for x in refs),"field evidence hash refs required")
    expect(len(set(refs))==len(refs),"duplicate evidence")
    expect(o.get("passed") is True,"field gate did not pass")
    if kind=="live_drag":
        expect(o.get("authorized_device_test") is True and o.get("verified_after_each_drag") is True and
               o.get("unsafe_window_and_popup_rejected") is True and o.get("emergency_stop_tested") is True and
               o.get("real_money_actions")==0 and o.get("ad_actions")==0,"required actual gesture safety tests missing")
    return sha(raw)
def prepare(a):
    scope={"profile_id":a.profile,"installation_id":a.installation,"game_package":a.package,"geometry_sha256":a.geometry}
    expect(all(ID.fullmatch(scope[k]) for k in ("profile_id","installation_id","game_package")),"invalid scope identifier")
    expect(all(H.fullmatch(x) for x in (a.geometry,a.rule,a.registry)) and ID.fullmatch(a.approval),"hash/approval")
    now=int(time.time()*1000);expect(now<a.expires<=now+90*86400000,"expiry must be at most 90 days")
    expect(200<=a.drag<=1200 and -2000<=a.lift_x<=2000 and -2000<=a.lift_y<=2000,"field drag calibration bounds")
    scene,sc=load(a.scene,16384);scene_ok(scene,sc)
    out=pathlib.Path(a.output);out.mkdir(parents=True,exist_ok=True)
    manifest={"schema":1,"kind":"wb_live_play_gate","status":"approved_field_test","approval_id":a.approval,**scope,
              "runtime":1,"rule_sha256":a.rule,"registry_sha256":a.registry,"scene_guard_sha256":sha(scene),
              "expires_epoch_ms":a.expires,"drag_duration_ms":a.drag,"lift_x_millicells":a.lift_x,"lift_y_millicells":a.lift_y}
    for k in KINDS:
        raw,o=load(getattr(a,k));manifest[k+"_report_sha256"]=report_ok(raw,o,k,scope)
        (out/(k+"-report.json")).write_bytes(raw)
    (out/"manifest.json").write_text(json.dumps(manifest,sort_keys=True,separators=(",",":"),ensure_ascii=False),encoding="utf-8")
    (out/"scene.json").write_bytes(scene)
    print("Unsigned field gate prepared; independent report/scene review and explicit signing still required.")
def recheck(d):
    raw,m=load(d/"manifest.json",16384)
    expected={"schema","kind","status","approval_id","profile_id","runtime","rule_sha256","registry_sha256","installation_id","game_package",
       "geometry_sha256","vision_report_sha256","rules_report_sha256","simulator_report_sha256","live_drag_report_sha256","scene_guard_sha256",
       "expires_epoch_ms","drag_duration_ms","lift_x_millicells","lift_y_millicells"}
    expect(set(m)==expected and m["schema"]==1 and m["runtime"]==1 and m["kind"]=="wb_live_play_gate" and m["status"]=="approved_field_test","gate schema")
    scope={k:m[k] for k in ("profile_id","installation_id","game_package","geometry_sha256")}
    for k in KINDS:
        b,o=load(d/(k+"-report.json"));expect(report_ok(b,o,k,scope)==m[k+"_report_sha256"],"report changed")
    scene,o=load(d/"scene.json",16384);scene_ok(scene,o);expect(sha(scene)==m["scene_guard_sha256"],"scene changed")
    now=int(time.time()*1000);expect(now<m["expires_epoch_ms"]<=now+90*86400000,"gate expired")
    return m
def verify_signature(d):
    with tempfile.TemporaryDirectory() as t:
        pem=pathlib.Path(t)/"pinned.pem"
        subprocess.run(["openssl","pkey","-pubin","-inform","DER","-in",str(PINNED),"-out",str(pem)],check=True,stdout=subprocess.DEVNULL)
        subprocess.run(["openssl","dgst","-sha256","-verify",str(pem),"-signature",str(d/"manifest.sig"),str(d/"manifest.json")],check=True)
def sign(a):
    d=pathlib.Path(a.bundle);m=recheck(d)
    expect(a.approve==m["approval_id"],"explicit matching approval required")
    key=pathlib.Path(a.key);expect(key.is_file(),"private key file missing")
    # Never print private key or place it in the prepared directory.
    expect(d.resolve() not in key.resolve().parents,"private key must stay outside bundle")
    subprocess.run(["openssl","dgst","-sha256","-sign",str(key),"-out",str(d/"manifest.sig"),str(d/"manifest.json")],check=True)
    try: verify_signature(d)
    except Exception:
        (d/"manifest.sig").unlink(missing_ok=True);raise
    with zipfile.ZipFile(a.output,"x",zipfile.ZIP_DEFLATED) as z:
        for name in ("manifest.json","manifest.sig","scene.json"): z.write(d/name,name)
    print("Signed inert operator-import ZIP created; no upload or Auto Play performed.")
def main():
    p=argparse.ArgumentParser(description=__doc__);sub=p.add_subparsers(required=True)
    q=sub.add_parser("prepare")
    for name in ("profile","installation","package","geometry","rule","registry","approval","scene","output",*KINDS):q.add_argument("--"+name,required=True)
    for name in ("expires","drag","lift-x","lift-y"):q.add_argument("--"+name,required=True,type=int)
    q.set_defaults(run=prepare)
    q=sub.add_parser("sign");q.add_argument("--bundle",required=True);q.add_argument("--key",required=True);q.add_argument("--approve",required=True);q.add_argument("--output",required=True);q.set_defaults(run=sign)
    q=sub.add_parser("verify");q.add_argument("--bundle",required=True);q.set_defaults(run=lambda a:(recheck(pathlib.Path(a.bundle)),verify_signature(pathlib.Path(a.bundle))))
    a=p.parse_args();a.run(a)
if __name__=="__main__": main()
