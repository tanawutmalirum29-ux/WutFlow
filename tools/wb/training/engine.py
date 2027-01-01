"""Deterministic, resumable CPU training. Simulated survival, not game score."""
from collections import Counter
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import json
import math
import os
import random
import signal
import tempfile
import time
from concurrent.futures import ProcessPoolExecutor
from functools import lru_cache

from .corpus import canonical, digest, load_json
from .simulator import Policy, DEFAULT_WEIGHTS, FEATURES, validate_weights, to_hex, from_hex
from .fair import FairSpec, choose_batch

MAX_GAMES = 10_000_000
MAX_BATCHES = 1000
MAX_HARD = 100
STOP = False


def atomic_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True,exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix=".wb-",dir=str(path.parent))
    try:
        with os.fdopen(fd,"wb") as f:
            f.write(canonical(value))
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp,path)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)


def seed_for(seed, name, index):
    return int.from_bytes(sha256(f"WB_V1:{seed}:{name}:{index}".encode()).digest()[:8],"big")


def sample(sessions, mode, seed, max_batches, masks, fair_proposals=32, fair_node_budget=100000):
    rng = random.Random(seed)
    if mode == "explore":
        # User-confirmed shape-only hypothetical environment; cannot emit a model artifact.
        return 0, tuple(tuple(rng.choices(masks,k=3)) for _ in range(max_batches)), "shape_only_uniform_hypothesis"
    if mode=="solvable-conditioned":
        session=rng.choice(sessions) if sessions else ("shape_only_owner_spec",0,())
        observed=tuple(b for s in sessions for b in s[2])
        return FairSpec(session[1],observed,tuple(masks),seed,max_batches,session[0],fair_proposals,fair_node_budget)
    if not sessions:
        raise ValueError("no verified sessions for requested split")
    session = rng.choice(sessions)
    if mode == "replay":
        return session[1], session[2][:max_batches], session[0]
    all_batches = tuple(b for s in sessions for b in s[2])
    if mode == "observed":
        return session[1], tuple(rng.choice(all_batches) for _ in range(max_batches)), session[0]
    if mode == "statistical":
        counts = Counter(m for b in all_batches for m in b)
        keys = tuple(sorted(counts))
        return session[1], tuple(tuple(rng.choices(keys,weights=[counts[m] for m in keys],k=3))
                                 for _ in range(max_batches)), session[0]
    raise ValueError("unsupported environment; conditional distribution requires corroborated evidence")


@dataclass(frozen=True)
class Episode:
    placed: int
    complete_batches: int
    rows: int
    cols: int
    attempts: int
    survived: bool
    end_reason: str
    elapsed_ms: float
    hard: object = None
    fair_attempted: int = 0
    fair_impossible: int = 0
    fair_unknown: int = 0

    @property
    def survival_value(self):
        return self.placed, self.rows+self.cols


def simulate(policy, spec):
    fair=isinstance(spec,FairSpec)
    if fair:
        board,source=spec.board,spec.source_session
        batches=range(spec.max_batches)
    else:board,batches,source=spec
    start = time.monotonic()
    n=complete=rows=cols=attempts=0
    recent=[]
    hard=None
    attempted=impossible=unknown=0
    for seq,batch in enumerate(batches):
        if fair:
            proposal=choose_batch(board,spec,seq)
            attempted+=proposal.attempted;impossible+=proposal.impossible;unknown+=proposal.unknown
            if proposal.batch is None:
                return Episode(n,complete,rows,cols,attempts,True,"solvable_proposal_budget_exhausted_censored",
                               (time.monotonic()-start)*1000,None,attempted,impossible,unknown)
            batch=proposal.batch
        before=board
        board,actions,remaining=policy.plan(board,batch)
        attempts+=1
        n+=len(actions)
        rows+=sum(a[3] for a in actions);cols+=sum(a[4] for a in actions)
        recent.append({"board":to_hex(before),"masks":list(batch),"actions":[list(a) for a in actions],
                       "result":to_hex(board),"remaining":[batch[i] for i in remaining]})
        recent=recent[-5:]
        if remaining:
            hard={"source_session":source,"sequence":seq,"board":to_hex(before),"masks":list(batch),
                  "remaining":[batch[i] for i in remaining],"placements":n,"trace":recent.copy(),
                  "classification":"proven_solvable_batch_bounded_policy_failed" if fair else "bounded_search_dead_end_not_proof_unavoidable"}
            return Episode(n,complete,rows,cols,attempts,False,"bounded_policy_failed_proven_solvable" if fair else "no_move_after_selected_plan",
                           (time.monotonic()-start)*1000,hard,attempted,impossible,unknown)
        complete+=1
    return Episode(n,complete,rows,cols,attempts,True,"replay_or_budget_exhausted",
                   (time.monotonic()-start)*1000,hard,attempted,impossible,unknown)


def summarize(hist, count, total, batches, tries, rows, cols, completed, seconds, reasons):
    def percentile(q):
        want=max(1,math.ceil(q*count)); seen=0
        for value,num in sorted((int(k),v) for k,v in hist.items()):
            seen+=num
            if seen>=want:
                return value
        return None
    return {"episodes":count,"mean_placements":total/count if count else None,
            "median_placements":percentile(.5),"p10_placements":percentile(.1),
            "completed_batch_rate":batches/tries if tries else None,
            "mean_rows_cleared":rows/count if count else None,"mean_columns_cleared":cols/count if count else None,
            "nonterminal_at_replay_or_budget_end":completed,
            "mean_cpu_wall_ms":seconds/count if count else None,
            "end_reasons":dict(reasons)}


class Stats:
    def __init__(self):
        self.hist=Counter()
        self.reasons=Counter()
        self.count=self.total=self.batches=self.tries=self.rows=self.cols=self.completed=0
        self.elapsed=0.0
        self.fair_attempted=self.fair_impossible=self.fair_unknown=0

    def update(self,result):
        self.hist[result.placed]+=1;self.reasons[result.end_reason]+=1
        self.count+=1;self.total+=result.placed;self.batches+=result.complete_batches;self.tries+=result.attempts
        self.rows+=result.rows;self.cols+=result.cols;self.completed+=result.survived
        self.elapsed+=result.elapsed_ms
        self.fair_attempted+=result.fair_attempted;self.fair_impossible+=result.fair_impossible;self.fair_unknown+=result.fair_unknown

    def summary(self):
        result=summarize(self.hist,self.count,self.total,self.batches,self.tries,self.rows,self.cols,self.completed,self.elapsed,self.reasons)
        if self.fair_attempted:result.update({"conditioned_proposals_attempted":self.fair_attempted,
            "conditioned_proposals_proven_impossible":self.fair_impossible,"conditioned_proposals_unknown":self.fair_unknown})
        return result


@lru_cache(maxsize=2)
def _worker_policy(masks, weights, beam):
    return Policy(masks,weights,beam)


def _worker_pair(job):
    masks, champion, challenger, beam, spec=job
    return simulate(_worker_policy(masks,champion,beam),spec),simulate(_worker_policy(masks,challenger,beam),spec)


def evaluated(corpus, candidate, champion, games, seed, mode, max_batches, beam, workers=1,fair_proposals=32,fair_node_budget=100000):
    """Held-out matched simulations. No claim the seeds are independent real sessions."""
    if not corpus.ready:
        raise ValueError("dataset gate not ready: "+ "; ".join(corpus.blockers))
    if not 1 <= games <= MAX_GAMES or not 1<=workers<=32:
        raise ValueError("evaluation games must be 1..10m pairs")
    a,b = Policy(corpus.masks,champion,beam),Policy(corpus.masks,candidate,beam)
    left,right=Stats(),Stats()
    wins=ties=loss=0
    censored_pairs=0
    delta_sum=0
    delta2=0
    ses=Counter()
    # Cluster at source session: repeated seed pairs on same replay do not count as new real evidence.
    cluster={}
    pool=ProcessPoolExecutor(max_workers=workers) if workers>1 else None
    try:
      for chunk in range(0,games,max(1,workers*2)):
       if STOP:raise ValueError("evaluation paused; resume training to finish held-out evaluation")
       specs=[sample(corpus.heldout,mode,seed_for(seed,"heldout",i),max_batches,corpus.masks,fair_proposals,fair_node_budget)
              for i in range(chunk,min(games,chunk+max(1,workers*2)))]
       pairs=(pool.map(_worker_pair,[(corpus.masks,a.weights,b.weights,beam,spec) for spec in specs]) if pool
              else ((simulate(a,spec),simulate(b,spec)) for spec in specs))
       for spec,(prior,new) in zip(specs,pairs):
        left.update(prior);right.update(new)
        source=spec.source_session if isinstance(spec,FairSpec) else spec[2]
        ses[source]+=1
        if mode=="solvable-conditioned" and any(r.end_reason=="solvable_proposal_budget_exhausted_censored" for r in (prior,new)):
            censored_pairs+=1
            continue
        d=new.placed-prior.placed;delta_sum+=d;delta2+=d*d
        cs=cluster.setdefault(source,[0,0])
        cs[0]+=d;cs[1]+=1
        if new.survival_value>prior.survival_value:wins+=1
        elif new.survival_value==prior.survival_value:ties+=1
        else:loss+=1
    finally:
        if pool:pool.shutdown()
    compared=games-censored_pairs
    mean=delta_sum/compared if compared else None
    var=(delta2-delta_sum*delta_sum/compared)/(compared-1) if compared>1 else 0
    # Report descriptive conditional seed uncertainty; never mistake for real-game CI.
    se=math.sqrt(max(0,var)/compared) if compared>1 else None
    group_means=[total/count for total,count in cluster.values()]
    group_avg=sum(group_means)/len(group_means) if group_means else None
    group_se=math.sqrt(sum((x-group_avg)**2 for x in group_means)/(len(group_means)-1)/len(group_means)) if len(group_means)>1 else None
    return {"schema":1,"source":"synthetic_test" if corpus.fixture else "simulation_heldout",
            "dataset_sha256":corpus.dataset_sha256,"registry_sha256":corpus.registry_sha256,"rule_sha256":corpus.rule_sha256,
            "mode":mode,"seed":seed,"pairs":games,"simulated_episodes":2*games,
            "distribution_basis":"owner_specification_solvable_conditioned_hypothesis" if mode=="solvable-conditioned" else mode,
            "matching":"common proposal seeds; accepted batches depend on each policy board" if mode=="solvable-conditioned" else "identical board and batch sequences",
            "fair_proposals":fair_proposals if mode=="solvable-conditioned" else None,"fair_node_budget":fair_node_budget if mode=="solvable-conditioned" else None,
            "source_session_count":len(ses),"source_session_pairs":dict(ses),"cpu_workers":workers,"beam":beam,"max_batches":max_batches,
            "champion_weights":dict(zip(FEATURES,a.weights)),"candidate_weights":dict(zip(FEATURES,b.weights)),
            "champion":left.summary(),"candidate":right.summary(),"wins":wins,"ties":ties,"losses":loss,
            "comparable_pairs":compared,"proposal_censored_pairs":censored_pairs,
            "paired_mean_placements_delta":mean,
            "conditional_seed_95_normal_interval":[mean-1.96*se,mean+1.96*se] if se is not None and mode!="replay" else None,
            "source_session_mean_delta":group_avg,
            "source_session_95_normal_interval":[group_avg-1.96*group_se,group_avg+1.96*group_se] if group_se is not None else None,
            "limitations":["Repeated seed pairs share observed source sessions; uncertainty describes simulations, not live-game performance.",
                           "Replay and budget exhaustion censor survival length; no claim of infinite survival.",
                           "Python beam policy differs from Android solver; device-side matched evaluation required.",
                           "No automatic production promotion.",
                           "Solvable-conditioned uses owner hypothesis, not verified game RNG; proposal exhaustion censored and accepted batches may differ on policy-specific boards." if mode=="solvable-conditioned" else "Distribution mode does not establish the game RNG."],"release_status":"candidate"}


def perturb(weights, seed, generation):
    rng=random.Random(seed_for(seed,"mutation",generation))
    result=list(weights)
    # integer mutations; keep same feature definitions. Scale step with magnitude.
    for i in rng.sample(range(len(weights)),rng.randint(1,3)):
        step=max(1,abs(result[i])//6)
        result[i]=max(-10000,min(10000,result[i]+rng.choice((-1,1))*step))
    return result


def remember_hard(items, result, seen):
    if result.hard is None:
        return
    data=result.hard
    k=digest({"board":data["board"],"masks":data["masks"]})
    if k in seen:
        return
    seen.add(k)
    # deterministic bounded reservoir tuned toward early dead ends; keep actual evidence
    # separate from these generated records.
    items.append({"hard_case_id":k,"source":"simulation",**data})
    items.sort(key=lambda x:(x["placements"],x["hard_case_id"]))
    if len(items)>MAX_HARD:
        old=items.pop()
        seen.remove(old["hard_case_id"])


def request_stop(*_):
    global STOP
    STOP=True


def training(corpus,out,games,seed,mode,max_batches,beam,checkpoint_every,round_pairs,resume,model_version,eval_games,workers=1,fair_proposals=32,fair_node_budget=100000):
    if not corpus.ready:
        raise ValueError("dataset gate not ready: "+ "; ".join(corpus.blockers))
    if not 1<=games<=MAX_GAMES or not 1<=checkpoint_every<=MAX_GAMES or not 1<=round_pairs<=MAX_GAMES or \
       not 1<=max_batches<=MAX_BATCHES or not 1<=eval_games<=MAX_GAMES or model_version<1 or not 1<=workers<=32:
        raise ValueError("invalid training constraints")
    if mode not in ("replay","observed","statistical","solvable-conditioned"):
        raise ValueError("unknown/unsupported training environment")
    out=Path(out)
    config={"schema":1,"dataset_sha256":corpus.dataset_sha256,"registry_sha256":corpus.registry_sha256,
            "rule_sha256":corpus.rule_sha256,"profile_id":corpus.profile,"fixture_only":corpus.fixture,
            "seed":seed,"mode":mode,"max_batches":max_batches,"beam":beam,"round_pairs":round_pairs,
            "model_version":model_version,"eval_games":eval_games}
    if mode=="solvable-conditioned":
        if not 1<=fair_proposals<=1024 or not 1<=fair_node_budget<=10_000_000:
            raise ValueError("invalid solvable-conditioned budgets")
        config.update({"fair_proposals":fair_proposals,"fair_node_budget":fair_node_budget,"distribution_basis":"owner_specification_hypothesis"})
    path=out/"checkpoint.json"
    if resume:
        state=load_json(path)
        checksum=state.pop("state_sha256",None)
        if checksum!=digest(state) or state.get("config")!=config:
            raise ValueError("checkpoint corruption or immutable configuration mismatch")
        if games<state["next_pair"]:
            raise ValueError("cannot reduce target below completed pairs")
        validate_weights(state["champion"]);validate_weights(state["challenger"])
    else:
        if path.exists() or (out.exists() and any(out.iterdir())):
            raise ValueError("output directory is not empty; use --resume")
        state={"config":config,"next_pair":0,"generation":0,"champion":list(DEFAULT_WEIGHTS),
               "challenger":perturb(DEFAULT_WEIGHTS,seed,0),"round_count":0,"delta_placements":0,
               "delta_lines":0,"accepted":0,"rejected":0,"hard_cases":[],"training_target_pairs":games}
    state["training_target_pairs"]=games
    if mode=="solvable-conditioned":state.setdefault("proposal_censored_pairs",0)
    hard=state["hard_cases"]; seen={h["hard_case_id"] for h in hard}
    champion=Policy(corpus.masks,state["champion"],beam);challenger=Policy(corpus.masks,state["challenger"],beam)
    def save():
        atomic_json(path,{**state,"state_sha256":digest(state)})
    save()
    pool=ProcessPoolExecutor(max_workers=workers) if workers>1 else None
    try:
      while state["next_pair"]<games and not STOP and not (out/"STOP").exists():
        start=state["next_pair"]
        count=min(games-start,round_pairs-state["round_count"],checkpoint_every-start%checkpoint_every,workers*2)
        specs=[sample(corpus.train,mode,seed_for(seed,"train",i),max_batches,corpus.masks,fair_proposals,fair_node_budget)
               for i in range(start,start+count)]
        pairs=(pool.map(_worker_pair,[(corpus.masks,champion.weights,challenger.weights,beam,spec) for spec in specs]) if pool
               else ((simulate(champion,spec),simulate(challenger,spec)) for spec in specs))
        for a,b in pairs:
          remember_hard(hard,a,seen);remember_hard(hard,b,seen)
          if mode=="solvable-conditioned" and any(r.end_reason=="solvable_proposal_budget_exhausted_censored" for r in (a,b)):
            state["proposal_censored_pairs"]+=1
          else:
            state["delta_placements"]+=b.placed-a.placed
            state["delta_lines"]+=(b.rows+b.cols)-(a.rows+a.cols)
          state["round_count"]+=1
          state["next_pair"]+=1
        # Commit a full mutation round only; incomplete round stays for deterministic resume.
        if state["round_count"]>=round_pairs:
            if (state["delta_placements"],state["delta_lines"])>(0,0):
                state["champion"]=list(challenger.weights);state["accepted"]+=1
            else:
                state["rejected"]+=1
            state["generation"]+=1
            state["challenger"]=perturb(state["champion"],seed,state["generation"])
            state["round_count"]=state["delta_placements"]=state["delta_lines"]=0
            champion=Policy(corpus.masks,state["champion"],beam)
            challenger=Policy(corpus.masks,state["challenger"],beam)
        if state["next_pair"]%checkpoint_every==0:
            save()
    finally:
        if pool:pool.shutdown()
    save()
    atomic_json(out/"hard-cases.json",{"schema":1,"source":"synthetic_test" if corpus.fixture else "simulation",
                                      "dataset_sha256":corpus.dataset_sha256,"cases":hard})
    if state["next_pair"]<games or STOP or (out/"STOP").exists():
        return {"status":"paused","completed_pairs":state["next_pair"],"simulated_episodes":2*state["next_pair"]}
    # Candidate metadata stays candidate, even when held-out results improve.
    # Keep complete-round selection only so resumed and uninterrupted runs agree.
    report=evaluated(corpus,state["champion"],DEFAULT_WEIGHTS,eval_games,
                     seed_for(seed,"benchmark",0),mode,max_batches,beam,workers,fair_proposals,fair_node_budget)
    atomic_json(out/"benchmark.json",report)
    weights={"schema":1,"model_type":"linear_board_features_v1","weights":dict(zip(FEATURES,state["champion"]))}
    weight_bytes=canonical(weights)
    model={"schema":1,"kind":"wb_weights","model_id":digest(config)[:16]+"-"+str(state["next_pair"]),
           "model_type":"linear_board_features_v1","status":"synthetic_test" if corpus.fixture else "candidate",
           "profile_id":corpus.profile,"model_version":model_version,"runtime_min":1,"runtime_max":1,
           "registry_sha256":corpus.registry_sha256,"rule_sha256":corpus.rule_sha256,
           "dataset_sha256":corpus.dataset_sha256,"weights_sha256":sha256(weight_bytes).hexdigest(),
           "weights_bytes":len(weight_bytes),"benchmark_sha256":digest(report),
           "feature_order":list(FEATURES),"config":config,"training_completed_pairs":state["next_pair"],
           "training_simulated_episodes":2*state["next_pair"],
           "approval_required":True,"not_installable":True}
    atomic_json(out/"weights.json",weights)
    atomic_json(out/"model.json",model)
    atomic_json(out/"manifest.json",{"schema":1,"source":"synthetic_test" if corpus.fixture else "simulation",
                                    "dataset":corpus.report(),"training":model,
                                    "artifact_sha256":{name:sha256((out/name).read_bytes()).hexdigest()
                                                       for name in ("weights.json","model.json","checkpoint.json","hard-cases.json","benchmark.json")}})
    return {"status":"complete","completed_pairs":state["next_pair"],"simulated_episodes":2*state["next_pair"],
            "accepted_mutations":state["accepted"],"rejected_mutations":state["rejected"],"proposal_censored_pairs":state.get("proposal_censored_pairs",0),"model":model}
