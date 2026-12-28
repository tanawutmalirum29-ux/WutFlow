"""Inspect WutFlow exported observations. Results are candidates, not training truth."""
import argparse,json,math
from pathlib import Path
p=argparse.ArgumentParser(description=__doc__)
p.add_argument("file",type=Path)
p.add_argument("--out",type=Path)
a=p.parse_args()
assert a.file.stat().st_size<=5*1024*1024,"export too large"
data=json.loads(a.file.read_text())
assert data["kind"]=="wutflow-layout-observations" and data["schema"]==1
assert len(data["frames"])<=36
clusters=[]
for frame in data["frames"]:
    if frame["layout_registration"]!="multi_anchor" or frame["anchors"]<2:
        continue
    assert len(frame["observations"])<=24
    for row in frame["observations"]:
        if row["source"]!="visual" or "layout_center" not in row:continue
        x,y=(row["layout_center"][k] for k in ("x","y"))
        score=row["confidence"]
        if not all(math.isfinite(v) for v in (x,y,score)) or score<.90:continue
        group=next((g for g in clusters if g["type_id"]==row["type_id"] and math.hypot(g["x"]-x,g["y"]-y)<.35),None)
        if group is None:
            clusters.append(dict(type_id=row["type_id"],x=x,y=y,count=1,best=score,human_reviewed=False))
        else:
            n=group["count"];group["x"]=(group["x"]*n+x)/(n+1);group["y"]=(group["y"]*n+y)/(n+1)
            group["count"]+=1;group["best"]=max(group["best"],score)
result=dict(kind="layout-review-candidates",review_required=True,candidates=clusters)
out=json.dumps(result,indent=2,ensure_ascii=False)
if a.out:a.out.write_text(out+"\n")
else:print(out)
