"""Convert reviewed raw relay observations without silently promoting candidates.

The reviewer must actually verify the real visible evidence. A JSON decision is
an attestation, not cryptographic proof of a screenshot. Checks below bind that
decision to the exact immutable raw payload and capture digest, and reject any
inconsistent simulator replay. No candidate is approved merely because it fits
the rule hypothesis.
"""
from collections import defaultdict
from hashlib import sha256
import json

from .corpus import valid_sha, require_sha, digest, evidence
from .simulator import apply, matrix_apply, from_hex, to_hex, parse_shape


def curate(raw, decisions, profile):
    if raw.get("schema",raw.get("schema_version"))!=1 or raw.get("next") or raw.get("next_cursor") or raw.get("complete") is False:
        raise ValueError("complete v1 observation export required")
    if decisions.get("schema")!=1 or decisions.get("profile_id")!=profile:
        raise ValueError("review profile/schema mismatch")
    review={}
    png=decisions.get("evidence_png",{})
    if not isinstance(png,dict):raise ValueError("reviewed PNG evidence mapping required")
    used_png=set()
    def bind_png(d,expected):
        if d.get("evidence_sha256")!=expected or any(not valid_sha(v) for v in expected):
            raise ValueError("review must bind exact actual event PNG evidence refs")
        for v in expected:
            if v not in png:raise ValueError("reviewed event PNG bytes missing")
            evidence({"evidence_sha256":v,"evidence_base64":png[v]},"reviewed event PNG",require_bytes=True)
            used_png.add(v)
        return list(expected)
    for d in decisions.get("decisions",[]):
        ident=require_sha(d.get("id"),"review id")
        if ident in review:
            raise ValueError("duplicate decision id")
        if d.get("decision")!="verified" or d.get("attestation")!="actual_visible_evidence_reviewed" or \
           not isinstance(d.get("reviewer"),str) or not d["reviewer"].strip():
            raise ValueError("only explicit reviewer verified observations accepted")
        if not isinstance(d.get("capture_sha256"),list) or not d["capture_sha256"] or \
           any(not valid_sha(v) for v in d["capture_sha256"]):
            raise ValueError("review must bind the actual capture hashes")
        if not isinstance(d.get("evidence_sha256"),list) or not 1<=len(d["evidence_sha256"])<=2 or any(not valid_sha(v) for v in d["evidence_sha256"]):
            raise ValueError("review must bind actual source PNG evidence hashes, separately from captures")
        review[ident]=d
    found=set()
    transitions=[];refills=[];ends=[];batches=defaultdict(list)
    coverage=set()
    for record in raw.get("items",[]):
        ident=record.get("id")
        if ident not in review:
            continue
        if ident in found:
            raise ValueError("duplicate reviewed raw id")
        found.add(ident)
        if record.get("profile")!=profile or record.get("review_status")!="candidate" or record.get("verified") is not False:
            raise ValueError("unexpected raw observation scope/status")
        payload_text=record.get("payload_text")
        if not isinstance(payload_text,str) or sha256(payload_text.encode("utf-8")).hexdigest()!=ident:
            raise ValueError("raw payload exact hash mismatch")
        p=json.loads(payload_text)
        if p!=record.get("payload") or p.get("schema")!=1 or p.get("source")!="real" or p.get("game_id")!="wb" or \
           p.get("review_status")!="needs_validation" or p.get("profile_id")!=profile:
            raise ValueError("raw payload invalid profile/source/schema")
        if p.get("provenance")=="wb_auto_diagnostic":
            raise ValueError("Auto device diagnostics are not training evidence")
        session=p.get("session_id")
        if not isinstance(session,str) or not session:
            raise ValueError("raw session missing")
        kind=record.get("kind")
        common={"session_id":session,"source":"real","review_status":"verified",
                "evidence_sha256":ident,"reviewer":review[ident]["reviewer"],
                "review_attestation":review[ident]["attestation"]}
        if kind=="batch":
            if p.get("provenance")=="observed_tray_snapshot":
                raise ValueError("tray snapshot is discovery evidence only, not rule/batch training")
            cap=require_sha(p.get("capture_sha256"),"batch capture")
            common["event_evidence_sha256"]=bind_png(review[ident],[p.get("capture_evidence_sha256")])
            if review[ident]["capture_sha256"]!=[cap] or p.get("provenance")!="observed_full_tray":
                raise ValueError("batch review/capture mismatch")
            if type(p.get("sequence")) is not int or p["sequence"]<0 or type(p.get("stamp_ms")) is not int or p["stamp_ms"]<0:
                raise ValueError("invalid batch sequence/time")
            masks=p.get("masks")
            if not isinstance(masks,list) or len(masks)!=3:
                raise ValueError("batch must hold three pieces")
            for mask in masks:parse_shape(mask)
            board=to_hex(from_hex(p["board"]))
            batches[session].append({**common,"raw_sequence":p["sequence"],"stamp_ms":p["stamp_ms"],
                                     "continuity":p.get("continuity"),"board":board,"masks":masks,
                                     "capture_sha256":cap})
        elif kind=="transition":
            before_cap=require_sha(p.get("before_capture_sha256"),"before capture")
            after_cap=require_sha(p.get("after_capture_sha256"),"after capture")
            common["event_evidence_sha256"]=bind_png(review[ident],[p.get("before_evidence_sha256"),p.get("after_evidence_sha256")])
            if review[ident]["capture_sha256"]!=[before_cap,after_cap] or before_cap==after_cap or \
               p.get("provenance")!="inferred_unique_rule_match":
                raise ValueError("transition review/capture mismatch")
            if type(p.get("before_stamp_ms")) is not int or type(p.get("after_stamp_ms")) is not int or \
               p["before_stamp_ms"]>=p["after_stamp_ms"]:
                raise ValueError("nonsequential transition")
            before=from_hex(p["before"]);after=from_hex(p["after"])
            mask=p["mask"];a,rows,cols=apply(before,mask,p["x"],p["y"])
            rmask=sum(1<<r for r in rows);cmask=sum(1<<c for c in cols)
            if matrix_apply(before,mask,p["x"],p["y"])!=(a,rows,cols) or after!=a or \
               p.get("candidate_cleared_rows_mask")!=rmask or p.get("candidate_cleared_cols_mask")!=cmask:
                raise ValueError("reviewed record contradicts field rule hypothesis")
            if p.get("row_count")!=len(rows) or p.get("col_count")!=len(cols):
                raise ValueError("reviewed line count mismatch")
            row_kind="simultaneous" if rows and cols else "row" if rows else "column" if cols else "no_clear"
            coverage.add(row_kind)
            transitions.append({**common,"before":p["before"],"after":p["after"],"mask":mask,"x":p["x"],"y":p["y"],
                                "row_mask":rmask,"col_mask":cmask,"row_count":len(rows),"col_count":len(cols),
                                "before_capture_sha256":before_cap,"after_capture_sha256":after_cap})
            bt,at=p.get("before_tray"),p.get("after_tray")
            if p.get("refill_observed") is True:
                if not isinstance(bt,list) or len(bt)!=3 or sum(v is not None for v in bt)!=1 or \
                   type(p.get("slot")) is not int or not 0<=p["slot"]<3 or bt[p["slot"]]!=mask or \
                   not isinstance(at,list) or len(at)!=3 or any(v is None for v in at):
                    raise ValueError("refill observation not supported by tray transition")
                for v in at:parse_shape(v)
                # Derived reference has distinct record identity but retains its raw transition ID.
                refills.append({**common,"evidence_sha256":digest({"kind":"refill","raw_id":ident}),
                                "raw_transition_id":ident,"before_remaining":[],"after_masks":at})
        elif kind=="game_over":
            # Only real, independently reviewed UI evidence; never infer solely from no legal move.
            cap=require_sha(p.get("capture_sha256"),"game-over capture")
            common["event_evidence_sha256"]=bind_png(review[ident],[p.get("capture_evidence_sha256"),p.get("ui_evidence_sha256")])
            if review[ident]["capture_sha256"]!=[cap] or p.get("provenance")!="observed_game_over" or p.get("ui_proof_type")!="verified_template" or \
               p.get("candidate_has_legal_move") is not False or not valid_sha(p.get("ui_template_sha256")) or not valid_sha(p.get("ui_region_sha256")):
                raise ValueError("game-over review/capture mismatch")
            ends.append({**common,"board":to_hex(from_hex(p["board"])),"remaining_masks":p["remaining_masks"],
                         "capture_sha256":cap})
        else:raise ValueError("unsupported reviewed record kind")
    if found!=set(review):
        raise ValueError("some reviewed records missing from raw export")
    # Optionally import independently reviewed real UI game-over evidence from manual export.
    # The gate subsequently checks board + all legal anchors.
    for e in decisions.get("reviewed_game_over",[]):
        if e.get("source")!="real" or e.get("review_status")!="verified" or \
           e.get("review_attestation")!="actual_visible_evidence_reviewed" or not e.get("reviewer"):
            raise ValueError("explicit real game-over evidence review required")
        require_sha(e.get("evidence_sha256"),"game-over proof")
        refs=e.get("event_evidence_sha256")
        if not isinstance(refs,list) or len(refs)!=2:raise ValueError("manual game-over proof needs actual board/tray and UI PNG evidence")
        bind_png({"evidence_sha256":refs},refs)
        ends.append(dict(e))
    sessions=[]
    for name,items in sorted(batches.items()):
        items.sort(key=lambda b:b["raw_sequence"])
        # Gaps are not secretly joined. Keep longest contiguous prefix; require
        # the reviewer to obtain missing evidence before extending a replay.
        for a,b in zip(items,items[1:]):
            if b["raw_sequence"]!=a["raw_sequence"]+1 or b["stamp_ms"]<=a["stamp_ms"] or b["continuity"] is not True:
                raise ValueError("reviewed batch sequence has gap or stale timestamp; retain independent contiguous session evidence")
        transformed=[{"sequence":i,"source":"real","review_status":"verified",
                      "evidence_sha256":b["evidence_sha256"],"masks":b["masks"],
                      "raw_sequence":b["raw_sequence"],"board":b["board"],"capture_sha256":b["capture_sha256"],
                      "reviewer":b["reviewer"],"review_attestation":b["review_attestation"],"event_evidence_sha256":b["event_evidence_sha256"]}
                     for i,b in enumerate(items)]
        sessions.append({"source":"real","session_id":name,"initial_board":items[0]["board"],"batches":transformed})
    covered={"no_clear","row","column","simultaneous"}<=coverage
    return {"schema":1,"profile_id":profile,"rule_profile":{"width":8,"height":8,"tray_size":3,
            "clear":"simultaneous_full_lines","status":"verified" if covered else "observed",
            "refill":"after_three_placements","refill_status":"verified" if refills else "unknown",
            "game_over":"no_legal_move","game_over_status":"verified" if ends else "unknown",
            "evidence":transitions,"refill_evidence":refills,"game_over_evidence":ends},
            "sessions":sessions,"evidence_png":{h:png[h] for h in sorted(used_png)},"review_decisions_sha256":digest(decisions),
            "raw_export_sha256":digest(raw),"unreviewed_observations":len(raw.get("items",[]))-len(found)}
