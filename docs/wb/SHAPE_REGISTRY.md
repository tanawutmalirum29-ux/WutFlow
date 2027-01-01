# WB local shape discovery candidate (Phase 2)

One explicit **เริ่มอ่านภาพ** starts the existing read-only capture. When consecutive
stable full-tray frames agree on three oriented masks and compatible measured
geometry, WB keeps only a tight crop of each genuinely new shape. Shape identity
is normalized exact 0/1 mask and dimensions, not color; viewport quarter-turns
are normalized without rotating the shape identity. Geometry or any ambiguous
cell, missing slot, stale capture, or overlay intersection makes it abstain.
No score reading, gesture, cloud transmission, or training is performed by this
collector candidate.

The existing compact WB overlay displays one pending shape's actual crop and
mask. Capture pauses while the card is visible. **ยืนยัน** is explicit owner
confirmation of the mask and evidence, **ไม่ตรง** rejects it, **ข้าม** skips it.
Each decision is durable. A presentation marker is persisted before showing
the card, so a dismissed or interrupted review remains pending in Details but
never automatically prompts again for that signature, including after restart.
Confirmed/rejected/skipped records are not automatically promoted or re-prompted.
Owner confirmation is provenance, not independent simulator validation. No
shape is called a production-verified shape by this implementation.

The local catalog uses an atomically replaced JSON ledger and private PNGs,
isolated by selected foreground game package. It keeps at most 512 shapes per
profile, one observed crop per new shape (192 px maximum axis, 128 KiB cap),
and no per-frame pictures. Duplicate frames and equal full-tray multisets do not
increment the distinct-full-tray count, even across app restarts. The count is
observed changes of full-tray mask multisets, not a proof of independently dealt
random batches or a frequency distribution. A→B→A increments three observed
full-tray batches; duplicated shapes within one batch increment a shape's count
once. Existing records retain review disposition when the shape reappears.

Local metadata schema 1 uses game_id wb, profile, last_batch_key,
distinct_full_tray_observations and shapes. Each shape has normalized mask, local
SHA256 ID, dimensions, cell count, explicit status, first/last observation times,
presentation/review timestamp, review provenance and private evidence filename
<shape-id>.png. Only a CONFIRMED record with valid crop may be exported via
WbShapeRegistryStore.confirmedExports()/allConfirmedExports(). The Cloudflare
adapter is a separate integration; do not upload unreviewed or skipped crops.

WbBoardOccupancy independently reads an upright 64-bit occupancy candidate
from the same coherent board proposal, using cell luminance and bevel geometry.
Any ambiguous cell rejects the board. WbReadOnlyObservation has a capture
timestamp/window generation, a board bitset, three shapes and explicit
TWO_STABLE_GRAYSCALE_CANDIDATES evidence; it is not an observed move, legal
refill proof, or verified rule. Partial trays are not interpreted as empty slots.

## Validation and limits

The exact Kotlin detector uses the same 720px-bounded grayscale preprocessing
as existing WB proposal replay. Four owner-supplied static screenshots and four
orientation-derived copies yielded the expected twelve masks per orientation
set and all 256 manually labeled board cells per set. One later Redfinger
snapshot of the same visible state matched its three masks; the partial/modal
screenshot abstained. These are development screenshots, not a new independent
dataset or live Android shape-review/crop-store acceptance. Synthetic tests
exercise differing palettes, low contrast, flat foreground, partial/noisy trays,
mask normalization, persistent dedup, explicit review and unknown board cells.
All synthetic fixtures stay out of the live catalog.

This is a gated candidate. Actual Android/Redfinger capture/rotation/long-run
resource validation, a complete user review flow on device, partial tray state,
transition/rule evidence, Cloudflare sync, model training and actual game actions
remain outside the observed acceptance results. No release version is changed
here.
