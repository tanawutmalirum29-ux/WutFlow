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

## Cow pasture follow-up — permanent group of three
The single orange-fenced cow pasture and two images of the relocated group
are appearance-only training; they are not permanent map coordinates.
The three original-location views (near road, chicken coops, sugar mill,
and fields 1–3) establish permanent IDs from left to right:
- cow-1: x=-4.93, y=-0.48, w=2.44, h=1.45
- cow-2: x=-3.75, y=0.13, w=2.52, h=1.43
- cow-3: x=-2.58, y=-0.44, w=2.49, h=1.46
The earlier isolated temporary position next to the salad bar has been removed.
Original view fit with three coops, sugar mill and two beds: max residual 0.07
pen-spacing units. Cross-view middle pen displacement error 5.52 pixels.
Current main Kotlin StandardFarmLayout.fit/assign tested with manually annotated
three individual pens: stable fit, three distinct IDs; independent cross-view
fit using three coops + sugar + cow 3 also returns cow-3.

The existing cow identity is retained: 8 isolated cow vectors, 4 extra salad
bar vectors, and 48 group vectors. All 12 group crop holdouts top-1 cow:
cosine 0.889–0.974 and min margin 0.091; isolated cow 0.960–0.964.
Combined review index: **777 vectors, 28 classes**. Merge both
cow-salad-reviewed.wfai and cow-group-reviewed.wfai in addition to the
salad-popcorn pack when signing. No full screenshots included.
