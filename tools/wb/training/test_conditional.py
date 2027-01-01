import unittest
from tools.wb.training.conditional import validate, compare

def sample(session,board="0000000000000000",mask="1"):
    # Synthetic test only; no implied real evidence.
    return dict(session=session,board=board,masks=[mask]*3,
                evidence_sha256="a"*64,provenance="verified_automatic_full_board_photo",
                witness=[[0,0,0],[1,2,0],[2,4,0]])

class ConditionalTests(unittest.TestCase):
    def test_duplicates_do_not_leak_and_folds_are_separate(self):
        r=sample("a")
        rows,shapes=validate([r,r,sample("b",mask="11"),sample("c")],["1","11"])
        self.assertEqual(len(rows),3)
        result=compare(rows,shapes)
        self.assertEqual(len(result["folds"]),3)
        self.assertTrue(all(f["train_count"]==2 and f["test_count"]==1 for f in result["folds"]))
        self.assertEqual(result["status"],"research_only_no_promotion")
        self.assertEqual(result["overall"]["uniform"]["top5_recall"],1)

    def test_reject_raw_or_invalid(self):
        r=sample("a")
        for field,value in [("provenance","raw_candidate"),("evidence_sha256","bad"),
                            ("masks",["1",None,"1"]),("witness",[[0,0,0],[0,2,0],[2,4,0]]),
                            ("board","00000000000000ff")]:
            with self.subTest(field=field),self.assertRaises(ValueError):
                validate([{**r,field:value},sample("b")],["1"])

    def test_wrong_slot_collision(self):
        r=sample("a")
        r["witness"]=[[0,0,0],[1,0,0],[2,4,0]]
        with self.assertRaises(ValueError):
            validate([r,sample("b")],["1"])

if __name__=="__main__":unittest.main()
