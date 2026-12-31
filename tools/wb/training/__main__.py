"""WB stdlib CLI. No network unless the explicit fetch-registry command is used."""
import argparse
import json
import os
import sys
import signal
import math
from collections import Counter
from pathlib import Path
from urllib.parse import urlparse, urlencode, quote
from urllib.request import Request, build_opener, HTTPRedirectHandler

from .corpus import canonical, digest, load_json, validate, build_dataset, evidence, valid_sha
from .curation import curate
from .engine import atomic_json, seed_for, sample, simulate, evaluated, training, request_stop, MAX_BATCHES, MAX_GAMES
from .simulator import Policy, DEFAULT_WEIGHTS, FEATURES, validate_weights, from_hex, to_hex


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def relay_get(base, token):
    parsed=urlparse(base)
    if parsed.scheme!="https" or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment:
        raise ValueError("provide a trusted HTTPS relay base URL")
    url=base.rstrip("/")
    opener=build_opener(NoRedirect())
    def get(path):
        req=Request(url+path,headers={"Authorization":"Bearer "+token,"Accept":"application/json"})
        with opener.open(req,timeout=30) as response:
            chunk=response.read(8*1024*1024+1)
        if len(chunk)>8*1024*1024:
            raise ValueError("relay response too large")
        return json.loads(chunk)
    return get


def fetch_registry(base,token,profile):
    get=relay_get(base,token)
    records=[]
    cursor=None
    cursors=set()
    while True:
        page=get("/v1/wb/shapes"+("?"+urlencode({"after":cursor}) if cursor else ""))
        if page.get("schema")!=1 or not isinstance(page.get("items"),list):
            raise ValueError("unexpected relay page schema")
        for record in page["items"]:
            if record.get("profile")!=profile or record.get("status")!="confirmed":
                continue
            ident=record.get("id")
            if not valid_sha(ident) or len(records)>=10000:
                raise ValueError("invalid/excessive registry")
            detail=get("/v1/wb/shapes/"+quote(ident,safe="")+"/evidence")
            if detail.get("schema")!=1 or detail.get("id")!=ident or detail.get("crop_sha256")!=record.get("crop_sha256"):
                raise ValueError("evidence record mismatch")
            merged={**record,"crop_png":detail.get("crop_png")}
            evidence(merged,"cloud shape",require_bytes=True)
            records.append(merged)
        cursor=page.get("next")
        if cursor is None:
            break
        if not valid_sha(cursor) or cursor in cursors or len(cursors)>=10000:
            raise ValueError("invalid/repeated pagination cursor")
        cursors.add(cursor)
    return {"schema":1,"profile":profile,"complete":True,"next":None,"items":records}


def fetch_observations(base,token,profile):
    get=relay_get(base,token)
    cursor=None;seen=set();items=[]
    while True:
        query={"after":cursor} if cursor else {}
        page=get("/v1/wb/observations"+("?"+urlencode(query) if query else ""))
        if page.get("schema")!=1 or not isinstance(page.get("items"),list):
            raise ValueError("unexpected relay observations page schema")
        for item in page["items"]:
            if item.get("profile")==profile:
                items.append(item)
                if len(items)>100000:
                    raise ValueError("observation export too large; use bounded sessions")
        cursor=page.get("next")
        if cursor is None:break
        if not valid_sha(cursor) or cursor in seen or len(seen)>=10000:
            raise ValueError("invalid/repeated observation pagination cursor")
        seen.add(cursor)
    return {"schema":1,"profile":profile,"complete":True,"next":None,"items":items}


def dataset_args(p):
    p.add_argument("--dataset",required=True)
    p.add_argument("--synthetic-test-only",action="store_true",
                   help="explicit test corpus source, never emits OTA-installable artifact")


def experiment_args(p):
    p.add_argument("--games",type=int,default=1000,help="matched pairs (two simulations each)")
    p.add_argument("--seed",type=int,default=1)
    p.add_argument("--mode",choices=["replay","observed","statistical"],default="observed")
    p.add_argument("--max-batches",type=int,default=50)
    p.add_argument("--beam",type=int,default=12)
    p.add_argument("--cpu-threads",type=int,default=1,help="1..32 parallel CPU worker processes")


def parser():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="action",required=True)
    f=sub.add_parser("fetch-registry",help="download confirmed masks + cropped evidence via scoped token")
    f.add_argument("--relay",default=os.environ.get("WB_RELAY_URL"))
    f.add_argument("--profile",required=True)
    f.add_argument("--out",required=True)
    o=sub.add_parser("fetch-observations",help="download candidate raw observations, never approve")
    o.add_argument("--relay",default=os.environ.get("WB_RELAY_URL"));o.add_argument("--profile",required=True);o.add_argument("--out",required=True)
    c=sub.add_parser("curate-observations",help="bind explicit reviewed evidence to raw immutable observation ids")
    c.add_argument("--raw",required=True);c.add_argument("--decisions",required=True);c.add_argument("--profile",required=True);c.add_argument("--out",required=True)
    b=sub.add_parser("build-dataset")
    b.add_argument("--registry",required=True);b.add_argument("--observations",required=True)
    b.add_argument("--profile",required=True);b.add_argument("--out",required=True)
    v=sub.add_parser("validate");dataset_args(v)
    dm=sub.add_parser("dataset-manifest");dataset_args(dm);dm.add_argument("--out",required=True)
    e=sub.add_parser("explore",help="shape-only owner-spec hypothesis, no training/model")
    dataset_args(e);e.add_argument("--games",type=int,default=10);e.add_argument("--seed",type=int,default=1)
    e.add_argument("--max-batches",type=int,default=25);e.add_argument("--beam",type=int,default=12)
    t=sub.add_parser("train");dataset_args(t);experiment_args(t);t.add_argument("--out",required=True)
    t.add_argument("--resume",action="store_true");t.add_argument("--checkpoint-every",type=int,default=100)
    t.add_argument("--round-pairs",type=int,default=20);t.add_argument("--eval-games",type=int,default=100)
    t.add_argument("--model-version",type=int,default=1)
    r=sub.add_parser("evaluate");dataset_args(r);experiment_args(r);r.add_argument("--candidate",required=True)
    r.add_argument("--champion");r.add_argument("--out",required=True)
    h=sub.add_parser("challenge");dataset_args(h);h.add_argument("--hard-cases",required=True)
    h.add_argument("--out",required=True);h.add_argument("--beam",type=int,default=128)
    d=sub.add_parser("distribution");dataset_args(d);d.add_argument("--out",required=True)
    return p


def model_weights(path,corpus):
    path=Path(path)
    model=load_json(path)
    if model.get("schema")!=1 or model.get("model_type")!="linear_board_features_v1" or \
       model.get("kind")!="wb_weights" or model.get("profile_id")!=corpus.profile or \
       model.get("status") != ("synthetic_test" if corpus.fixture else "candidate"):
        raise ValueError("unexpected candidate type/status/profile")
    for name in ("dataset_sha256","rule_sha256","registry_sha256"):
        if model.get(name)!=getattr(corpus,name):
            raise ValueError("candidate incompatible with dataset: "+name)
    payload=load_json(path.with_name("weights.json"))
    actual=path.with_name("weights.json").read_bytes()
    from hashlib import sha256
    if sha256(actual).hexdigest()!=model.get("weights_sha256") or len(actual)!=model.get("weights_bytes") or \
       payload.get("schema")!=1 or payload.get("model_type")!="linear_board_features_v1":
        raise ValueError("bad weight digest/schema")
    return validate_weights(payload["weights"])


def distribution_report(corpus):
    if not corpus.ready:
        raise ValueError("dataset gate not ready")
    tr=Counter(b for s in corpus.train for b in s[2])
    te=Counter(b for s in corpus.heldout for b in s[2])
    counts=Counter({m:0 for m in corpus.masks})
    for batch,n in tr.items():
        for m in batch:counts[m]+=n
    total=sum(counts.values())
    k=len(corpus.masks)
    probs={m:(counts[m]+1)/(total+k) for m in counts}
    n_train=sum(tr.values())
    def base(b):
        return math.prod(probs[m] for m in b)
    # One pseudo-observation of independent baseline smooths unseen tuples without inventing observed batches.
    def observed(b):
        return (tr[b]+base(b))/(n_train+1)
    denom=sum(te.values())
    independent=-sum(n*math.log(base(b)) for b,n in te.items())/denom
    joint=-sum(n*math.log(observed(b)) for b,n in te.items())/denom
    return {"schema":1,"source":"synthetic_test" if corpus.fixture else "observed_batches_heldout",
            "dataset_sha256":corpus.dataset_sha256,"train_sessions":len(corpus.train),"heldout_sessions":len(corpus.heldout),
            "train_batches":n_train,"heldout_batches":denom,
            "shape_occurrence_counts":dict(counts),"distinct_train_batches":len(tr),
            "independent_negative_log_likelihood":independent,"observed_batch_smoothed_negative_log_likelihood":joint,
            "conditional_model_status":"not_enabled_without_field_corroboration",
            "limitation":"Observed frequencies are sample statistics, not knowledge of the game's algorithm."}


def run(args):
    if args.action in ("fetch-registry","fetch-observations"):
        token=os.environ.get("WB_TOKEN")
        if not token or not args.relay:
            raise ValueError("set WB_TOKEN and trusted WB_RELAY_URL (or --relay); token never stored in export")
        value=(fetch_registry if args.action=="fetch-registry" else fetch_observations)(args.relay,token,args.profile)
        atomic_json(args.out,value)
        return {"status":"complete",("confirmed_shapes" if args.action=="fetch-registry" else "candidate_observations"):len(value["items"])}
    if args.action=="curate-observations":
        value=curate(load_json(args.raw),load_json(args.decisions),args.profile)
        atomic_json(args.out,value)
        return {"status":"complete","reviewed_transitions":len(value["rule_profile"]["evidence"]),
                "sessions":len(value["sessions"]),"unreviewed_observations":value["unreviewed_observations"]}
    if args.action=="build-dataset":
        value=build_dataset(load_json(args.registry),load_json(args.observations),args.profile)
        corpus=validate(value)
        atomic_json(args.out,value)
        return corpus.report()
    corpus=validate(load_json(args.dataset),args.synthetic_test_only)
    if args.action=="validate":return corpus.report()
    if args.action=="explore":
        if not corpus.masks or not 1<=args.games<=10000 or not 1<=args.max_batches<=MAX_BATCHES:
            raise ValueError("confirmed masks and bounded games/batches are required")
        policy=Policy(corpus.masks,DEFAULT_WEIGHTS,args.beam)
        outcomes=[simulate(policy,sample((),"explore",seed_for(args.seed,"explore",i),args.max_batches,corpus.masks))
                  for i in range(args.games)]
        return {"source":"synthetic_test" if corpus.fixture else "owner_specification_hypothesis",
                "simulated_games":len(outcomes),"mean_placements":sum(x.placed for x in outcomes)/len(outcomes),
                "mean_lines":sum(x.rows+x.cols for x in outcomes)/len(outcomes),
                "training_ready":False,"candidate_model_written":False,"blockers":list(corpus.blockers)}
    if not corpus.ready:
        raise ValueError("dataset gate not ready: "+"; ".join(corpus.blockers))
    if args.action=="dataset-manifest":
        if corpus.fixture:raise ValueError("synthetic fixture never emits a verified dataset manifest")
        value={"schema":1,"profile_id":corpus.profile,"validation_status":"verified",**corpus.report()}
        atomic_json(args.out,value);return value
    if args.action=="train":
        signal.signal(signal.SIGINT,request_stop);signal.signal(signal.SIGTERM,request_stop)
        return training(corpus,args.out,args.games,args.seed,args.mode,args.max_batches,args.beam,
                        args.checkpoint_every,args.round_pairs,args.resume,args.model_version,args.eval_games,args.cpu_threads)
    if args.action=="evaluate":
        if not 1<=args.max_batches<=MAX_BATCHES:
            raise ValueError("invalid max-batches")
        weights=model_weights(args.candidate,corpus)
        champ=model_weights(args.champion,corpus) if args.champion else DEFAULT_WEIGHTS
        result=evaluated(corpus,weights,champ,args.games,args.seed,args.mode,args.max_batches,args.beam,args.cpu_threads)
        atomic_json(args.out,result);return result
    if args.action=="challenge":
        data=load_json(args.hard_cases)
        if data.get("schema")!=1 or data.get("dataset_sha256")!=corpus.dataset_sha256:
            raise ValueError("hard-case dataset mismatch")
        policy=Policy(corpus.masks,DEFAULT_WEIGHTS,args.beam)
        result=[]
        for case in data["cases"]:
            after,actions,remaining=policy.plan(from_hex(case["board"]),case["masks"])
            result.append({"case":case["hard_case_id"],"after":to_hex(after),"actions":[list(x) for x in actions],
                           "remaining":list(remaining),"classification":"simulated_route_found" if not remaining
                           else "still_blocked_under_current_search_budget_not_proof"})
        report={"schema":1,"source":"synthetic_test" if corpus.fixture else "simulation","cases":result,
                "resolved":sum(not x["remaining"] for x in result),"total":len(result),"beam":args.beam}
        atomic_json(args.out,report);return report
    if args.action=="distribution":
        result=distribution_report(corpus);atomic_json(args.out,result);return result
    raise ValueError("unknown command")


def main(argv=None):
    args=parser().parse_args(argv)
    try:
        result=run(args)
        print(json.dumps(result,indent=2,ensure_ascii=False,allow_nan=False))
        return 2 if args.action in ("validate","build-dataset") and not result.get("training_ready") else 0
    except (ValueError,OSError,KeyError,TypeError,RuntimeError) as e:
        # Do not include request headers or token. urllib HTTP errors contain URL/status only.
        print(json.dumps({"status":"blocked","reason":str(e)},ensure_ascii=False),file=sys.stderr)
        return 2


if __name__=="__main__":
    sys.exit(main())
