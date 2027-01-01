# WB implementation and acceptance status

Source development proceeds in parallel; activation remains gated on independently reviewed real-game evidence. The owner confirmed simultaneous full horizontal and vertical lines, and clarified survival/clearing only, no score. First useful workflow is automatic shape discovery + one-tap review + durable Cloudflare storage.

| Phase | Code status | Evidence / outstanding gate |
|---|---|---|
| 0 Audit/contracts | Implemented | Main audit, module boundaries, schema and test plan |
| 1 Capture/calibration | Tested | Real Redfinger 1.1.11 capture and board outline; compact auto-tray correction CI passed on prerequisite PR #183; corrected live UI and rotation/long-run tests pending |
| 2 Discovery | Tested offline | Geometry independent of color; actual private replay, pending/confirmed ledger, one prompt per new shape; Android/live review cards pending |
| 3 Cloud | Tested locally | Scoped D1, shape/observation/evidence and signed artifact APIs, durable offline queue; remote schema, token, account plan, deployment and device receipt to verify |
| 4 Review | Implemented | User on-device shape confirmation; deterministic local validator and reviewer export/import, no paid GPT required; external API reviewer remains optional/not configured |
| 5 Rules | Implemented, data blocked | Exact real candidate observations; independently review actual evidence; no invented scoring, refill or game-over facts |
| 6 Simulator | Tested synthetic | Independent matrix/bitboard comparison; real verified replay gate not yet passed |
| 7 Solver | Tested synthetic | Batch search all distinct orders, strict legal placements, budget/cancellation, survival evaluation and structured trace |
| 8 Gameplay | Implemented, activation blocked | Observe default; Assist/Auto gated by actual corpus and device proof; no live gesture validation |
| 9 Dataset | Implemented, data blocked | Immutable corpus, review provenance, verified-only masks/batches, whole-session holdout |
| 10 Future planning | Implemented | Observed-batch replay and conditional uncertainty, no claim game distribution known |
| 11 Training | Tested synthetic | Standard-library CPU search/heuristic optimization, paired benchmark, checkpoint/resume, hard-case mining; real training blocked until data, no RL/neural benchmark claim |
| 12 Model updates | Implemented, data blocked | Signed data-only weights/compatibility, atomic model version and rollback; no production signing or promotion |
| 13 Dashboard | Tested API/fixture | Actual library, evidence, simulator, trace and training handoff; browser CI and remote deployment pending |
| 14 Visualizer | Implemented | Actual search trace replay only, no fabricated animation/results |

No actual WB production training dataset or trained model yet exists. User-confirmed shape evidence, actual rule/transition review, live deployment and field acceptance are separate from unit or static screenshot replay results. No 100% shape-coverage, endless survival or scores claimed.

## 1.3.2 candidate — advisory ghost
- Implemented: read-only Assist, complete-batch survival/empty-board priority, fresh theme calibration and no self-overlay input, persistent tray-evidence queue.
- Tested (private screenshot replay): three themes, 7 screenshots, 448 manually labelled board cells and 16 tray masks; two observed placement pairs. Private raw screenshots not committed.
- Tested (CPU exploratory): 2,800 simulation runs; rejected tuned candidate on held-out comparison, kept baseline. Not production training or verified game distribution.
- Blocked for live verification: signed release and owner Redfinger test; Auto gate unchanged.

## 1.3.3 candidate
- Continuous read-only Assist recovery, persisted 3-speed selection, exact-frame geometry cache; keyboard/lock/thermal/permission protections unchanged.
- Candidate-only automatic research capture from validated adjacent board and tray observations, RGB montage for Assist, targeted near-full/refill/empty evidence. Cloud review remains required before training; local acknowledged archive can roll under pressure. Relay caps expanded subject to deployment.

## 1.3.5 candidate
- Persistent Assist ghost view and human-visible dwell between clean captures; exact fresh board/tray match speeds recovery and filters unrelated animation.
- Score research from actual game RGB crops and tracked recommendation vs observed transition; ambiguous events stay candidate-only. No OCR score formula inferred.

- Research Auto (1.3.5 candidate): separate opt-in research session authority, fresh frame/scene/score checks and exactly one drag followed by two observed post-move confirmations. Uses existing gesture port. Score evidence is candidate-only; device calibration, long-run test and signed production gate are not verified.

### 1.3.9 — Combo-aware local planning (candidate)
Implemented: actual path clear counts are used to rank complete-tray witnesses, with all-clear preference and unchanged legal replay gate; assist/research-auto enable the conservative strength-2 policy. No actual HUD combo reading is asserted. Tested: held-out 30,720 feasible trays per policy, reference replay with no invalid placements; common-board 1,981 matched pairs. See [release notes](../releases/1.3.9.md). Android CI and device verification pending. Existing signed OTA weights remain supported; future new policy fields or algorithms require a compatible runtime, not unsigned downloads.

WB Assist 1.3.9 follow-up: implemented ordered multi-piece ghost and retained exact verified suffix. Order labels on source and destination; conflicting/clear-dependent steps appear only after verified board changes. Reduced advisory polling and unnecessary alternative sort operations; untouched deeper fallback and capture fence. Device rendering/latency still pending.

WB Assist 1.3.10 candidate: user reported advice stopped and recording failed after first piece. Real screenshot replay confirmed playable two-piece plan, not a solver dead-end. Scoped read-only window identity isolates WutFlow ghost events while continuing strict actual owner checks and gesture epoch. Bounded same-target encoder recovery and failure reason. 58/58 JVM; live Redfinger capture/auto/recording not yet verified.

WB 1.4.1 candidate: real 1.3.10 clip 6m19s successfully captured; observed periodic ghost hide even on unchanged board. Single numbered next ghost, motion-only visible sentinel with bounded clean refresh, retained exact suffix, and deduplicated decision reports. 63 focused JVM tests including actual stationary/drag frames. Actual Redfinger after update remains untested.

### 1.4.2 candidate — remembered solutions and board-conditioned research
Implemented exact private advisory plan cache and opt-in stable full board+tray photo collection via the existing durable Cloud queue. Research dataset 74 reviewed real board/tray pairs in four recording groups; grouped held-out tests show unconditional observed shape frequencies still outperform the explored board-conditioned estimates. Conditional CLI is research-only, not a deployed predictor or production weight change. Device latency and live upload still require validation. See [release notes](../releases/1.4.2.md).

### 1.4.3 candidate — direct Auto start
Explicit Auto start enables image-only full-tray collection, deferred strict gesture permission after fresh capture, per-move verification, bounded read-only rescan and clear pause reason. Exact actual screenshot derived board/remaining 3×3 and refill planning passed production vision/solver replay; physical drag and unattended device run remain unverified.
