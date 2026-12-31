# WB explicit signed release process

No deployment is performed by this CLI. Only proceed when the actual reviewed corpus validates, independent held-out and actual matched Android evidence is obtained, and the owner separately approves. Keep corpus, review, device evidence, tokens and keys private. This tool refuses synthetic datasets, unready corpora, missing approval, mismatched data/model/report hashes, regressions and insufficient coverage.

## Release criteria

- Original immutable reviewed real corpus and candidate directory (model.json, weights.json, benchmark.json). Signed corpus proof v1 includes every exact oriented confirmed shape, full corpus/registry/rule checksums, representative reviewed no-clear, row, column, simultaneous, refill and game-over proof; all original evidence remains in underlying corpus. No screenshots or score in OTA manifest. Android independently verifies signature and rule replay. The model does not authorize live dragging; a separately signed actual-device field gate remains mandatory.
- At least 3 independent held-out sessions, 100 matched simulated replay/observed-batch pairs (>=10 per participating held-out session), same champion/candidate weights, exact corpus hashes, no regressions placement mean/median/p10, batch completion or horizontal/vertical lines; nonnegative source-session lower confidence interval, additionally conditional seed lower interval in observed mode. Require measured improvement. Statistical/hypothesis mode cannot release. Intervals describe simulations, not real-game survival guarantees.
- Actual physical Android or Redfinger Android matched replay report separately reviewed against an actual private evidence archive (desktop/JVM software testing does not count). >=100 distinct actual matched case IDs/evidence hashes, >=3 held-out sessions and >=10 cases per participating session. No illegal moves, prediction mismatches, per-session/aggregate survival, batch or line regressions; candidate p95 wall time at most 1.15 times champion + 10 ms; positive measured improvement. Repeated matched cases are not new independent real games.
- Current installed/released champion exact weights file provided with --champion-weights; omit only for first release against canonical bundled default weights.
- Reviewer must examine actual evidence. The tool verifies hashes/metrics but cannot authenticate whether a claimed review occurred; existing authorized owner signing review is still required.

## Input review formats

Actual device benchmark JSON:
- schema:1, source:android_device_matched_replay, device_verified:true, device_kind physical_android or redfinger_android, reviewer, review_attestation actual_device_evidence_reviewed, runtime (actual WB runtime compatibility).
- dataset_sha256, rule_sha256, registry_sha256, candidate_weights_sha256 (exact file), champion_weights_sha256 (exact file or canonical default payload), holdout_sha256 (canonical JSON), evidence_archive_sha256 (exact evidence archive bytes).
- cases: unique case_id, session_id (held-out), batch_count, input_sha256 = canonical SHA256 of {session_id,initial_board:hex16,batches:[ordered prefix of actual observed batches]}, evidence_sha256 (independent actual paired device evidence).
- champion and candidate per case each measured placements, attempts, completed_batches, rows, cols, illegal_moves, prediction_mismatches, wall_ms. Measure both on identical input/comparable runtime/budget. Do not synthesize case outcomes from simulator predictions.

Release approval JSON:
- schema:1, kind:wb_model_release_approval, decision:approve_immutable, review_attestation:actual_device_evidence_reviewed_and_candidate_benchmarked, reviewer, approval_id.
- owner (actual WB scoped cloud owner), profile_id, model_id and model_version (exact candidate).
- dataset_sha256, rule_sha256, registry_sha256, candidate_model_sha256 (exact model.json), candidate_weights_sha256 (exact weights.json), training_benchmark_sha256 (canonical candidate benchmark.json), holdout_sha256 (canonical held-out benchmark), device_benchmark_sha256 (canonical report), device_evidence_sha256 (exact archive), champion_weights_sha256 (exact champion bytes).

These are formats, not measured results. Never fill fictional evidence or mark unreviewed candidates verified. Canonical JSON hashes use sorted keys, UTF-8, separators comma/colon, no whitespace/newline, no NaN.

## Prepare, sign, verify

From repository root, pass the same immutable inputs to every action:

    python -m tools.wb.training.release prepare --dataset corpus.json --candidate run/model.json --holdout comparative.json --device-report device-benchmark.json --device-evidence private-device-evidence.zip --approval verified-release-approval.json --owner ACTUAL_SCOPED_OWNER --bundle wb-release --champion-weights current-release/weights.json

For first bundled baseline release omit the champion argument. The output directory must be empty. Contains unsigned exact 16-field cloud/Android model manifest, exact candidate weights, compact verified corpus proof (<=256 KiB), canonical release benchmark binding actual device evidence, approval and bundle plan. Model benchmark hash binds combined release benchmark rather than raw training report. No cloud changes.

On the same inputs and arguments, replace prepare with sign and add --key-file /authorized/private/key.pem **only in the existing authorized signing environment**. Trusted SPKI release-public-v3.der ECDSA P-256 SHA256 fingerprint cbafe0fd1d4d8afc205f2196613b5a309000428871d9761dde4ce1a024a4906d. No key discovery, key content output, stored key path, automatic promotion or live provisioning. If key is encrypted or cannot leave a trusted workflow, sign exact bytes of models/manifest.json and datasets/manifest.json independently with ECDSA SHA256, detached DER signatures, then use action attach-signatures with --model-sig MODEL_SIG.der --dataset-sig DATASET_SIG.der. Use action verify on same inputs. Every action recomputes original evidence/approval gate, checks bundle bytes, fixed pinned SPKI and exact signatures. Synthetic fixture crypto uses temporary unrelated test keys only.

## Prepare SQL for explicit provisioning

After verification, use action provision-sql on same inputs plus --out provision-immutable.sql. No SQL execution. Inserts exact owner/profile model integer version and dataset digest version into wb_artifacts; existing identical approved content may be reused, differing content fails rather than replacing immutable version. Latest pointers untouched. Review and execute only with owner authorization against actual account/migrations/configured pinned key. Confirm SELECT result and immutable serving bytes.

For latest pointer changes require independent JSON: schema:1, kind:wb_latest_pointer_approval, decision:approve_latest, reviewer, owner, profile_id, model_version (string), dataset_version (string), model_manifest_sha256, dataset_manifest_sha256 (bundle-plan.json), previous_model_version and previous_dataset_version (actual current pointers as string or null only when absent). Read actual pointer state first. No model rollback/version reuse through this path.

Use action latest-pointer-sql plus --pointer-approval explicit-pointer-approval.json --out latest-pointers.sql. No execution. Compare-and-set confirmed prior pointer and require exact approved immutable artifact digest; stale pointers are not overwritten. Verify SELECT outputs post-authorized execution. Retirement/rollback requires separate review.

## Tests

    python -m unittest tools.wb.training.test_release -v

Only synthetic negative gates; local ephemeral SQLite immutable/CAS SQL and crypto fixture with temporary non-production P-256 key. No real-device benchmark result or release private key in tests.
