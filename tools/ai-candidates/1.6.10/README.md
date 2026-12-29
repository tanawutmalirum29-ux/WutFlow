# AI 1.6.10 — ripe soybeans and partially occluded salad bar

User-confirmed crop and machine in screenshot 4294 (the unannotated counterpart of 4293).
64 reviewed embeddings: 33 ripe soybean and 31 salad bar. Real 640px generic windows
near each object supplement clean tight crops. No raw screenshot is included.
No change to model, thresholds, action-authorizing vectors, layout coordinates or prior signed releases.

Same-frame shifted crop probes (not an independent farm): ripe soybean 0/8 -> 8/8;
salad bar 7/8 -> 8/8, at similarity >= .90. Generic nearby windows improve
soybean 2/4 -> 4/4 and salad bar 0/3 -> 2/3 (trained runtime crops included).
Five nearby negatives do not newly become either class; prior ripe crop and machine
positives retained. Separate Kotlin replay with measured bounding boxes and classifier
scores yields a stable five-anchor registration, residual .0685; field 04 soybean,
field 06 carrots and field 07 empty assigned, field 08 projected within 16 comparison
pixels. This is annotated-frame evidence, not a physical-device live scan.
