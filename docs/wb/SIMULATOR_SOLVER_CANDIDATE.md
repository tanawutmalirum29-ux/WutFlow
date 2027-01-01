# WB local simulation and solver (candidate)

This module is pure Kotlin, isolated from Android capture and input dispatch. It
implements the owner's stated rule: a filled 8-cell row or column clears, both
axes calculated from the same post-placement board. A row/column intersection
is removed once. It deliberately ignores game score and combo formulas.

## Contract

- Board is 8×8 occupancy. Origin upper-left, x right, y down. Bit index is
  `8*y+x`. Canonical JSON board representation is the unsigned lowercase
  16-hex-character string (`SimBoard.toHex()`). It is not a screen coordinate.
- Input mask is the exact observed normalized binary rows separated by `/`.
  Each orientation is separate, shape identity is never color. The parser
  rejects malformed, empty, disconnected and non-normalized masks; it creates
  no rotations, reflections or shape definitions.
- `WbReference.apply` is a matrix oracle independent of the optimized
  `WbBitboard.apply`. Both return null for illegal placement; apply computes
  immutable boards and exact row/column removal masks. Immutable replay is
  clone/undo by retaining prior state, not a mutation.
- `WbSolver.plan(SimBoard, List<SimPiece>, SearchOptions, corpus)` explores
  all current-batch order permutations and positions, with equivalent exact
  duplicate-piece orders removed and bounded memoization. It prefers a legal
  complete batch over a partial one. If its budget expires, it returns only
  actually replayed legal actions; a partial truncated plan is **not** proof
  of unavoidable defeat. Cancellation, time and node budget are explicit.
  Production callers must run searches off Android's UI thread and re-read
  the real board/tray after each actual gesture, never blindly execute the
  whole hypothetical plan.
- `WbBoardEvaluation.features` schema v1, in this exact order:
  empty_cells, mobility_permille (floor(1000 * legal anchors / all in-bounds
  anchors over unique supplied masks), 0 when corpus absent),
  largest_empty_rectangle (max area), open_3x3_windows (count), isolated_empty_cells,
  empty_components (orthogonal connectivity), line_readiness (sum of occupied
  row/column counts squared). Default integer weights are [12, 2, 9, 3, -20, -35, 1].
  Empty board with nonempty valid corpus features [64,1000,64,36,0,1,0] and
  evaluation 3417. This is a survival heuristic, not the game's score.
- `SearchPlan.toTraceJson()` schema_version 1 / source solver_search_trace
  serializes executed search-trace steps, actual best and bounded distinct
  first-action alternatives, ordered slots, before/placed/after boards,
  cleared row and column masks, removed cells, completion and termination,
  visited nodes, elapsed time, evaluation. A visualizer can replay these
  actual traces without inventing a search animation.
- `WbRuleGate.verify` consumes the caller's independently reviewed actual
  owner-confirmed mask records and real rule-event evidence. It rejects bad
  provenance, duplicates, unknown masks, mismatched board replay, or missing
  independently observed removal axes. It requires no-clear, row-only,
  column-only and simultaneous intersecting clear coverage. Field evidence
  must be verified before production simulation/training; metadata alone
  cannot establish truth. A confirmed corpus cannot be constructed by the
  public API without the gate. Refill distribution, live gestures and
  game-over behavior still require separate field evidence.
- `WbFuturePlanner.compare` uses only explicit real observed future batches
  with independent IDs containing confirmed masks. It compares candidates on
  identical samples, 1–10 batch horizon, same time and node budget. It reports
  surviving batches, observed-sample survival rate, variance, worst case,
  evaluated/censored trial counts and rejected samples. A time/cancel-limited
  partial plan censors the trial instead of calling it a loss. It does not
  infer unknown game RNG or generate unseen shapes.

## Validation status

- Owner-confirmed semantics: horizontal and vertical full lines clear,
  including simultaneous row+column. This is **not yet independently verified
  from recorded live transitions**.
- All test fixture boards and masks are synthetic tests. Even mock evidence
  strings in tests are not real registry records, and must not be promoted.
- Unit tests include intersection, multiple lines, bit 63, malformed masks,
  6000 randomized matrix/bitboard cross-checks, immutable replay, difficult
  order-sensitive planning, limits/cancellation, gate provenance, and future
  sample abstention. No real game win rate or training result is claimed.
- This component has no Cloud, gesture, score-reading or capture API, no
  mutable production model and no app version change. Integration requires the
  other WB modules and phase gate approval.
