# WB controller, evidence and offline knowledge (implementation notes)

Observe is the default and works without model, signed corpus, Cloudflare or
OpenAI. Real board/tray detections use WB's existing authorized game crop.
On each current stable geometry probe the bridge tries a full tray, requiring
two matching fresh detections, or compares slots against the last proven full
tray's bounded grayscale samples. Unknown is never an empty slot. The routine
does not infer a new mask from a partial tray, detect score or send a gesture.

The evidence worker records actual board before/after, known tray masks,
uniquely inferred legal placement/clear hypothesis, and candidate full-tray
observations. Discrepancies keep actual states with no invented action. The
candidate remains `needs_validation`, never a reviewed rule result. Selected
examples (up to three per category per session) retain actual board/tray crop
montages only, no toolbars/score/full screenshot. The exact encoded PNG SHA
is separate from the raw grayscale ROI capture digest. The bounded local
offline queue keeps both metadata and selected PNG parts until matching
owner-scoped Cloudflare receipts; no silent data removal on outage/quota.

## Actual rule and model readiness

A signed `wb_verified_corpus` (separate from weights) must contain independently
reviewed real line events matching both simulators in all four cases, actual
refill and positive game-over evidence, owner-confirmed normalized masks and
source/checksum metadata. Candidate inferred events are never treated as
reviewed. The Android verifier replays the compact reviewed proof itself.
Offline restored and Cloud-provisioned signed masks are usable without
manufacturing local crop evidence. A newly confirmed mask outside the signed
corpus invalidates solver/model/gate until a newer reviewed corpus arrives.

The exact read-only scoped routes are:

* `/v1/wb/datasets/{profile}/latest` gives the immutable dataset SHA-256; then
  `/{sha}/manifest.json` and `/{sha}/manifest.sig`.
* `/v1/wb/models/{profile}/latest` gives a positive model version; then
  `/{version}/manifest.json`, `manifest.sig`, `weights.json`.

All responses are byte-bounded HTTPS without redirects. The existing APK
asset `release-public-v3.der` verifies raw detached SHA256/ECDSA signatures,
with distinct WB manifest domains. A model is data-only seven integer
evaluator weights, not executable or external code. A production approval,
exact dataset/rule/registry/runtime/profile hashes and manifest/payload
integrity are required. Version floor, atomic active/previous storage and
offline rollback prevent automatic unsafe promotion. No new model or dataset
is bundled/promoted by these changes.

## Explicit device gate and safe input

Assist requires verified corpus. Auto additionally requires a separate signed
`wb_live_play_gate` for the exact local install UUID, game package, geometry,
runtime, rule/registry digests and actual independently reviewed vision,
rules, simulator, live-drag report SHA-256s. It binds a measured safe
drag-duration and signed per-device finger/drop offset. The additional
`wb_scene_guard` document binds static verified scene crop fingerprints; if
any required actual frame region differs, Auto abstains. No template or gate
is bundled. Expired/missing gate or failed live proof means Observe/Assist
only. Import or update never starts Auto.

Use `python tools/wb/sign_field_gate.py --help` and `prepare --help` to
prepare an unsigned certificate from **actual reviewed field report files**,
then independently review all results and explicitly authorize `sign` using
the existing owner release private key (never commit it). It checks the
signature against the APK-pinned public key and exports inert ZIP
`manifest.json, manifest.sig, scene.json`. Nothing is published automatically.
The optional WB importer uses Android ACTION_OPEN_DOCUMENT and accepts only
bounded exact allowlisted ZIP members, signatures and matching local scope.
The separate signed corpus ZIP accepts only its manifest and signature.

The controller uses the approved WB accessibility service only after
user explicitly starts Auto. A one-use short-lived lease is claimed
immediately before the dedicated WB drag. It rechecks current package,
window generation, authorized capture age, board/piece bounds, scene proof,
higher-layer window and WB bubble collision. Only one action may be in
flight. A real fresh board and explicit tray change must agree with the
simulation before another move. Unknown UI, cancelled/failed drag, timeout,
discrepancy, game-over, stale frame, foreground change or emergency stop
prevents any further automatic dispatch. No ad, purchase, defeat or
automatic restart API exists. The already-dispatched OS stroke cannot be
retracted; stop invalidates all future leases/callbacks.

## Positive game-over template, when available

The game-over detector is inert until operator imports an independently
reviewed signed real UI template (generic signed WB ZIP importer, no code
change). It never uses an empty solver plan as proof. An approved template
bundle contains exact `manifest.json`, detached `manifest.sig`, and raw
grayscale `template.bin` for a **score-free genuine game-over label/region**
from the actual stable high-resolution game crop, not an imagined screen.

The exact signed manifest fields are:

* `schema:1, kind:"wb_game_over_template", runtime:1`
* `profile_id, game_package, geometry_sha256` (current field scope)
* `source:"real", review_status:"verified", review_attestation:"actual_visible_evidence_reviewed", evidence_sha256`
* normalized `region:{left,top,right,bottom}` measured on real crop,
  `width,height` of that crop, `template_sha256` of exact row-major grayscale bytes
  inside ceil/floor bounds; region ≤25% frame, not score or personal content
* measured strict `max_mean_abs` integer 0–4,
  `max_diff_permille` integer 0–25 (pixels differing >12 grayscale units)

Independently view and review actual template evidence and scope before
signing exact UTF-8 manifest with the existing pinned owner release key.
No template or example pixels claiming to be the real game are provided.
Positive template + reliable board/remaining slots in the same accepted frame
can produce a candidate game-over record and the two selected image refs; a
modal hiding those regions correctly abstains. Thus real game-over/rule/data
gates remain blocked until the game is observed and reviewed; no fake win,
rule, benchmark, model or game-over is certified here.

Unit tests use test-only keys/synthetic state to exercise rejection and
verification, not proof of a real Redfinger/WB session or a production model.
