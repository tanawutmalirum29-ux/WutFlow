# WB offline CPU training / research

## What runs now

Python 3.10+ standard-library-only implementation in tools/wb/training. No API fee, GPU, score reading, or Android root. Simulation uses only supplied exact **oriented** normalized masks, never generates a rotation or new shape. Board bit y*8+x identifies cell (x,y), encoded as 16 lowercase hexadecimal characters. Full rows and columns are computed from one post-placement board and removed as a union; the matrix reference and bitboard are independently checked. Scoring/combos are intentionally not modeled.

The screen collector may collect confirmed shapes before rules are field-verified. Shape-only exploratory simulation uses published owner specification, uniform confirmed masks (a hypothesis), and will **not** train/write a model. Production-candidate training requires actual reviewed transition evidence of normal placement, row-only clear, column-only clear, simultaneous row and column clear, refill after the last piece, game-over UI with no legal move, ordered observed three-piece batches and at least two independent sessions. No amount of synthetic tests can satisfy these gates. If raw recordings are incomplete, capture more actual evidence rather than editing the validation status.

## From cloud to experiment

All download commands are explicit, read-only and scoped by the WB token. Set WB_TOKEN and WB_RELAY_URL in the environment outside shell history. Never paste the token into a repository, manifest, screenshot, command line or model artifact. The relay must be trusted HTTPS and redirects are rejected to avoid leaking the credential. Only cropped confirmed shape evidence, not gameplay screenshots or scores, is downloaded by fetch-registry. Source files remain private.

1. Download all pages, including the PNG crop and matching digest for each confirmed shape, for the actual game's package/profile:

       python -m tools.wb.training fetch-registry --profile GAME_PACKAGE --out registry.json

2. While the player plays normally, the client records score-free candidate transitions and full batches. Download the raw candidate observation export:

       python -m tools.wb.training fetch-observations --profile GAME_PACKAGE --out raw.json

   The cloud envelope stores exact payload_text digest and candidate status, not verified game rules. An actual evidence reviewer can export these decisions (from the WB review center, once connected). A decision must be based on real visible proof, not a simulator's matching result alone. The choices apply only to specific record IDs and exact capture hashes:

       {"schema":1,"profile_id":"GAME_PACKAGE","decisions":[],"reviewed_game_over":[]}

   Each explicitly approved decision has id, decision="verified", attestation="actual_visible_evidence_reviewed", reviewer (nonempty chosen reviewer label), capture_sha256 (batch hash or transition's before and after capture hashes), and evidence_sha256 (the corresponding actual event PNG digests, separate from capture hashes). The decision export must include evidence_png mapping digest to base64 actual cropped PNG receipts for selected records. Curator and corpus validator verify the bytes against raw event references; no event proof can be accepted from a capture hash alone. A reviewer must not mark a record if actual evidence cannot be examined. The tool rejects mismatched raw hash, capture binding, schema, candidate geometry, row/column masks, replay result, or non-contiguous batch order. It never approves automatically. The actual game-over proof must identify a real game-over screen and observed remaining tray/board; a reviewer may import such a record with source real, review_status verified, review_attestation actual_visible_evidence_reviewed, reviewer, session_id, board, remaining_masks and evidence_sha256, plus event_evidence_sha256 (two actual cropped board/tray and UI PNG hashes with bytes in evidence_png). A hypothesized dead end is **not** verified game-over UI.

       python -m tools.wb.training curate-observations --raw raw.json --decisions decisions.json --profile GAME_PACKAGE --out observations.json

3. Build an immutable corpus and report blockers. For shape-only exploration an observation export with schema=1 and an empty rule profile/sessions is acceptable, but train remains blocked.

       python -m tools.wb.training build-dataset --registry registry.json --observations observations.json --profile GAME_PACKAGE --out corpus.json
       python -m tools.wb.training validate --dataset corpus.json
       python -m tools.wb.training explore --dataset corpus.json --games 10

   validate/build-dataset exit 2 and list the specific missing real evidence if the training gate is not ready. Malformed or conflicting evidence fails rather than being silently dropped. The builder accepts the complete owner-confirmed registry export and verifies profile/mask-derived cloud IDs and PNG SHA256. Shape geometry is validated (rectangular trimmed connected binary matrix, 1..8 cells per dimension, no inferred orientation). Rule evidence requires source real and explicit reviewed actual-visible-evidence provenance, independent raw record digests, actual event PNG receipt checks and exact reference/bitboard replay. An evidence digest alone is not proof of a screenshot or review; upstream authentic access/actual evidence review remains a prerequisite.

   A reviewed observation export uses:
   - schema=1, profile_id, rule_profile, sessions;
   - rule_profile: width=8,height=8,tray_size=3,clear=simultaneous_full_lines,status=verified; refill=after_three_placements/refill_status=verified; game_over=no_legal_move/game_over_status=verified. Evidence array records before/after hex16, observed exact oriented mask, x/y anchor, row_mask/col_mask bitsets 0..255, session_id, source real, review_status verified, review_attestation actual_visible_evidence_reviewed, reviewer and evidence_sha256. Refill and game_over_evidence arrays likewise bind to real reviewed evidence.
   - sessions: {session_id,source:"real",initial_board:"hex16",batches:[{sequence:0...,source:"real",review_status:"verified",review_attestation:"actual_visible_evidence_reviewed",reviewer,masks:[three masks],evidence_sha256}]}.
   - Synthetic test fixture data stays source synthetic_test and requires --synthetic-test-only; it cannot emit a verified dataset manifest or OTA candidate.

   Once ready, a separate unsigned dataset metadata manifest for the release process can be created:

       python -m tools.wb.training dataset-manifest --dataset corpus.json --out dataset-manifest.json

   The manifest's verified status means validator passed with externally reviewed real evidence. It is not an instruction to promote or sign anything automatically. Canonical hashes use sorted JSON keys UTF-8 without extra separator spaces or trailing newline. Preserve the corpus and source exports unchanged for reproducibility. The rule and shape digests bind the actual reviewed inputs, not merely owner-provided assumptions.

## Train, stop, resume, evaluate

       python -m tools.wb.training train --dataset corpus.json --out wb-run --games 1000 --seed 1 --mode observed --beam 12 --max-batches 50 --cpu-threads 2 --round-pairs 20 --checkpoint-every 100 --eval-games 100

The current CPU policy considers all legal anchors, all distinct slot choices, and back-to-back clears across a bounded beam. Batch completion depth is prioritized over the linear evaluation. It is not guaranteed globally optimal; the separate Kotlin solver has its own search budget and must be evaluated on the device. Model features/weights align with Kotlin Wb simulator:

| Feature | Default integer weight |
|---|---:|
| empty_cells | 12 |
| mobility_permille | 2 |
| largest_empty_rectangle | 9 |
| open_3x3_windows | 3 |
| isolated_empty_cells | -20 |
| empty_components | -35 |
| line_readiness | 1 |

Training compares a champion and a random integer-weight challenger on deterministic matched simulated inputs, promotes a **training-internal** weight vector only on greater total placements (tie-break by cleared lines), and stores candidate artifacts, never an OTA production release. Each --games unit is a matched pair, exactly two simulated episodes; supports 1–10,000,000 pairs, bounded beam 1–512 and rollout 1–1000 batches. CPU workers 1–32 (processes) allow reproducible parallel evaluations, not a promise about throughput or training time. Start small and estimate per-machine throughput/RAM. Checkpoints are atomic; target count can change but dataset/config must remain the same. To pause, create file wb-run/STOP (or interrupt via SIGINT), then remove STOP and resume with the same arguments plus --resume. Partial mutation rounds are not committed until the configured round count, ensuring interrupted and uninterrupted runs select the same weights.

Environments:
- replay: fixed session initial board and its recorded shape batches (ends when actual sequence is exhausted);
- observed: sample entire previously observed 3-shape batches from the split;
- statistical: sample individually according to observed frequency; this is a distribution hypothesis, not actual game behavior. Held-out comparison of independent vs smoothed observed-batch likelihood is available:
       python -m tools.wb.training distribution --dataset corpus.json --out distribution.json
- solvable-conditioned: explicit owner-specified hypothesis that every issued three-piece set has at least one complete legal placement ordering. Draw candidate batches from observed three-piece sets and/or combinations of **confirmed exact orientations** only. A bounded exact DFS over all legal anchors and orderings must produce a witness before a set can be emitted. Proven impossible proposals are discarded; budget-exhausted unknown proposals are censored/discarded, not called impossible. If no proof is found within the proposal budget, episode ends as censored, not a game-over. Both policies get the same seeded proposal stream but accept different sets if their board states differ. Pairs censored by proposal exhaustion are excluded from optimizer deltas and comparative statistics, and reported separately. This is not verified game RNG. A candidate researched here still needs separate replay/observed heldout validation and actual-device benchmark before release.
- Future conditional distributions need independently validated data; model selection remains a linear-heuristic CPU baseline, not a neural network or claimed RL model.

Training saves checkpoint.json, hard-cases.json (simulation only, bounded recent trace), weights.json, model.json, benchmark.json, manifest.json with artifact checksums. Train and held-out groups are split by complete source game session hash, never mixed adjacent frames. Held-out seeds are separate from training. Reuse the same held-out inputs, seeds, search budget and evaluation mode to compare model candidates:

       python -m tools.wb.training evaluate --dataset corpus.json --candidate wb-run/model.json --out comparative.json --games 100 --mode observed --seed 1001 --cpu-threads 2

Optionally supply --champion other-run/model.json instead of default weights. Evaluate verifies exact model weight bytes, dataset, rule, shape, profile, and schema; changing corpus requires a new candidate. Holdout is **simulated**, not measured live performance. Repeated simulations from a few source sessions are not independent real trials. Reports provide sample size, paired placement delta, median and lower 10% placement length, row and column clears, batch completion, search wall time, conditional seed/session-level normal approximation intervals, and censored outcomes; no guessed score, win-rate or real survival guarantee.

       python -m tools.wb.training challenge --dataset corpus.json --hard-cases wb-run/hard-cases.json --out challenge.json --beam 128

If a wider search finds a complete route, the recorded case demonstrates a simulated alternative. Failure under that budget is not proof the position is unsolvable. Keep all generated examples separate from real observations. Model manifests remain candidate (synthetic test status for fixtures); separate validated Android benchmark, owner review, signed production manifest with pinned authenticity/checksums, and rollback procedure are required for OTA installation. No private key, automatic promotion or production status is provided here.

## Tests

       python -m unittest discover -s tools/wb/training -p 'test_*.py' -v

All test inputs are explicitly synthetic and isolated. Tests cover 1000 randomized matrix/bitboard placements including failures, simultaneous intersection, oriented mask legality, Kotlin feature parity vectors, complete-batch trace, unknown shapes, provenance and duplicate evidence rejection, session split, curation abstention, fixed seed comparative benchmark, resume and candidate artifact hashes. Filesystem tests require a writable temporary directory. No real-device behavior, observed batch distribution, field game-over UI, or long-run CPU throughput is established by these tests.


## Solvable-conditioned research (owner specification, not verified generator)

Use an explicit mode and budgets:

    python -m tools.wb.training explore --dataset corpus.json --mode solvable-conditioned --games 10 --fair-proposals 32 --fair-node-budget 100000
    python -m tools.wb.training train --dataset corpus.json --out conditioned-run --mode solvable-conditioned --games 1000 --fair-proposals 32 --fair-node-budget 100000

Exploration is permitted from confirmed masks before rules are field-verified, never writes a candidate. Training still uses the real reviewed corpus gate. The conditioned generator uses a deterministic stream of candidate proposals per episode/step and checks at most the proposal budget. DFS memoizes definitive results only; it explores every legal anchor/order until either a concrete complete witness proves feasibility, all branches fail (proof of impossibility on the supplied stable board under the owner-specified clear rules), or the node budget is exhausted (unknown). It does not use a beam policy to decide whether an issued batch is possible. A policy that fails a proven-solvable batch has made a bounded-policy mistake, not demonstrated an unfair game batch. Configurable node budget 1..10,000,000 edges per proposal and proposal limit 1..1024; start small and monitor wall time/memory. Default 100,000/32. Matched common random proposal seeds are not identical future batch sequences in this board-dependent hypothesis; actual release validation remains replay/observed mode.

Audit actual reviewed batch observations against this hypothesis:

    python -m tools.wb.training audit-condition --dataset corpus.json --out observed-condition-audit.json --limit 2000

The tool examines the actual stable board at receipt and exact observed three-piece set. Historical records without actual before-board evidence are censored; never reuse the previous board or infer user moves. Report proven feasible, proven impossible under the owner rule (requires evidence review), and budget-unknown separately. It reports an exact count of viable first geometry actions when complete, not just the number of immediately legal placements. Finite sample agreement does not prove the game's generator algorithm.

Generate hard simulated cases, then inspect alternate paths:

    python -m tools.wb.training generate-hardcases --dataset corpus.json --out counted-hard-cases.json --games 20 --max-batches 50 --max-cases 100
    python -m tools.wb.training challenge --dataset corpus.json --hard-cases counted-hard-cases.json --out challenge.json --beam 128

The generated case registry contains only proven-solvable boards with completed exact counts of 1–3 viable first actions. A first action is (exact oriented mask, x, y), feasible only if at least one complete continuation exists; identical piece slots have separate slot-action counts. Cases with incomplete counting are censored. Board progression uses legal witness placements, all masks are confirmed observed orientations, and results are simulation only. Zero qualifying cases is a valid result. Challenge reports a complete exact witness if found, exhaustive impossibility if proven, or unknown if budgeted out; a beam's failure is not proof of no route. No generated puzzle is added to real game evidence.
