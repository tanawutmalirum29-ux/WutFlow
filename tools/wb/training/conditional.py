"""Research-only board-conditioned next-tray shape marginals.

Input: independently reviewed real full-tray observations, not arbitrary
generated puzzles or raw cloud candidates. Never exports a production model.
Session-grouped evaluation prevents adjacent screenshots leaking across folds.
"""
import argparse
from collections import Counter
from functools import lru_cache
import hashlib
import json
import math
import re
from pathlib import Path
from statistics import mean

from .simulator import anchors, from_hex, parse_shape, matrix_apply, ROWS, COLS
from .fair import feasibility, PROVEN, UNKNOWN

PROVENANCE = {
    "visually_reviewed_clip_frame+trace",
    "verified_cloud_refill_after_crop+visual_tray",
    "matrix+visual_reviewed_video_board_and_plan",
    "trace_board_match+visual_full_tray",
    "verified_automatic_full_board_photo",
}


def validate(rows, registry, evidence_root=None):
    """Verify exact hashes + slot-index witness using independent Matrix.
    A manifest is not a substitute for visual review: only use accepted rows.
    """
    masks = frozenset(registry)
    if not masks or len(masks)>512:
        raise ValueError("reviewed oriented registry required")
    for s in masks:
        parse_shape(s)
    unique = {}
    for row in rows:
        session = row.get("session")
        if not isinstance(session,str) or not session or len(session)>128 or row.get("provenance") not in PROVENANCE:
            raise ValueError("independently reviewed session and provenance required")
        b = from_hex(row.get("board"))
        if any(b&m == m for m in ROWS+COLS):
            raise ValueError("unsettled full line")
        tray = tuple(row.get("masks", []))
        if len(tray)!=3 or any(s not in masks for s in tray):
            raise ValueError("unreviewed mask or partial tray")
        digest=row.get("evidence_sha256","")
        if not re.fullmatch(r"[0-9a-f]{64}",digest):
            raise ValueError("evidence SHA-256 required")
        if evidence_root is not None:
            root=Path(evidence_root).resolve()
            path=(root/row["evidence"]).resolve()
            if not path.is_relative_to(root):
                raise ValueError("evidence outside root")
            if hashlib.sha256(path.read_bytes()).hexdigest()!=digest:
                raise ValueError("evidence changed")
        witness=row.get("witness")
        if not isinstance(witness,list) or len(witness)!=3 or sorted(a[0] for a in witness)!=[0,1,2]:
            raise ValueError("complete witness required")
        current=b
        for slot,x,y in witness:
            current,*_=matrix_apply(current,tray[slot],x,y)
        unique.setdefault((session,b,tray),(session,b,tray))
    if len({s for s,_,_ in unique})<2:
        raise ValueError("split by at least two separate recording sessions")
    return list(unique.values()),tuple(sorted(masks))


def compare(rows, shapes, budget=100_000):
    """Fixed variants; lower marginal log loss is better. No tuning on folds."""
    @lru_cache(maxsize=4096)
    def features(board):
        mobility=[sum(not board&bits for _,_,bits in anchors(s))/len(anchors(s)) for s in shapes]
        return (board.bit_count()/64,max((board&m).bit_count() for m in ROWS)/8,
                max((board&m).bit_count() for m in COLS)/8,*mobility)

    def distance(a,b):
        f,g=features(a),features(b)
        return math.sqrt((f[0]-g[0])**2+.2*(f[1]-g[1])**2+.2*(f[2]-g[2])**2+
                        sum((x-y)**2 for x,y in zip(f[3:],g[3:]))/len(shapes))

    @lru_cache(maxsize=32768)
    def status(board,tray):
        return feasibility(board,tray,budget).status

    def predict(train,board,model):
        counts=Counter(s for _,_,tray in train for s in tray)
        g={s:(counts[s]+1)/(sum(counts.values())+len(shapes)) for s in shapes}
        if model=="uniform":
            return {s:1/len(shapes) for s in shapes},0
        if model=="frequency":
            return g,0
        if model.startswith("feasible"):
            # Draw among previously observed whole trays only; unresolved
            # search is censored, not evidence of an impossible draw.
            local=[(r,1.0 if model=="feasible_frequency" else math.exp(-distance(board,r[1])/.25))
                   for r in train if status(board,tuple(sorted(r[2])))==PROVEN]
            prior=12
            unknown=sum(status(board,tuple(sorted(r[2])))==UNKNOWN for r in train)
        elif model=="occupancy":
            near=sorted(train,key=lambda t:abs(t[1].bit_count()-board.bit_count()))[:12]
            local=[(r,math.exp(-abs(r[1].bit_count()-board.bit_count())/8)) for r in near]
            prior=36;unknown=0
        else:
            near=sorted(train,key=lambda t:distance(board,t[1]))[:12]
            local=[(r,math.exp(-distance(board,r[1])/.25)) for r in near]
            prior=36;unknown=0
        probs={s:prior*g[s] for s in shapes}
        total=prior
        for (_,_,tray),weight in local:
            for m in tray:
                probs[m]+=weight
                total+=weight
        return {s:v/total for s,v in probs.items()},unknown

    methods=("uniform","frequency","occupancy","geometry","feasible_frequency","feasible_geometry")
    folds=[]
    for session in sorted({s for s,_,_ in rows}):
        train=[r for r in rows if r[0]!=session]
        test=[r for r in rows if r[0]==session]
        results={}
        for model in methods:
            loss=[];recall=[];unknown=0
            for _,board,tray in test:
                p,u=predict(train,board,model)
                top=set(sorted(p,key=p.get,reverse=True)[:5])
                loss.append(-sum(math.log(p[m]) for m in tray)/3)
                recall.append(sum(m in top for m in tray)/3)
                unknown+=u
            results[model]={"log_loss":mean(loss),"top5_recall":mean(recall),"unknown_candidate_searches":unknown}
        folds.append({"test_count":len(test),"train_count":len(train),"models":results})
    overall={m:{k:sum(f["test_count"]*f["models"][m][k] for f in folds)/len(rows)
                for k in ("log_loss","top5_recall")} for m in methods}
    return {"schema":1,"source":"reviewed_real_board_tray_snapshots","status":"research_only_no_promotion",
            "row_count":len(rows),"shape_count":len(shapes),"folds":folds,"overall":overall,
            "winner_by_log_loss":min(methods,key=lambda m:overall[m]["log_loss"]),
            "limits":["Marginal shape probabilities, not exact joint tray forecasts.",
                      "Current board can affect future game distribution; no generator is verified.",
                      "Use whole held-out sessions; no alternative path is real-game evidence.",
                      "UNKNOWN feasibility never used as impossible proof. Production ranking unchanged."]}


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--reviewed",required=True,type=Path)
    ap.add_argument("--registry",required=True,type=Path,help="JSON array of independently reviewed oriented masks")
    ap.add_argument("--evidence-root",required=True,type=Path)
    ap.add_argument("--out",required=True,type=Path)
    args=ap.parse_args()
    raw=args.reviewed.read_bytes()
    registry=args.registry.read_bytes()
    rows,shapes=validate(json.loads(raw),json.loads(registry),args.evidence_root)
    result=compare(rows,shapes)
    result["dataset_sha256"]=hashlib.sha256(raw).hexdigest()
    result["registry_sha256"]=hashlib.sha256(registry).hexdigest()
    args.out.write_text(json.dumps(result,indent=2)+"\n")
    print(json.dumps(result["overall"],indent=2))

if __name__=="__main__":
    main()
