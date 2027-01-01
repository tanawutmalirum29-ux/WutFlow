"""Only synthetic research fixtures: exact first-action feasibility vs bounded beam."""
import unittest
from tools.wb.training.fair import (feasibility, FairSpec, choose_batch, generate_cases, play_witness,
                                    PROVEN, IMPOSSIBLE, UNKNOWN)
from tools.wb.training.simulator import ROWS,COLS,Policy,apply,legal_moves
from tools.wb.training.engine import simulate,sample
from tools.wb.training.corpus import validate
from tools.wb.training.__main__ import audit_condition
from tools.wb.training.test_training import fixture

# Deterministically generated synthetic board and exact masks for regression only.
# No implication this board/shape set was ever observed in the game.
HARD=int("60bfdf5bdc52b8e7",16)
MASKS=("11/11","111/001","1/1/1")


class FairTests(unittest.TestCase):
    def test_exact_one_viable_first_geometry(self):
        r=feasibility(HARD,MASKS,100000,True)
        self.assertEqual(r.status,PROVEN)
        self.assertTrue(r.complete_first_count)
        self.assertEqual(r.viable_first_lower_bound,1)
        self.assertEqual(r.viable_slot_actions_lower_bound,1)
        self.assertEqual(len(r.witness),3)
        board=play_witness(HARD,r.witness)
        self.assertIsInstance(board,int)
        self.assertEqual(r.witness[0],("1/1/1",5,3))

    def test_budget_unknown_not_impossible(self):
        r=feasibility(HARD,MASKS,1,True)
        self.assertGreater(r.unknown_first_actions,0)
        self.assertFalse(r.complete_first_count)
        self.assertNotEqual(r.status,IMPOSSIBLE)
        r=feasibility(HARD,MASKS,1)
        self.assertEqual(r.status,UNKNOWN)
        self.assertEqual(r.nodes,1)

    def test_proven_impossible_only_exhausted_legal_search(self):
        checker=sum(1<<(8*y+x) for y in range(8) for x in range(8) if (x+y)%2==0)
        r=feasibility(checker,("11/11",)*3,100,True)
        self.assertEqual(r.status,IMPOSSIBLE)
        self.assertTrue(r.complete_first_count)
        self.assertEqual(r.viable_first_lower_bound,0)
        spec=FairSpec(checker,(),("11/11",),1,1,"synthetic_fixture",4,100)
        episode=simulate(Policy(["11/11"],beam=1),spec)
        self.assertTrue(episode.survived)
        self.assertEqual(episode.end_reason,"solvable_proposal_budget_exhausted_censored")
        self.assertEqual(episode.fair_impossible,1)

    def test_duplicate_slots_count_geometry_not_invented_positions(self):
        r=feasibility(0,("1","1","1"),10000,True)
        self.assertTrue(r.complete_first_count)
        self.assertEqual(r.viable_first_lower_bound,64)
        self.assertEqual(r.viable_slot_actions_lower_bound,192)

    def test_emit_only_exact_proven_batch_and_hardcase(self):
        spec=FairSpec(HARD,(MASKS,),MASKS,3,1,"synthetic_fixture",2,100000)
        proposal=choose_batch(HARD,spec,0)
        self.assertEqual(proposal.batch,MASKS)
        self.assertEqual(proposal.proof.status,PROVEN)
        self.assertEqual(choose_batch(HARD,spec,0),proposal)
        cases,counts=generate_cases(spec,10)
        self.assertEqual(len(cases),1)
        self.assertEqual(cases[0]["feasibility"]["viable_first_positions"],1)
        self.assertEqual(cases[0]["source"],"simulation_owner_conditioned")
        self.assertEqual(counts["boards_examined"],1)
        with self.assertRaisesRegex(ValueError,"unknown"):
            choose_batch(HARD,FairSpec(HARD,(MASKS,),("1",),3,1,"fixture"),0)

    def test_reviewed_batch_audit_censors_missing_board(self):
        data=fixture();corpus=validate(data,fixture=True)
        result=audit_condition(data,corpus,10000,limit=100)
        self.assertEqual(result["source"],"synthetic_test")
        self.assertEqual(result["verification_status"],"owner_specification_not_verified_rng")
        self.assertEqual(result["counts"]["missing_actual_board_censored"],3)
        self.assertEqual(result["counts"][PROVEN],3)

    def test_conditioned_common_seed_spec_reproducible(self):
        c=validate(fixture(),fixture=True)
        a=sample(c.train,"solvable-conditioned",42,2,c.masks,2,1000)
        b=sample(c.train,"solvable-conditioned",42,2,c.masks,2,1000)
        self.assertEqual(a,b)
        r=simulate(Policy(c.masks,beam=1),a)
        self.assertGreater(r.fair_attempted,0)
        self.assertGreaterEqual(r.placed,3)


if __name__=="__main__":unittest.main()
