"""Explicit WB release preparation and offline signing. No network or SQL execution.

A signed production manifest is not generated from a synthetic fixture or a raw
candidate alone. This command revalidates the original reviewed corpus,
independent holdout and actual-device report, explicit release approval, and
exact candidate bytes on every signing/provisioning action.
"""
import argparse
import base64
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time

from .corpus import canonical, digest, load_json, validate, require_sha, verified_corpus_manifest
from .engine import atomic_json
from .simulator import FEATURES, DEFAULT_WEIGHTS, validate_weights
from .__main__ import model_weights

PIN_SHA256 = "cbafe0fd1d4d8afc205f2196613b5a309000428871d9761dde4ce1a024a4906d"
PIN_PATH = Path(__file__).resolve().parents[3] / "wutflow-vision/release-public-v3.der"
PROFILE = re.compile(r"[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+")
OWNER = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.:@-]{0,159}")
MODEL_KEYS = ("schema","kind","model_type","model_id","model_version","runtime_min","runtime_max","profile_id",
              "rule_sha256","registry_sha256","dataset_sha256","benchmark_sha256","weights_sha256","weights_bytes",
              "status","approval_id")
MIN_PAIRS = 100
MIN_SESSIONS = 3


def file_hash(path):
    h=sha256()
    with open(path,"rb") as f:
        for chunk in iter(lambda:f.read(1024*1024),b""):
            h.update(chunk)
    return h.hexdigest()


def finite(v,label):
    if type(v) not in (int,float) or not math.isfinite(v):
        raise ValueError("invalid numeric field: "+label)
    return v


def integer(v,label,lo=0,hi=10**9):
    if type(v) is not int or not lo<=v<=hi:
        raise ValueError("invalid integer field: "+label)
    return v


def require_equal(actual,expected,label):
    if actual!=expected:raise ValueError("mismatch: "+label)


def validate_model_schema(doc,weights_bytes):
    if set(doc)!=set(MODEL_KEYS) or doc.get("schema")!=1 or doc.get("kind")!="wb_weights" or \
       doc.get("model_type")!="linear_board_features_v1" or doc.get("status")!="production":
        raise ValueError("invalid signed model manifest schema")
    if not isinstance(doc.get("profile_id"),str) or not PROFILE.fullmatch(doc["profile_id"]) or len(doc["profile_id"])>200:
        raise ValueError("invalid package/profile")
    for k in ("model_id","approval_id"):
        if not isinstance(doc.get(k),str) or not 1<=len(doc[k])<=120 or any(ord(c)<32 for c in doc[k]):
            raise ValueError("invalid "+k)
    integer(doc["model_version"],"model version",1,9_999_999_999)
    integer(doc["runtime_min"],"runtime_min",1);integer(doc["runtime_max"],"runtime_max",doc["runtime_min"])
    for k in ("registry_sha256","rule_sha256","dataset_sha256","benchmark_sha256","weights_sha256"):
        require_sha(doc[k],k)
    integer(doc["weights_bytes"],"weights_bytes",1,8192)
    require_equal(len(weights_bytes),doc["weights_bytes"],"weight byte length")
    require_equal(sha256(weights_bytes).hexdigest(),doc["weights_sha256"],"weight digest")
    payload=json.loads(weights_bytes)
    if set(payload)!={"schema","model_type","weights"} or payload["schema"]!=1 or payload["model_type"]!="linear_board_features_v1":
        raise ValueError("weight payload schema mismatch")
    validate_weights(payload["weights"])
    return True


def check_corpus_ready(corpus):
    if corpus.fixture or not corpus.ready:
        raise ValueError("synthetic or unready corpus cannot be released")
    if len(corpus.heldout)<MIN_SESSIONS:
        raise ValueError("release needs >=3 independent held-out sessions")
    if not PROFILE.fullmatch(corpus.profile) or len(corpus.profile)>200:
        raise ValueError("release profile must be actual game package")


def check_holdout(report,corpus,candidate,champion):
    for key in ("dataset_sha256","registry_sha256","rule_sha256"):
        require_equal(report.get(key),getattr(corpus,key),"heldout "+key)
    if report.get("schema")!=1 or report.get("source")!="simulation_heldout" or report.get("mode") not in ("replay","observed"):
        raise ValueError("release requires actual-corpus held-out replay/observed-batch benchmark, not fixture/hypothesis")
    require_equal(validate_weights(report["candidate_weights"]),candidate,"heldout candidate")
    require_equal(validate_weights(report["champion_weights"]),champion,"heldout champion")
    pairs=integer(report.get("pairs"),"holdout pairs",MIN_PAIRS,10_000_000)
    require_equal(report.get("simulated_episodes"),2*pairs,"simulated episode count")
    for key in ("wins","losses","ties"):
        integer(report.get(key),key,0,pairs)
    require_equal(report["wins"]+report["losses"]+report["ties"],pairs,"pair outcomes")
    sessions=report.get("source_session_pairs")
    heldout={s[0] for s in corpus.heldout}
    if not isinstance(sessions,dict) or len(sessions)<MIN_SESSIONS or not set(sessions)<=heldout:
        raise ValueError("heldout report needs >=3 distinct actual held-out sessions")
    n=sum(integer(v,"session pair count",10,pairs) for v in sessions.values())
    require_equal(n,pairs,"heldout session pairs")
    require_equal(report.get("source_session_count"),len(sessions),"source session count")
    a,b=report["champion"],report["candidate"]
    require_equal(a.get("episodes"),pairs,"champion episode count")
    require_equal(b.get("episodes"),pairs,"candidate episode count")
    for k in ("mean_placements","median_placements","p10_placements","completed_batch_rate",
              "mean_rows_cleared","mean_columns_cleared"):
        av,bv=finite(a[k],k),finite(b[k],k)
        if min(av,bv)<0 or (k=="completed_batch_rate" and max(av,bv)>1) or bv+1e-9<av:
            raise ValueError("heldout regression: "+k)
    delta=finite(report["paired_mean_placements_delta"],"paired placement delta")
    if abs(delta-(b["mean_placements"]-a["mean_placements"]))>1e-7*max(1,abs(delta)) or delta < -1e-9:
        raise ValueError("heldout delta mismatch/regression")
    interval=report.get("source_session_95_normal_interval")
    if not isinstance(interval,list) or len(interval)!=2 or finite(interval[0],"session CI lower") < -1e-9 or \
       finite(interval[1],"session CI upper")<interval[0]:
        raise ValueError("heldout session-level lower confidence bound regresses or unavailable")
    if report["mode"]=="observed":
        interval=report.get("conditional_seed_95_normal_interval")
        if not isinstance(interval,list) or len(interval)!=2 or finite(interval[0],"seed CI lower") < -1e-9 or \
           finite(interval[1],"seed CI upper")<interval[0]:
            raise ValueError("holdout conditional-seed lower bound regresses/unavailable")
    if delta<=0 and b["mean_rows_cleared"]+b["mean_columns_cleared"]<=a["mean_rows_cleared"]+a["mean_columns_cleared"]:
        raise ValueError("no observed heldout improvement over champion")


def device_case_stats(records):
    placements=sorted(r["placements"] for r in records)
    attempts=sum(r["attempts"] for r in records)
    n=len(records)
    p10=placements[max(0,math.ceil(.10*n)-1)]
    median=placements[max(0,math.ceil(.50*n)-1)]
    wall=sorted(r["wall_ms"] for r in records)
    return {"placements":sum(placements),"median":median,"p10":p10,
            "rows":sum(r["rows"] for r in records),"cols":sum(r["cols"] for r in records),
            "completion_rate":sum(r["completed_batches"] for r in records)/attempts,
            "wall_p95_ms":wall[max(0,math.ceil(.95*n)-1)]}


def inspect_device(report,corpus,weights_sha,champion_sha,holdout_sha,evidence_file):
    if report.get("schema")!=1 or report.get("source")!="android_device_matched_replay" or \
       report.get("device_verified") is not True or report.get("device_kind") not in ("physical_android","redfinger_android") or \
       report.get("review_attestation")!="actual_device_evidence_reviewed" or not str(report.get("reviewer","")).strip():
        raise ValueError("actual physical/Redfinger Android replay evidence and independent review required")
    for k in ("dataset_sha256","registry_sha256","rule_sha256"):
        require_equal(report.get(k),getattr(corpus,k),"device "+k)
    require_equal(report.get("candidate_weights_sha256"),weights_sha,"device candidate weights")
    require_equal(report.get("champion_weights_sha256"),champion_sha,"device champion weights")
    require_equal(report.get("holdout_sha256"),holdout_sha,"device linked holdout")
    if Path(evidence_file).stat().st_size==0:raise ValueError("empty actual-device evidence archive")
    require_equal(report.get("evidence_archive_sha256"),file_hash(evidence_file),"device benchmark evidence archive")
    runtime=integer(report.get("runtime"),"actual WB runtime",1)
    sessions={s[0]:s for s in corpus.heldout}
    cases=report.get("cases")
    if not isinstance(cases,list) or len(cases)<MIN_PAIRS or len(cases)>100000:
        raise ValueError("need at least 100 actual-device matched cases")
    seen_ids=set();seen_hash=set();session_count={};aggregate={"champion":[],"candidate":[]}
    per_session={}
    for case in cases:
        ident=case.get("case_id")
        if not isinstance(ident,str) or not ident or len(ident)>160 or ident in seen_ids:
            raise ValueError("duplicate/missing device case id")
        proof=require_sha(case.get("evidence_sha256"),"device case evidence")
        if proof in seen_hash:raise ValueError("duplicate actual-device case evidence")
        seen_ids.add(ident);seen_hash.add(proof)
        session=case.get("session_id")
        if session not in sessions:raise ValueError("device case not drawn from held-out session")
        _,board,batches=sessions[session]
        bcount=integer(case.get("batch_count"),"case batch_count",1,len(batches))
        require_equal(case.get("input_sha256"),digest({"session_id":session,"initial_board":f"{board:016x}",
                                                       "batches":[list(b) for b in batches[:bcount]]}),"actual replay input")
        session_count[session]=session_count.get(session,0)+1
        ac=per_session.setdefault(session,[0,0])
        for j,name in enumerate(("champion","candidate")):
            r=case[name]
            p=integer(r.get("placements"),name+" placements",0,bcount*3)
            attempts=integer(r.get("attempts"),name+" attempts",1,bcount)
            completed=integer(r.get("completed_batches"),name+" completed",0,attempts)
            if attempts-completed not in (0,1) or p<3*completed or p>min(3*attempts,3*completed+2):
                raise ValueError("device placement/batch counts inconsistent")
            integer(r.get("rows"),name+" rows",0,8*p)
            integer(r.get("cols"),name+" cols",0,8*p)
            if integer(r.get("illegal_moves"),"illegal moves")!=0 or integer(r.get("prediction_mismatches"),"prediction mismatches")!=0:
                raise ValueError("actual-device correctness regression")
            if finite(r.get("wall_ms"),"device wall time")<=0:raise ValueError("nonpositive device wall time")
            aggregate[name].append(r);ac[j]+=p
    if len(session_count)<MIN_SESSIONS or min(session_count.values())<10:
        raise ValueError("insufficient actual-device held-out session coverage")
    if any(c<a for a,c in per_session.values()):
        raise ValueError("actual-device session survival regression")
    a=device_case_stats(aggregate["champion"]);b=device_case_stats(aggregate["candidate"])
    for k in ("placements","median","p10","rows","cols","completion_rate"):
        if b[k]+1e-9<a[k]:
            raise ValueError("actual-device regression: "+k)
    if b["wall_p95_ms"]>a["wall_p95_ms"]*1.15+10:
        raise ValueError("actual-device wall-time regression")
    if b["placements"]==a["placements"] and b["rows"]+b["cols"]<=a["rows"]+a["cols"]:
        raise ValueError("actual-device matched cases show no improvement")
    return {"runtime":runtime,"matched_cases":len(cases),"source_session_count":len(session_count),
            "session_cases":session_count,"champion":a,"candidate":b}


def approval_check(approval,expected):
    if approval.get("schema")!=1 or approval.get("kind")!="wb_model_release_approval" or \
       approval.get("decision")!="approve_immutable" or approval.get("review_attestation")!="actual_device_evidence_reviewed_and_candidate_benchmarked" or \
       not isinstance(approval.get("reviewer"),str) or not approval["reviewer"].strip():
        raise ValueError("independent explicit release approval required")
    for k,v in expected.items():
        require_equal(approval.get(k),v,"release approval "+k)
    ident=approval.get("approval_id")
    if not isinstance(ident,str) or not 1<=len(ident)<=120:
        raise ValueError("approval identifier required")
    if not isinstance(approval.get("owner"),str) or not OWNER.fullmatch(approval["owner"]):
        raise ValueError("invalid owner scope")
    return ident


def read_champion(path):
    if path is None:
        val={"schema":1,"model_type":"linear_board_features_v1","weights":dict(zip(FEATURES,DEFAULT_WEIGHTS))}
        return DEFAULT_WEIGHTS,sha256(canonical(val)).hexdigest()
    payload=load_json(path)
    if set(payload)!={"schema","model_type","weights"} or payload["schema"]!=1 or payload["model_type"]!="linear_board_features_v1":
        raise ValueError("invalid current champion weight schema")
    return validate_weights(payload["weights"]),file_hash(path)


def expected_bundle(args):
    if not OWNER.fullmatch(args.owner):
        raise ValueError("invalid owner scope")
    dataset_source=load_json(args.dataset)
    corpus=validate(dataset_source)
    check_corpus_ready(corpus)
    path=Path(args.candidate)
    candidate=load_json(path)
    weights=model_weights(path,corpus)
    data=path.with_name("weights.json").read_bytes()
    candidate_sha=file_hash(path)
    weights_sha=sha256(data).hexdigest()
    train_report=load_json(path.with_name("benchmark.json"))
    train_sha=digest(train_report)
    require_equal(candidate.get("benchmark_sha256"),train_sha,"candidate benchmark hash")
    for k in ("dataset_sha256","registry_sha256","rule_sha256"):
        require_equal(train_report.get(k),getattr(corpus,k),"candidate training benchmark "+k)
    require_equal(validate_weights(train_report["candidate_weights"]),weights,"candidate internal benchmark weights")
    if train_report.get("source")!="simulation_heldout":
        raise ValueError("candidate internal benchmark not real-corpus simulation")
    champion,champion_sha=read_champion(args.champion_weights)
    holdout=load_json(args.holdout);holdout_sha=digest(holdout)
    check_holdout(holdout,corpus,weights,champion)
    device=load_json(args.device_report);device_sha=digest(device)
    summary=inspect_device(device,corpus,weights_sha,champion_sha,holdout_sha,args.device_evidence)
    runtime_min=integer(candidate.get("runtime_min"),"candidate runtime_min",1)
    runtime_max=integer(candidate.get("runtime_max"),"candidate runtime_max",runtime_min)
    if not runtime_min<=summary["runtime"]<=runtime_max:
        raise ValueError("actual device runtime not compatible with candidate")
    approval=load_json(args.approval)
    model_version=integer(candidate.get("model_version"),"model version",1,9_999_999_999)
    approval_id=approval_check(approval,{"owner":args.owner,"profile_id":corpus.profile,
             "model_id":candidate["model_id"],"model_version":model_version,
             "dataset_sha256":corpus.dataset_sha256,"rule_sha256":corpus.rule_sha256,"registry_sha256":corpus.registry_sha256,
             "candidate_model_sha256":candidate_sha,"candidate_weights_sha256":weights_sha,
             "training_benchmark_sha256":train_sha,"holdout_sha256":holdout_sha,"device_benchmark_sha256":device_sha,
             "device_evidence_sha256":file_hash(args.device_evidence),"champion_weights_sha256":champion_sha})
    release_benchmark={"schema":1,"source":"reviewed_wb_release_benchmark",
                       "candidate_training_benchmark_sha256":train_sha,"holdout_sha256":holdout_sha,
                       "device_benchmark_sha256":device_sha,"device_evidence_sha256":device["evidence_archive_sha256"],
                       "approval_sha256":digest(approval),"candidate_model_sha256":candidate_sha,
                       "candidate_weights_sha256":weights_sha,"champion_weights_sha256":champion_sha,
                       "holdout":holdout,"actual_device_summary":summary}
    model={"schema":1,"kind":"wb_weights","model_type":"linear_board_features_v1","model_id":candidate["model_id"],
           "model_version":model_version,"runtime_min":runtime_min,"runtime_max":runtime_max,"profile_id":corpus.profile,
           "rule_sha256":corpus.rule_sha256,"registry_sha256":corpus.registry_sha256,"dataset_sha256":corpus.dataset_sha256,
           "benchmark_sha256":digest(release_benchmark),"weights_sha256":weights_sha,"weights_bytes":len(data),
           "status":"production","approval_id":approval_id}
    validate_model_schema(model,data)
    dataset=verified_corpus_manifest(dataset_source,corpus)
    # No model/approval file contains key paths, WB tokens, private screenshots or evidence archive bytes.
    plan={"schema":1,"owner":args.owner,"profile_id":corpus.profile,"approval_id":approval_id,
          "model_version":str(model_version),"dataset_version":corpus.dataset_sha256,
          "model_manifest_sha256":digest(model),"dataset_manifest_sha256":digest(dataset),
          "release_benchmark_sha256":digest(release_benchmark)}
    expected={"models/manifest.json":canonical(model),"models/weights.json":data,
              "datasets/manifest.json":canonical(dataset),"release-benchmark.json":canonical(release_benchmark),
              "release-approval.json":canonical(approval),"bundle-plan.json":canonical(plan)}
    if len(expected["models/manifest.json"])>16384 or len(expected["datasets/manifest.json"])>262144:
        raise ValueError("manifest exceeds relay artifact limits")
    return expected,plan


def write_bundle(root,expected):
    root=Path(root)
    if root.exists() and any(root.iterdir()):
        raise ValueError("prepare requires empty output directory")
    for name,data in expected.items():
        path=root/name
        path.parent.mkdir(parents=True,exist_ok=True)
        with open(path,"xb") as f:f.write(data)


def recheck_bundle(root,expected):
    root=Path(root)
    for name,data in expected.items():
        path=root/name
        if path.read_bytes()!=data:raise ValueError("prepared bundle changed: "+name)
    return root


def openssl(*args,timeout=120):
    done=subprocess.run(["openssl",*map(str,args)],capture_output=True,timeout=timeout,check=False)
    if done.returncode:
        # Never include OpenSSL stderr (may contain a private-key path or prompt).
        raise ValueError("OpenSSL operation failed")
    return done.stdout


def verify_sig(manifest,signature,public_der,pin=None):
    """Lower-level crypto helper, test fixture may pass a temporary test key.
    Production actions always pass the fixed release SPKI pin.
    """
    if pin is not None and file_hash(public_der)!=pin:
        raise ValueError("public key does not match pinned WutFlow SPKI")
    if Path(signature).stat().st_size not in range(8,73):
        raise ValueError("ECDSA DER signature size invalid")
    with tempfile.TemporaryDirectory(prefix="wb-verify-") as tmp:
        pem=Path(tmp)/"public.pem"
        pem.write_bytes(openssl("pkey","-pubin","-inform","DER","-in",public_der,"-pubout"))
        openssl("dgst","-sha256","-verify",pem,"-signature",signature,manifest)
    return True


def check_pin(public_der):
    if file_hash(public_der)!=PIN_SHA256:raise ValueError("public key does not match WutFlow release-public-v3.der")
    return public_der


def signed_check(root,pub):
    for kind in ("models","datasets"):
        verify_sig(root/kind/"manifest.json",root/kind/"manifest.sig",pub,PIN_SHA256)


def sign_bundle(root,key_file,pub):
    check_pin(pub)
    if any((root/kind/"manifest.sig").exists() for kind in ("models","datasets")):
        raise ValueError("signature files already exist; prepare a fresh bundle or use verify")
    with tempfile.TemporaryDirectory(prefix="wb-sign-") as tmp:
        outputs=[]
        for kind in ("models","datasets"):
            sig=Path(tmp)/(kind+".sig")
            openssl("dgst","-sha256","-sign",key_file,"-out",sig,root/kind/"manifest.json")
            verify_sig(root/kind/"manifest.json",sig,pub,PIN_SHA256)
            outputs.append((kind,sig.read_bytes()))
        for kind,data in outputs:
            with open(root/kind/"manifest.sig","xb") as f:f.write(data)


def attach_signatures(root,model_sig,dataset_sig,pub):
    check_pin(pub)
    for kind,sig in (("models",model_sig),("datasets",dataset_sig)):
        if (root/kind/"manifest.sig").exists():raise ValueError("existing signature")
        verify_sig(root/kind/"manifest.json",sig,pub,PIN_SHA256)
    for kind,sig in (("models",model_sig),("datasets",dataset_sig)):
        with open(root/kind/"manifest.sig","xb") as f:f.write(Path(sig).read_bytes())


def sqlq(text):
    if not isinstance(text,str) or "\x00" in text:raise ValueError("invalid SQL text")
    return "'"+text.replace("'","''")+"'"


def b64(data):return base64.b64encode(data).decode("ascii")


def insertion_sql(root,plan):
    statements=["-- WB immutable approved artifact versions. Review before execution; no latest pointer changed."]
    for kind,version in (("models",plan["model_version"]),("datasets",plan["dataset_version"])):
        manifest=(root/kind/"manifest.json").read_bytes();sig=(root/kind/"manifest.sig").read_bytes()
        weights=(root/kind/"weights.json").read_bytes() if kind=="models" else None
        values=[sqlq(plan["owner"]),sqlq(kind),sqlq(plan["profile_id"]),sqlq(version),
                sqlq(b64(manifest)),sqlq(sha256(manifest).hexdigest()),sqlq(b64(sig)),
                sqlq(b64(weights)) if weights else "NULL",sqlq(sha256(weights).hexdigest()) if weights else "NULL",
                "'approved'", "CAST(strftime('%s','now') AS INTEGER)*1000"]
        scope=f"owner={values[0]} AND kind={values[1]} AND profile={values[2]} AND version={values[3]}"
        same=f"{scope} AND manifest_sha256={values[5]} AND weights_sha256 IS {values[8]} AND status='approved'"
        # Idempotent only for identical already-approved content. A different
        # manifest under the same immutable version still hits the PK and fails.
        statements.append("INSERT INTO wb_artifacts(owner,kind,profile,version,manifest_b64,manifest_sha256,signature_b64,"
                          "weights_b64,weights_sha256,status,validated_ms) SELECT "+",".join(values)+
                          f" WHERE NOT EXISTS (SELECT 1 FROM wb_artifacts WHERE {same});")
        statements.append(f"SELECT owner,kind,profile,version,manifest_sha256,weights_sha256,status FROM wb_artifacts WHERE {scope};")
    return "\n".join(statements)+"\n"


def pointer_sql(plan,approval):
    if approval.get("schema")!=1 or approval.get("kind")!="wb_latest_pointer_approval" or approval.get("decision")!="approve_latest" or \
       not isinstance(approval.get("reviewer"),str) or not approval["reviewer"].strip():
        raise ValueError("separate explicit latest pointer approval required")
    for k in ("owner","profile_id","model_version","dataset_version","model_manifest_sha256","dataset_manifest_sha256"):
        require_equal(approval.get(k),plan[k],"pointer approval "+k)
    statements=["-- Explicit latest update. Compare-and-set previous pointer; no rollback or stale overwrite.",
                "-- Execute only after immutable INSERT and verify resulting SELECT pointers."]
    for kind,version,h in (("models",plan["model_version"],plan["model_manifest_sha256"]),
                           ("datasets",plan["dataset_version"],plan["dataset_manifest_sha256"])):
        prev_key="previous_"+("model" if kind=="models" else "dataset")+"_version"
        if prev_key not in approval:raise ValueError("previous pointer state required")
        prior=approval[prev_key]
        if prior is not None:
            if not isinstance(prior,str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,79}",prior) or prior=="latest":
                raise ValueError("invalid previous pointer version")
            if kind=="models" and (not prior.isdigit() or int(prior)>=int(version)):
                raise ValueError("model pointer rollback or version reuse prohibited")
        owner,kind_q,profile,v=map(sqlq,(plan["owner"],kind,plan["profile_id"],version))
        scope=f"owner={owner} AND kind={kind_q} AND profile={profile}"
        existing=f"SELECT version FROM wb_artifact_pointers WHERE {scope}"
        # A stale previous version cannot modify the pointer, even if the artifact exists.
        expect=f"NOT EXISTS ({existing})" if prior is None else f"({existing})={sqlq(prior)}"
        statements.append(f"INSERT INTO wb_artifact_pointers(owner,kind,profile,version) "
                          f"SELECT {owner},{kind_q},{profile},{v} WHERE {expect} AND EXISTS "
                          f"(SELECT 1 FROM wb_artifacts WHERE {scope} AND version={v} AND status='approved' AND manifest_sha256={sqlq(h)}) "
                          "ON CONFLICT(owner,kind,profile) DO UPDATE SET version=excluded.version "
                          f"WHERE {expect};")
        statements.append(f"SELECT owner,kind,profile,version FROM wb_artifact_pointers WHERE {scope};")
    return "\n".join(statements)+"\n"


def parser():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="action",required=True)
    for name in ("prepare","sign","attach-signatures","verify","provision-sql","latest-pointer-sql"):
        s=sub.add_parser(name)
        for flag in ("dataset","candidate","holdout","device-report","device-evidence","approval","owner","bundle"):
            s.add_argument("--"+flag,required=True)
        s.add_argument("--champion-weights",help="exact current released weights; omit for first release using bundled defaults")
        if name!="prepare":s.add_argument("--public-key",default=str(PIN_PATH),help="must match fixed WutFlow SPKI pin")
        if name=="sign":s.add_argument("--key-file",required=True,help="explicit trusted private-key path; never stored in bundle")
        if name=="attach-signatures":
            s.add_argument("--model-sig",required=True);s.add_argument("--dataset-sig",required=True)
        if name=="latest-pointer-sql":
            s.add_argument("--pointer-approval",required=True)
        if name in ("provision-sql","latest-pointer-sql"):
            s.add_argument("--out",required=True,help="SQL file for review only; will not execute")
    return p


def main(argv=None):
    args=parser().parse_args(argv)
    try:
        expected,plan=expected_bundle(args)
        root=Path(args.bundle)
        if args.action=="prepare":
            write_bundle(root,expected)
            result={"status":"prepared_unsigned",**plan}
        else:
            root=recheck_bundle(root,expected)
            pub=check_pin(Path(args.public_key))
            if args.action=="sign":
                sign_bundle(root,Path(args.key_file),pub)
                result={"status":"signed_verified_local_only"}
            elif args.action=="attach-signatures":
                attach_signatures(root,Path(args.model_sig),Path(args.dataset_sig),pub)
                result={"status":"signed_verified_local_only"}
            else:
                signed_check(root,pub)
                if args.action=="verify":
                    result={"status":"verified_local_only",**plan}
                else:
                    sql=(insertion_sql(root,plan) if args.action=="provision-sql" else pointer_sql(plan,load_json(args.pointer_approval)))
                    with open(args.out,"x",encoding="utf-8") as f:f.write(sql)
                    result={"status":"sql_prepared_not_executed","kind":args.action}
        print(json.dumps(result,indent=2,ensure_ascii=False));return 0
    except (ValueError,KeyError,TypeError,OSError,subprocess.SubprocessError) as exc:
        print(json.dumps({"status":"blocked","reason":str(exc)},ensure_ascii=False),file=sys.stderr);return 2


if __name__=="__main__":sys.exit(main())
