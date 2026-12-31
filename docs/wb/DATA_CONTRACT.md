# WB data contract v1

Each durable record includes schema_version=1, record_id, game_profile_id, source (real / simulation / synthetic_test / owner_specification), created_at, and explicit evidence references; unsupported fields remain null or unknown and cannot silently default to zero/verified. Only real evidence approved by deterministic validation may populate verified registry. Stable frame coordinates use normalized screen [0,1] rectangles (left/top inclusive, right/bottom exclusive concept), orientation separate; board cells x=column 0..7, y=row 0..7, top-left origin; shape mask rows top to bottom and observed orientation preserved. Device identifiers are scoped local random IDs, never hardware/account IDs; captured frames are volatile, evidence crops opt-in later.

| Record | Required payload and validation |
|---|---|
| FrameCapture | monotonic timestamp, source width/height, captured width/height, rotation, window generation, stability, rejection reason; no persistent full-screen pixel field |
| ScreenCalibration | confirmed package/profile, resolution and rotation, explicit UI layout revision, normalized board/tray/slots/score/high-score/game-over/restart ROIs; validate positive bounds, board square in physical pixels, tray/board non-overlap, slot containment & separation; auto candidates unconfirmed |
| BoardState | 8×8 row-major occupancy or unknown cells; geometry provenance; stable frame ID; never infer unobserved emptiness |
| ShapeMask | trimmed binary matrix, width/height, occupied cell count; reject empty/invalid; shape ID from dimensions and exact mask not color; orientation observed, no generated rotations |
| ShapeObservation | shape candidate, confidence, batch ID, frame ID, slot, crop evidence ref, validation state |
| ShapeDefinition | normalized observed shape ID, status, evidence_ids, independent occurrence count, first/last timestamps, confidence |
| BlockBatch | batch ID, independent observation marker, ordered tray slots, board and score before refill (nullable), deduplicate repeated frames |
| PlacementAction | source slot, exact observed shape, board anchor x/y, screen transform profile, planned vs confirmed |
| SimulationResult | parent board and action, predicted after placement/clear, cleared row/column sets, score delta nullable unless verified, rule version, remaining slots |
| GameTransition | before/after actual board, consumed slot, cleared rows/columns, score before/after nullable, batch/refill, prediction separated from observed result |
| GameSession | session ID, build and game profile, state, start/end, counts, rule/shape/model versions; real and synthetic namespaces separate |
| RuleProfile | dimensions/tray, placement/clear/scoring/combo/refill/game-over fields each status unknown/hypothesis/observed/verified and evidence IDs |
| ReviewTask | task ID/type, minimal cropped evidence, proposed payload, schema, lifecycle; reviewer output is a proposal, not write authority |
| TrainingSample | validated transition/search trace, dataset/rule/shape versions, source and split by game/session to avoid leakage |
| DatasetManifest | immutable version, shape/rule version, counts by real/synthetic source, hashes, validation state, creation timestamp |
| ModelManifest | immutable model ID/version/type, dataset/rule/shape versions, compatibility, integrity/authenticity, memory requirement, training config/benchmark IDs, release state |
| BenchmarkResult | model IDs, matched seeds/layouts/batches/budget, sample-size denominators, mean/median/lower tail, survival/complete batch/hard-case/runtime/resource measurements, uncertainty and raw report checksum |

Machine-readable structural schema: [schema-v1.json](schema-v1.json), with a versioned envelope and all 17 record definitions. Owner-specification provenance does not constitute an observed real transition. Deterministic cross-field/provenance validators are additional requirements; schema structure alone cannot promote data.

Lifecycle: discovered → pending → validating → verified/rejected/needs_review. Unknown means unknown; no inferred score formula, orientations, or distribution. Production dataset provenance must lead to real approved evidence. Schemas for future records are contract proposals pending Phase 2+ implementation; v1 Kotlin geometry/frame/calibration types are executable Phase 1 subset. Any schema or model migration must validate version, hashes and compatibility before atomic replacement; rollback is explicit.
