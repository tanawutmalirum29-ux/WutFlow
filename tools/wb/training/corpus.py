"""Immutable, provenance-aware WB corpus builder and validation gates."""
from dataclasses import dataclass
from pathlib import Path
from hashlib import sha256
import base64
import json
import re

from .simulator import parse_shape, from_hex, apply, matrix_apply, ROWS, COLS, legal_moves

HEX = re.compile(r"[0-9a-f]{64}")
PROFILE = re.compile(r"[A-Za-z0-9_.:-]{1,160}")
MAX_BYTES = 128 * 1024 * 1024


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False,
                      allow_nan=False).encode("utf-8")


def digest(value):
    return sha256(canonical(value)).hexdigest()


def load_json(path):
    path = Path(path)
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("JSON exceeds corpus size limit")
    return json.loads(path.read_text(encoding="utf-8"))


def valid_sha(value):
    return isinstance(value, str) and bool(HEX.fullmatch(value))


def require_sha(value, label):
    if not valid_sha(value):
        raise ValueError(f"{label}: expected SHA256")
    return value


def evidence(record, label, require_bytes=False):
    """Digest-check supplied bytes; retained real provenance still depends on upstream review.
    Do not let an unverified screenshot or a hash claim replace an observed transition.
    """
    claimed = require_sha(record.get("evidence_sha256",record.get("crop_sha256")), label)
    raw = record.get("crop_png",record.get("evidence_base64"))
    if raw is None:
        if require_bytes:
            raise ValueError(label + ": evidence bytes missing")
        return claimed
    if not isinstance(raw, str) or len(raw) > 4*1024*1024:
        raise ValueError(label + ": excessive/invalid evidence")
    try:
        decoded = base64.b64decode(raw, validate=True)
    except Exception as e:
        raise ValueError(label + ": invalid base64 evidence") from e
    if sha256(decoded).hexdigest() != claimed or not decoded.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError(label + ": bytes/hash/PNG mismatch")
    return claimed


def build_dataset(registry, observations, profile):
    """Convert complete cloud shape export + reviewed transition export. No synthetic shapes.
    Exports may come from authenticated API or a file; this function does not trust credentials.
    """
    if registry.get("schema",registry.get("schema_version")) != 1:
        raise ValueError("unrecognized registry schema")
    if registry.get("next") or registry.get("next_cursor") or registry.get("has_more") or registry.get("complete") is False:
        raise ValueError("incomplete registry export: collect all pages first")
    if registry.get("profile_id",registry.get("profile",profile)) != profile:
        raise ValueError("registry profile mismatch")
    if observations.get("schema_version",observations.get("schema")) != 1 or \
       observations.get("profile_id",profile) != profile:
        raise ValueError("transition export schema/profile mismatch")
    shapes = []
    for r in registry.get("shapes",registry.get("items",[])):
        if r.get("profile_id", r.get("profile",profile)) != profile:
            raise ValueError("mixed registry profiles")
        if r.get("status","").lower() != "confirmed":
            continue
        mask = parse_shape(r["mask"]).mask
        observed = {
            "mask":mask,"status":"confirmed","source":"real",
            "id":r.get("id",r.get("shape_id")),
            "evidence_sha256":evidence(r, "shape " + mask),
            "review_provenance":r.get("review_provenance",r.get("provenance"))
        }
        if r.get("crop_png") is not None:
            observed["crop_png"] = r["crop_png"]
        shapes.append(observed)
    return {
        "schema_version": 1, "source":"cloud_confirmed_registry", "profile_id":profile,
        "shapes": sorted(shapes,key=lambda r:r["mask"]),
        "rule_profile":observations.get("rule_profile",{}),
        "sessions": observations.get("sessions",[]),
        "evidence_png": observations.get("evidence_png",{}),
        "source_registry_sha256":digest(registry),
        "source_observations_sha256":digest(observations),
    }


@dataclass(frozen=True)
class Corpus:
    profile: str
    masks: tuple
    dataset_sha256: str
    registry_sha256: str
    rule_sha256: str
    sessions: tuple
    train: tuple
    heldout: tuple
    blockers: tuple
    coverage: tuple
    fixture: bool

    @property
    def ready(self):
        return not self.blockers

    def report(self):
        return {"training_ready":self.ready,"fixture_only":self.fixture,"profile_id":self.profile,
                "dataset_sha256":self.dataset_sha256,"registry_sha256":self.registry_sha256,
                "rule_sha256":self.rule_sha256,"confirmed_shapes":len(self.masks),
                "real_sessions":0 if self.fixture else len(self.sessions),
                "fixture_sessions":len(self.sessions) if self.fixture else 0,
                "train_sessions":len(self.train),"heldout_sessions":len(self.heldout),
                "verified_transition_kinds":list(self.coverage),"blockers":list(self.blockers)}


def validate(dataset, fixture=False):
    if not isinstance(dataset, dict) or dataset.get("schema_version") != 1:
        raise ValueError("unsupported dataset schema")
    expected = "synthetic_test" if fixture else "cloud_confirmed_registry"
    if dataset.get("source") != expected:
        raise ValueError("dataset source must be " + expected)
    profile = dataset.get("profile_id")
    if not isinstance(profile, str) or not PROFILE.fullmatch(profile):
        raise ValueError("invalid profile")
    source = "synthetic_test" if fixture else "real"
    blockers = []
    masks, ids, evidence_hashes, registry = set(),set(),set(),[]
    for record in dataset.get("shapes", []):
        mask = parse_shape(record["mask"]).mask
        if record.get("status") != "confirmed" or record.get("source") != source:
            raise ValueError("registry contains unconfirmed/non-real shape")
        ident = record.get("id")
        if not isinstance(ident,str) or not ident or len(ident)>200 or ident in ids or mask in masks:
            raise ValueError("missing/duplicate shape id or oriented mask")
        proof = evidence(record, "shape "+mask, require_bytes=not fixture)
        if not fixture and ident != sha256((profile+"\0"+mask).encode()).hexdigest():
            raise ValueError("cloud shape id/profile/mask digest mismatch")
        if not fixture and record.get("review_provenance") not in ("user_tap_on_game_overlay","owner_confirmed","manual_review"):
            raise ValueError("shape review provenance missing")
        if proof in evidence_hashes:
            raise ValueError("different masks share evidence hash")
        evidence_hashes.add(proof)
        masks.add(mask)
        ids.add(ident)
        registry.append({"mask":mask,"id":ident,"status":"confirmed","evidence_sha256":proof})
    if not masks:
        blockers.append("Collect and confirm real shape masks in WB; sync their evidence to Cloudflare.")
    rule = dataset.get("rule_profile",{})
    if rule.get("status") != "verified" or rule.get("clear") != "simultaneous_full_lines" or \
       rule.get("width") != 8 or rule.get("height") != 8 or rule.get("tray_size") != 3:
        blockers.append("Rule profile not verified from real transitions: 8x8, tray size 3, simultaneous full-line clear.")
    evidence_png=dataset.get("evidence_png",{})
    if not isinstance(evidence_png,dict):raise ValueError("event PNG evidence map must be an object")
    def is_reviewed(t,proof_count):
        if t.get("source")!=source or t.get("review_status")!="verified":return False
        if fixture:return True
        refs=t.get("event_evidence_sha256")
        if t.get("review_attestation")!="actual_visible_evidence_reviewed" or not t.get("reviewer") or \
           not isinstance(refs,list) or len(refs)!=proof_count or any(not valid_sha(v) or v not in evidence_png for v in refs):
            return False
        for v in refs:evidence({"evidence_sha256":v,"evidence_base64":evidence_png[v]},"reviewed event PNG",require_bytes=True)
        return True
    coverage, seen_evidence, verified = set(),set(),[]
    for t in rule.get("evidence", []):
        if not is_reviewed(t,2):
            raise ValueError("rule evidence has unverified provenance")
        proof = evidence(t,"rule transition")
        if proof in seen_evidence:
            raise ValueError("duplicate rule evidence")
        seen_evidence.add(proof)
        if t.get("mask") not in masks or not t.get("session_id"):
            raise ValueError("rule evidence mask/session unknown")
        before,after = from_hex(t["before"]),from_hex(t["after"])
        if any(before&m==m for m in ROWS+COLS):
            raise ValueError("rule replay begins on board with an uncleared full line")
        actual = apply(before,t["mask"],t["x"],t["y"])
        ref = matrix_apply(before,t["mask"],t["x"],t["y"])
        row_mask=sum(1<<r for r in actual[1]); col_mask=sum(1<<c for c in actual[2])
        if actual!=ref or actual[0]!=after or type(t.get("row_mask")) is not int or \
           type(t.get("col_mask")) is not int or row_mask!=t["row_mask"] or col_mask!=t["col_mask"] or \
           ("row_count" in t and len(actual[1])!=t["row_count"]) or ("col_count" in t and len(actual[2])!=t["col_count"]):
            raise ValueError("actual/reference/bitboard rule mismatch: quarantine evidence and review")
        kind = ("simultaneous" if actual[1] and actual[2] else "row" if actual[1] else
                "column" if actual[2] else "no_clear")
        coverage.add(kind)
        verified.append({k:t[k] for k in ("before","after","mask","x","y","row_mask","col_mask","session_id","source","review_status")} |
                        {"evidence_sha256":proof})
    required = {"no_clear","row","column","simultaneous"}
    if required-coverage:
        blockers.append("Capture missing real rule cases: " + ", ".join(sorted(required-coverage)))
    sessions = []
    names = set()
    batch_evidence = set()
    for s in dataset.get("sessions",[]):
        if s.get("source") != source:
            raise ValueError("mixed real/synthetic sessions")
        name = s.get("session_id")
        if not isinstance(name,str) or not name or len(name)>200 or name in names:
            raise ValueError("duplicate/missing session")
        names.add(name)
        initial = from_hex(s["initial_board"])
        if any(initial&m==m for m in ROWS+COLS):raise ValueError("initial session board still has full line")
        batches = []
        for b in s.get("batches",[]):
            if not is_reviewed(b,1) or b.get("sequence") != len(batches):
                raise ValueError("batch provenance/order not verified")
            proof = evidence(b,"observed batch")
            if proof in batch_evidence:
                raise ValueError("duplicate batch evidence")
            batch_evidence.add(proof)
            if "board" in b:
                actual_batch_board=from_hex(b["board"])
                if any(actual_batch_board&m==m for m in ROWS+COLS) or (not batches and actual_batch_board!=initial):
                    raise ValueError("observed batch board is inconsistent or not stable post-clear")
            shape_batch = b.get("masks")
            if not isinstance(shape_batch, list) or len(shape_batch)!=3 or any(m not in masks for m in shape_batch):
                raise ValueError("observed batch must contain three confirmed masks")
            batches.append(tuple(shape_batch))
        if not batches:
            raise ValueError("session lacks batches")
        sessions.append((name,initial,tuple(batches)))
    if not any(len(s[2]) > 1 for s in sessions):
        blockers.append("Collect actual consecutive three-piece refills with verified order.")
    refill = []
    for t in rule.get("refill_evidence",[]):
        if not is_reviewed(t,2) or t.get("session_id") not in names or \
           t.get("before_remaining")!=[] or not isinstance(t.get("after_masks"),list) or len(t["after_masks"])!=3 or \
           any(m not in masks for m in t["after_masks"]):
            raise ValueError("invalid refill evidence")
        proof=evidence(t,"refill evidence")
        if proof in seen_evidence:
            raise ValueError("duplicate rule evidence")
        seen_evidence.add(proof); refill.append(t)
    if not refill or rule.get("refill") != "after_three_placements" or rule.get("refill_status") != "verified":
        blockers.append("Verify the refill rule from real before/after tray observations.")
    ends=[]
    for t in rule.get("game_over_evidence",[]):
        if not is_reviewed(t,2) or t.get("session_id") not in names or \
           not isinstance(t.get("remaining_masks"),list) or not 1<=len(t["remaining_masks"])<=3 or \
           any(m not in masks for m in t["remaining_masks"]):
            raise ValueError("invalid game-over evidence")
        board=from_hex(t["board"])
        if any(board&m==m for m in ROWS+COLS):
            raise ValueError("game-over board has an uncleared full line")
        if any(any(legal_moves(board,m)) for m in t["remaining_masks"]):
            raise ValueError("claimed game over has legal move")
        proof=evidence(t,"game-over evidence")
        if proof in seen_evidence:
            raise ValueError("duplicate rule evidence")
        seen_evidence.add(proof); ends.append(t)
    if not ends or rule.get("game_over") != "no_legal_move" or rule.get("game_over_status") != "verified":
        blockers.append("Verify game-over/no-legal-move behavior; until then survival cutoff is a hypothesis.")
    if not fixture and any(t["session_id"] not in names for t in verified):
        blockers.append("Link rule evidence to recorded real sessions.")
    # Split by whole session, never individual frames or overlapping batches.
    ordered = sorted(sessions,key=lambda s: (sha256(("WB-HOLDOUT-V1:"+s[0]).encode()).hexdigest(),s[0]))
    heldout_count = max(1,len(ordered)//5) if len(ordered)>1 else 0
    held = tuple(ordered[:heldout_count]); train = tuple(ordered[heldout_count:])
    if not train or not held:
        blockers.append("Record at least two independent sessions for held-out evaluation.")
    registry_hash = digest(sorted(registry,key=lambda r:r["mask"]))
    rule_hash = digest({"width":rule.get("width"),"height":rule.get("height"),"tray_size":rule.get("tray_size"),
                        "clear":rule.get("clear"),"refill":rule.get("refill"),"game_over":rule.get("game_over"),
                        "status":rule.get("status"),"refill_status":rule.get("refill_status"),
                        "game_over_status":rule.get("game_over_status"),"evidence":sorted(verified,key=lambda r:r["evidence_sha256"]),
                        "refill_evidence":sorted(refill,key=lambda t:t["evidence_sha256"]),"game_over_evidence":sorted(ends,key=lambda t:t["evidence_sha256"])})
    return Corpus(profile,tuple(sorted(masks)),digest(dataset),registry_hash,rule_hash,tuple(ordered),
                  train,held,tuple(blockers),tuple(sorted(coverage)),fixture)


def verified_corpus_manifest(dataset,corpus):
    """Compact signed proof of verified corpus for Android replay gate.

    Full immutable corpus digests still bind all records. Include every confirmed
    orientation and one deterministic reviewed witness per rule case to bound the
    OTA manifest size; source records remain in the underlying private corpus.
    """
    if corpus.fixture or not corpus.ready or digest(dataset)!=corpus.dataset_sha256:
        raise ValueError("only matching real validated corpus may produce signed proof")
    if any(r["review_provenance"] not in ("owner_confirmed","user_tap_on_game_overlay") for r in dataset["shapes"]):
        raise ValueError("Android corpus requires owner-confirmed on-device shape reviews")
    registry=[{"id":r["id"],"mask":r["mask"],"evidence_sha256":r["evidence_sha256"],
               "review_provenance":"user_tap_on_game_overlay"} for r in dataset["shapes"]]
    registry.sort(key=lambda r:r["mask"])
    fields=("session_id","evidence_sha256","before","after","mask","x","y","row_mask","col_mask",
            "source","review_status","review_attestation")
    source_rule=dataset["rule_profile"]
    representatives={}
    for r in sorted(source_rule["evidence"],key=lambda r:r["evidence_sha256"]):
        category="simultaneous" if r["row_mask"] and r["col_mask"] else \
                 "row" if r["row_mask"] else "column" if r["col_mask"] else "no_clear"
        representatives.setdefault(category,{k:r[k] for k in fields})
    if set(representatives)!={"simultaneous","row","column","no_clear"}:
        raise ValueError("verified corpus rule proof does not cover all required cases")
    common=("session_id","evidence_sha256","source","review_status","review_attestation")
    refill=min(source_rule["refill_evidence"],key=lambda r:r["evidence_sha256"])
    gameover=min(source_rule["game_over_evidence"],key=lambda r:r["evidence_sha256"])
    output={"schema":1,"kind":"wb_verified_corpus","validation_status":"verified","runtime":1,
            "profile_id":corpus.profile,"dataset_sha256":corpus.dataset_sha256,
            "registry_sha256":corpus.registry_sha256,"rule_sha256":corpus.rule_sha256,
            "registry":registry,"rule_evidence":[representatives[k] for k in sorted(representatives)],
            "counts":{"confirmed_shapes":len(registry),"real_sessions":len(corpus.sessions),
                      "train_sessions":len(corpus.train),"heldout_sessions":len(corpus.heldout),
                      "rule_evidence_count":len(source_rule["evidence"]),
                      "refill_evidence_count":len(source_rule["refill_evidence"]),
                      "game_over_evidence_count":len(source_rule["game_over_evidence"])},
            "refill_verified":True,"game_over_verified":True,
            "refill_evidence":[{k:refill[k] for k in common+("before_remaining","after_masks")}],
            "game_over_evidence":[{k:gameover[k] for k in common+("board","remaining_masks")}]}
    if len(canonical(output))>262144:
        raise ValueError("verified corpus proof cannot fit the relay's signed manifest bound")
    return output
