# AI 1.6.3 candidate — Salad Bar + Popcorn Pot near fields 7 and 8

**HOLD**: reviewed training and layout inputs only. This is not an OTA release.
Do not update latest-v3.json until a complete immutable snapshot is signed with
the existing pinned AI v2 key and validated. No APK changes required.

Baseline AI 1.6.2, existing MobileNetV3 model fingerprint. Adds 24 confirmed
unit vectors (16 salad bar, 8 popcorn pot); combined review index 717 vectors,
28 classes. Only vectors and geometric layout are included, not screenshots.

- Salad bar manually annotated in four user-confirmed screenshots, across
  zoom levels and partial cloud occlusion; crop excludes separate wooden bench.
- Popcorn pot has two full visible annotated examples.
- Leave-one-source-out crop top-1 cosine: salad 0.951–0.973, popcorn 0.926–0.930.
  Against existing classes, both pass the 0.85 high confidence/0.07 margin.
  Bench, bare field, and neighboring machine negative crops did not reach
  high-confidence salad classification.
- Map coordinates are median of three zoom/translation observations anchored
  to fields 7 and 8; salad x=5.90 y=4.00 w=1.01 h=0.84. Existing plot IDs and
  geometry unchanged. Main 0.8.5 StandardFarmLayout.fit, tested using two
  manually annotated independent machine boxes: center error 3.47–8.83 pixels
  on two 1024x576 views; one landmark alone is not a stable fit.
- These are offline crop and geometry tests, not evidence of live detection,
  automatic panning, or gameplay. The full-screen proposal path still needs
  real-device verification after publication.

To publish, preserve AI 1.6.2's model, global data, thresholds, proposals and
reviewed pack; merge salad-popcorn-reviewed.wfai into reviewed data; use this
layout.json in build_ai_release.py with the same pinned key, min app code 21.
Include the new salad class catalog metadata in the release. Validate and
verify release signature and byte hashes before changing latest-v3.json.

## Cow pasture follow-up
Two additional user-confirmed frames show a single orange-fenced cow pasture.
Added 8 cow vectors and 4 extra salad-bar vectors (total combined review:
729 vectors, 28 classes). Leave-one-source-out cow cosine 0.960–0.964;
additional independent salad frame 0.967. Grass and bench negatives remain below
high confidence. Existing cow identity retained rather than creating a duplicate
class. Added cow-1 at x=8.52, y=5.64, w=2.39, h=1.35, relative to the co-visible
salad bar. This is a one-view estimate, not independently validated as a farm
position yet. Merge cow-salad-reviewed.wfai as well when signing the complete
snapshot. Reconfirm cow layout position with a wider view of adjacent landmarks.
