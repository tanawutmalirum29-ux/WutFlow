"""Owner-specified solvable-batch hypothesis.

Exact finite placement search; no unseen orientation is invented. Budget
exhaustion is UNKNOWN, never interpreted as an impossible set. All generated
puzzles and rollouts remain simulation, not evidence of the actual game RNG.
"""
from dataclasses import dataclass
from collections import Counter
from hashlib import sha256
import random

from .simulator import FULL, ROWS, COLS, apply_bits, legal_moves, parse_shape, to_hex

PROVEN="proven_solvable"
IMPOSSIBLE="proven_impossible"
UNKNOWN="budget_exhausted_unknown"


@dataclass(frozen=True)
class First:
    mask:str
    x:int
    y:int
    multiplicity:int
    status:str


@dataclass(frozen=True)
class Feasibility:
    status:str
    witness:tuple
    nodes:int
    first_actions:tuple=()
    counted:bool=False

    @property
    def viable_first_lower_bound(self):
        return sum(f.status==PROVEN for f in self.first_actions)

    @property
    def unknown_first_actions(self):
        return sum(f.status==UNKNOWN for f in self.first_actions)

    @property
    def viable_unique_anchors_lower_bound(self):
        return len({(f.x,f.y) for f in self.first_actions if f.status==PROVEN})

    @property
    def viable_slot_actions_lower_bound(self):
        return sum(f.multiplicity for f in self.first_actions if f.status==PROVEN)

    @property
    def complete_first_count(self):
        return self.counted and self.unknown_first_actions==0


class ExactSearch:
    """Memoize only definitive states. Work unit is one explored legal edge."""
    def __init__(self,budget):
        if type(budget)is not int or not 1<=budget<=10_000_000:
            raise ValueError("exact feasibility node budget must be 1..10m")
        self.budget=budget
        self.nodes=0
        self.memo={}

    def spend(self):
        if self.nodes>=self.budget:return False
        self.nodes+=1
        return True

    def recurse(self,board,masks):
        masks=tuple(sorted(masks))
        if not masks:return PROVEN,()
        key=board,masks
        prior=self.memo.get(key)
        if prior is not None:return prior
        unknown=False
        for mask in sorted(set(masks)):
            rest=list(masks);rest.remove(mask)
            for x,y,bits in legal_moves(board,mask):
                if not self.spend():
                    return UNKNOWN,()
                after,*_=apply_bits(board,bits)
                result,path=self.recurse(after,rest)
                if result==PROVEN:
                    answer=(PROVEN,((mask,x,y),)+path)
                    self.memo[key]=answer
                    return answer
                if result==UNKNOWN:unknown=True
        if unknown:return UNKNOWN,()
        answer=(IMPOSSIBLE,())
        self.memo[key]=answer
        return answer

    def count_first(self,board,masks):
        counts=Counter(masks);first=[];witness=()
        for mask in sorted(counts):
            rest=list(masks);rest.remove(mask)
            for x,y,bits in legal_moves(board,mask):
                if self.spend():
                    after,*_=apply_bits(board,bits)
                    result,path=self.recurse(after,rest)
                    if result==PROVEN and not witness:
                        witness=((mask,x,y),)+path
                else:
                    result=UNKNOWN
                first.append(First(mask,x,y,counts[mask],result))
        if witness:outcome=PROVEN
        elif any(f.status==UNKNOWN for f in first):outcome=UNKNOWN
        else:outcome=IMPOSSIBLE
        return Feasibility(outcome,witness,self.nodes,tuple(first),True)


def feasibility(board,masks,node_budget=100000,count_first=False):
    if type(board)is not int or not 0<=board<=FULL or any(board&m==m for m in ROWS+COLS):
        raise ValueError("feasibility requires a post-clear stable board")
    if not isinstance(masks,(tuple,list)) or not 1<=len(masks)<=3:
        raise ValueError("feasibility needs one to three exact masks")
    for m in masks:parse_shape(m)
    search=ExactSearch(node_budget)
    if count_first:return search.count_first(board,tuple(masks))
    result,path=search.recurse(board,tuple(masks))
    return Feasibility(result,path,search.nodes)


def report_feasibility(result):
    return {"status":result.status,"nodes":result.nodes,
            "complete_first_count":result.complete_first_count,
            "viable_first_positions":result.viable_first_lower_bound if result.complete_first_count else None,
            "viable_first_positions_lower_bound":result.viable_first_lower_bound,
            "viable_slot_actions_lower_bound":result.viable_slot_actions_lower_bound,
            "viable_unique_anchors":result.viable_unique_anchors_lower_bound if result.complete_first_count else None,
            "viable_unique_anchors_lower_bound":result.viable_unique_anchors_lower_bound,
            "unknown_first_actions":result.unknown_first_actions,
            "first_actions":[{"mask":f.mask,"x":f.x,"y":f.y,"slot_multiplicity":f.multiplicity,"status":f.status}
                             for f in result.first_actions],
            "witness":[{"mask":m,"x":x,"y":y} for m,x,y in result.witness]}


@dataclass(frozen=True)
class FairSpec:
    board:int
    observed_batches:tuple
    confirmed_masks:tuple
    seed:int
    max_batches:int
    source_session:str
    proposal_limit:int=32
    node_budget:int=100000


@dataclass(frozen=True)
class Proposal:
    batch:tuple|None
    proof:Feasibility|None
    attempted:int
    impossible:int
    unknown:int
    duplicate:int


def step_rng(seed,step):
    return random.Random(int.from_bytes(sha256(f"WB_SOLVABLE_V1:{seed}:{step}".encode()).digest()[:8],"big"))


def choose_batch(board,spec,step):
    """Same candidate stream per seed/step; board-dependent acceptance.
    Observed tuples are preferred, then sampled combinations of confirmed masks.
    A proven-solvable proposal is the only eligible emitted batch.
    """
    if not 1<=spec.proposal_limit<=1024 or not 1<=spec.node_budget<=10_000_000:
        raise ValueError("invalid solvable-conditioned proposal/search budget")
    if not spec.confirmed_masks:raise ValueError("nonempty confirmed registry required")
    known=set(spec.confirmed_masks)
    if any(len(b)!=3 or any(m not in known for m in b) for b in spec.observed_batches):
        raise ValueError("observed batch contains unknown mask")
    rng=step_rng(spec.seed,step)
    seen=set();attempted=impossible=unknown=duplicate=0
    for i in range(spec.proposal_limit):
        if spec.observed_batches and i<max(1,spec.proposal_limit//2):
            batch=tuple(rng.choice(spec.observed_batches))
        else:
            batch=tuple(rng.choices(spec.confirmed_masks,k=3))
        # Ordering is material for slot identity in a solver but feasibility is
        # order-independent. Skip equivalent proposal multisets.
        key=tuple(sorted(batch))
        if key in seen:
            duplicate+=1
            continue
        seen.add(key)
        attempted+=1
        result=feasibility(board,batch,spec.node_budget)
        if result.status==PROVEN:
            return Proposal(batch,result,attempted,impossible,unknown,duplicate)
        if result.status==IMPOSSIBLE:impossible+=1
        else:unknown+=1
    return Proposal(None,None,attempted,impossible,unknown,duplicate)


def play_witness(board,witness):
    from .simulator import apply
    for mask,x,y in witness:
        board,_,_=apply(board,mask,x,y)
    return board


def generate_cases(spec,max_cases=100):
    """Generate only counted, demonstrably soluble puzzles with 1..3 viable
    first geometry actions. Construct next boards by an actual legal witness.
    """
    if not 1<=max_cases<=1000:
        raise ValueError("max_cases 1..1000")
    board=spec.board
    cases=[];seen=set();counts=Counter()
    for step in range(spec.max_batches):
        proposal=choose_batch(board,spec,step)
        counts["proposal_impossible"]+=proposal.impossible
        counts["proposal_unknown"]+=proposal.unknown
        counts["proposal_duplicate"]+=proposal.duplicate
        if proposal.batch is None:
            counts["proposal_exhaustions"]+=1
            break
        proof=feasibility(board,proposal.batch,spec.node_budget,count_first=True)
        counts["boards_examined"]+=1
        if not proof.complete_first_count:
            counts["first_count_censored"]+=1
        elif 1<=proof.viable_first_lower_bound<=3:
            case_id=sha256((to_hex(board)+"\0"+";".join(proposal.batch)).encode()).hexdigest()
            if case_id not in seen:
                seen.add(case_id)
                cases.append({"hard_case_id":case_id,"source":"simulation_owner_conditioned",
                              "source_session":spec.source_session,"sequence":step,"board":to_hex(board),
                              "masks":list(proposal.batch),"feasibility":report_feasibility(proof),
                              "classification":"exact_counted_few_viable_first_geometry_actions"})
                if len(cases)>=max_cases:break
        board=play_witness(board,proposal.proof.witness)
    return cases,dict(counts)
