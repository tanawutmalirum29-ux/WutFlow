"""Offline regression tests. All fixture data is explicitly synthetic and non-promotable."""
import copy
import random
import tempfile
import unittest
from pathlib import Path
from hashlib import sha256

from tools.wb.training.corpus import validate, build_dataset, digest, load_json
from tools.wb.training.engine import training, evaluated
from tools.wb.training.simulator import (apply, matrix_apply, ROWS, COLS, FULL, Policy,
                                        parse_shape, anchors, to_hex, DEFAULT_WEIGHTS)
from tools.wb.training.__main__ import model_weights, distribution_report
from tools.wb.training.curation import curate
from tools.wb.training.corpus import canonical
import json
import base64


SOURCE="synthetic_test"
def proof(label):return sha256(("SYNTHETIC_TEST_ONLY:"+label).encode()).hexdigest()


def fixture():
    masks=["1","11/11","111/001"]
    shapes=[{"id":"fixture-"+str(i),"status":"confirmed","mask":m,"source":SOURCE,
             "evidence_sha256":proof("shape"+str(i))} for i,m in enumerate(masks)]
    tests=[0,ROWS[0]^1,COLS[0]^1,(ROWS[0]|COLS[0])^1]
    evidence=[]
    for i,before in enumerate(tests):
        a,r,c=apply(before,"1",0,0)
        evidence.append({"source":SOURCE,"review_status":"verified","session_id":"s"+str(i%3),
                         "before":to_hex(before),"after":to_hex(a),"mask":"1","x":0,"y":0,
                         "row_mask":sum(1<<v for v in r),"col_mask":sum(1<<v for v in c),
                         "evidence_sha256":proof("rule"+str(i))})
    # Checkerboard has no 2x2 placement and no full rows/columns.
    board=sum(1<<(8*y+x) for y in range(8) for x in range(8) if (x+y)%2==0)
    rule={"status":"verified","clear":"simultaneous_full_lines","width":8,"height":8,"tray_size":3,
          "refill_status":"verified","refill":"after_three_placements",
          "game_over":"no_legal_move","game_over_status":"verified","evidence":evidence,
          "refill_evidence":[{"source":SOURCE,"review_status":"verified","session_id":"s0",
                             "before_remaining":[],"after_masks":masks,"evidence_sha256":proof("refill")}],
          "game_over_evidence":[{"source":SOURCE,"review_status":"verified","session_id":"s1",
                                "board":to_hex(board),"remaining_masks":["11/11"],"evidence_sha256":proof("gameover")}]}
    sessions=[{"source":SOURCE,"session_id":"s"+str(i),"initial_board":to_hex(0),
               "batches":[{"source":SOURCE,"review_status":"verified","sequence":j,
                           "masks":masks,"evidence_sha256":proof(f"batch{i}-{j}")} for j in range(2)]}
              for i in range(3)]
    return {"schema_version":1,"source":SOURCE,"profile_id":"fixture_only","shapes":shapes,
            "rule_profile":rule,"sessions":sessions}


class CoreTests(unittest.TestCase):
    def test_reference_randomized(self):
        rng=random.Random(1001);count=0
        for _ in range(1000):
            mask=rng.choice(["1","111/001","11/11","1/1"])
            board=rng.getrandbits(64)
            x,y,_=rng.choice(anchors(mask))
            try:
                actual=apply(board,mask,x,y)
            except ValueError:
                with self.assertRaises(ValueError):matrix_apply(board,mask,x,y)
            else:
                count+=1
                self.assertEqual(actual,matrix_apply(board,mask,x,y))
        self.assertGreater(count,200)

    def test_simultaneous(self):
        before=(ROWS[0]|COLS[0])^1
        a,r,c=apply(before,"1",0,0)
        self.assertEqual((a,r,c),(0,(0,),(0,)))
        self.assertEqual(before.bit_count()+1,15)

    def test_legal_and_mask_validation(self):
        for mask in ("0","010","10/01","100/000/001","1/00","1/000","1/1/"):
            with self.assertRaises(ValueError):parse_shape(mask)
        self.assertNotEqual(parse_shape("11/01").mask,parse_shape("10/11").mask)
        for mask, expected in (("01/10",(1<<1)|(1<<8)),("100/010/001",(1<<0)|(1<<9)|(1<<18)),("001/010/100",(1<<2)|(1<<9)|(1<<16))):
            self.assertEqual(apply(0,mask,0,0)[0],expected)
            self.assertEqual(len(parse_shape(mask).cells),expected.bit_count())
        for x,y in ((-1,0),(8,0),(0,8)):
            with self.assertRaises(ValueError):apply(0,"1",x,y)
        with self.assertRaises(ValueError):apply(1,"1",0,0)

    def test_features_kotlin_parity_vectors(self):
        p=Policy(["1","11/11","111/001"])
        self.assertEqual(p.features(0),(64,1000,64,36,0,1,0))
        self.assertEqual(p.value(0),3417)
        board=int("aa55aa55aa55547f",16)
        self.assertEqual(p.features(board),(30,193,3,0,20,24,302))
        self.assertEqual(p.value(board),-165)

    def test_plan_legal_and_complete(self):
        p=Policy(["1","11/11","111/001"],beam=3)
        b=0
        masks=["11/11","111/001","1"]
        after,actions,left=p.plan(b,masks)
        self.assertFalse(left)
        self.assertEqual(len(actions),3)
        seen=set()
        for slot,x,y,r,c in actions:
            self.assertNotIn(slot,seen);seen.add(slot)
            b,rows,cols=apply(b,masks[slot],x,y)
            self.assertEqual((len(rows),len(cols)),(r,c))
        self.assertEqual(after,b)
        with self.assertRaises(ValueError):p.plan(0,["1/1"])
        self.assertEqual(p.plan(FULL,["1"])[2],(0,))

    def test_fixture_gate_separation_and_split(self):
        raw=fixture()
        with self.assertRaisesRegex(ValueError,"source"):validate(raw)
        c=validate(raw,fixture=True)
        self.assertTrue(c.ready,c.blockers)
        self.assertTrue(c.fixture)
        train={s[0] for s in c.train};held={s[0] for s in c.heldout}
        self.assertFalse(train&held);self.assertEqual(len(train|held),3)
        raw["rule_profile"]["evidence"].pop()
        c=validate(raw,fixture=True)
        self.assertFalse(c.ready)
        self.assertTrue(any("simultaneous" in b for b in c.blockers))

    def test_bad_rule_and_duplicate_batches_rejected(self):
        raw=fixture();raw["rule_profile"]["evidence"][0]["after"]="ffffffffffffffff"
        with self.assertRaisesRegex(ValueError,"mismatch"):validate(raw,fixture=True)
        raw=fixture()
        raw["sessions"][1]["batches"][0]["evidence_sha256"]=raw["sessions"][0]["batches"][0]["evidence_sha256"]
        with self.assertRaisesRegex(ValueError,"duplicate batch"):validate(raw,fixture=True)
        raw=fixture();raw["rule_profile"]["evidence"][0]["review_status"]="candidate"
        with self.assertRaisesRegex(ValueError,"unverified"):validate(raw,fixture=True)

    def test_production_needs_shape_bytes_and_confirmation(self):
        raw=fixture();raw["source"]="cloud_confirmed_registry"
        for r in raw["shapes"]:r["source"]="real"
        with self.assertRaisesRegex(ValueError,"bytes missing"):validate(raw)
        with self.assertRaisesRegex(ValueError,"incomplete"):
            build_dataset({"schema":1,"next":"abc","items":[]},{"schema":1},"fixture_only")

    def test_distribution_and_benchmark(self):
        c=validate(fixture(),fixture=True)
        d=distribution_report(c)
        self.assertGreater(d["train_batches"],0)
        self.assertEqual(d["conditional_model_status"],"not_enabled_without_field_corroboration")
        report=evaluated(c,DEFAULT_WEIGHTS,DEFAULT_WEIGHTS,1,7,"replay",1,1)
        self.assertEqual(report["source"],"synthetic_test")
        self.assertEqual(report["simulated_episodes"],2)
        self.assertEqual(report["ties"],1)
        self.assertEqual(report["paired_mean_placements_delta"],0)
        self.assertIsNone(report["conditional_seed_95_normal_interval"])

    def test_curator_no_automatic_promotion(self):
        capture=proof("real-looking-test-capture")
        # Explicit synthetic 1x1 PNG only; not a live reviewed screenshot.
        png="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+l2q0AAAAASUVORK5CYII="
        event_sha=sha256(base64.b64decode(png)).hexdigest()
        payload={"schema":1,"source":"real","game_id":"wb","profile_id":"fixture_only",
                 "session_id":"session","review_status":"needs_validation","provenance":"observed_full_tray",
                 "capture_sha256":capture,"capture_evidence_sha256":event_sha,"sequence":0,"stamp_ms":1,"board":"0000000000000000",
                 "continuity":True,"masks":["1","11/11","1"]}
        raw_text=canonical(payload).decode()
        ident=sha256(raw_text.encode()).hexdigest()
        raw={"schema":1,"next":None,"items":[{"id":ident,"kind":"batch","profile":"fixture_only",
              "review_status":"candidate","verified":False,"payload":payload,"payload_text":raw_text}]}
        decisions={"schema":1,"profile_id":"fixture_only","decisions":[]}
        empty=curate(raw,decisions,"fixture_only")
        self.assertEqual(empty["sessions"],[])
        self.assertEqual(empty["unreviewed_observations"],1)
        decisions["decisions"]=[{"id":ident,"decision":"verified","attestation":"actual_visible_evidence_reviewed",
                                "reviewer":"synthetic_test_fixture_not_real","capture_sha256":[capture],"evidence_sha256":[event_sha]}]
        with self.assertRaisesRegex(ValueError,"PNG bytes missing"):curate(raw,decisions,"fixture_only")
        decisions["evidence_png"]={event_sha:png}
        reviewed=curate(raw,decisions,"fixture_only")
        self.assertEqual(len(reviewed["sessions"]),1)
        self.assertNotEqual(reviewed["rule_profile"]["status"],"verified")
        raw["items"][0]["payload_text"]+=" "
        with self.assertRaisesRegex(ValueError,"hash mismatch"):curate(raw,decisions,"fixture_only")


class FilesystemTests(unittest.TestCase):
    def test_training_resume_and_model_hashes(self):
        c=validate(fixture(),fixture=True)
        with tempfile.TemporaryDirectory() as root:
            out=Path(root)/"trial"
            result=training(c,out,1,11,"replay",1,1,1,1,False,1,1)
            self.assertEqual(result["simulated_episodes"],2)
            self.assertEqual(result["model"]["status"],"synthetic_test")
            self.assertTrue(result["model"]["not_installable"])
            manifest=load_json(out/"manifest.json")
            for path,claimed in manifest["artifact_sha256"].items():
                self.assertEqual(sha256((out/path).read_bytes()).hexdigest(),claimed)
            self.assertEqual(model_weights(out/"model.json",c),
                             tuple(load_json(out/"checkpoint.json")["champion"]))
            result=training(c,out,2,11,"replay",1,1,1,1,True,1,1)
            full=Path(root)/"full"
            training(c,full,2,11,"replay",1,1,1,1,False,1,1)
            self.assertEqual(model_weights(out/"model.json",c),model_weights(full/"model.json",c))
            with self.assertRaises(ValueError):training(c,out,3,12,"replay",1,1,1,1,True,1,1)
            (out/"weights.json").write_text("{}")
            with self.assertRaises(ValueError):model_weights(out/"model.json",c)


if __name__=="__main__":
    unittest.main()
