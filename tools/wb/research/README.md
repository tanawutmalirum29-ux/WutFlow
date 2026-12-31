# WB geometry discovery • offline Phase 2 research prototype

**Status: candidate research only.** Not Android integration, no active game capture/gestures, cloud, model training or verified shape registry. Phase 1 device gate remains open. All outputs are pending static-image observations. The detector uses image geometry/luminance, not RGB identity, and does not infer scoring or game rules. User states a full 8-cell row/column clears; the static screenshots do not independently prove placement, simultaneous clearing, scores, combos, or distributions.

## Run
Python 3.12; dependencies NumPy, SciPy, Pillow. Tested NumPy 2.3.5 / SciPy 1.17.0 / Pillow 13.0.0. Install locally in your own environment if needed. This program only reads local image files.

```bash
python wb_geometry.py /private/path/game-portrait.png
python wb_geometry.py /private/path/game-landscape.png --rotate-clockwise 90
WB_PRIVATE_FIXTURES=/private/path python -m unittest -v test_wb_geometry.py
```

The original owner-supplied game-only image crops are private, not included or committed. `evidence_labels.json` names the four manually labeled source frames and their rotated duplicates. With fixtures unavailable, the four private replay test methods skip, while the six synthetic tests run. The 90-degree turn is a user/input orientation choice, not inferred piece rotation. Canonical masks trim empty borders but do not rotate or mirror shape geometry. Source status is pending, and the deterministic SHA-256 shape ID derives from schema version, exact oriented dimensions and mask, not color.

## Algorithm
- Convert to grayscale, find connected candidate surfaces at adaptive quantile thresholds; validate approximately square region with coherent 8-period seam evidence in both axes. Disjoint competing grid candidates abstain.
- Classify 64 cells against a coherent low-texture background reference with median luminance difference and raised-bevel geometry. Ambiguous cells are `?`, never treated as empty.
- Explicit upright UI layout: below the measured board, segment foreground by adaptive luminance deviation; require three independent horizontally spaced and aligned components, common inferred cell pitch and observed integer-scale dimensions; mask via cell-core occupancy, reject ambiguity/disconnected shapes. No sample-specific pixel rectangle or palette. Ads outside the coherent group are ignored on provided frames.
- Candidate status means all 64 cell values and three tray masks were returned, **not** proof of a stable verified live state.

## Measured current results (development screenshots, not independent field validation)
- Four distinct owner-supplied static images: 4/4 board geometry proposals, 256/256 labeled cell values matched; 12/12 tray slot masks matched manual labels, including a multi-colored connected shape. Zero abstentions on these four. This is not the estimated production accuracy.
- Four explicitly clockwise-normalized landscape derivatives yield equal masks/shape IDs. Eight grayscale/rescaled derivatives (0.72× and 1.22×) also agree. These are transformations of the same four source images, not independent observations.
- Ten test methods passed (four private replay and six synthetic). Synthetic negatives: black/flat/random screens, solid square without grid, no-tray image, ambiguous cell and incorrect orientation (real derivative). Synthetic palette variation preserves observed geometry IDs; no synthetic block enters any production library.
- Manual score labels are not OCR results. Batch frequencies and per-move transitions are not established by isolated frames.

## Limitations / next gate
Theme-specific geometric assumptions (square board with coherent seams, relatively uniform low-texture board background, visibly raised blocks and three complete, aligned tray components). A new theme, insufficient contrast, occluded or near-full board, partially consumed tray, split/merged shapes, animation, arbitrary unrelated graphics, or wrong orientation can abstain or misclassify. No validated coverage or probability calibration. Need multiple real stable/unstable frames, empty slot and full board examples and exact manual-to-Android calibration before porting, plus foreground/permission/freshness gates and actual transition tests. No raw image upload, app integration, cloud action, or auto-play in this prototype.

Public GitHub CI runs the six synthetic tests only; four private replay methods intentionally skip because raw screenshots are not distributed. No APK, signing, Cloudflare or model promotion jobs are part of this workflow.
