# WG visual recognition QA

## Implementation
The WG detector works on the captured ARGB frame, without an external vision service. It extracts color-connected components, compares compact UI-only raster fingerprints from the supplied reference images, performs restricted numeric glyph recognition, and validates two consecutive observations. Control points and bounds derive from detected current-frame components and localized templates, not a fixed pixel coordinate table. ROI relationships narrow searches. The model is a conservative, reference-trained local computer-vision classifier, not a general OCR/AI model.

Only the compact button/title/icon and isolated digit fingerprints are included in the code; the original reference screenshots and personal UI details are not stored in the repository. Board recognition is currently limited to observed repeated pieces and lattice geometry. Armed mode only carries prior confirmed board metadata if all prior cell visual patches match current-frame pixels; otherwise the engine must pause. It retains a bounded downsampled frame rather than the original capture.

## Actual screenshot replay
Sixteen positive reference screenshots across eight distinct gameplay scene types and a separately supplied app-picker screenshot were replayed in the JVM. The newest paired prep images show an active timed Rainbow Blast before and after selecting the other two boosters. The later duplicate victory JPEG is byte- and pixel-identical to the previous reference and is not independent evidence.

| Scene | Verified recognition | Limitations |
|---|---|---|
| Home | Actual lower-right red/gold level-button and dynamic OCR (19002), independent top HUD star/coin fingerprints | Only one real home screenshot; no background-art template; other skins or unsupported digits fail closed |
| Level prep | Three verified booster art tiles, play button, visible owned stock (1 and 3), selected checkmarks, and center infinity with visible timer | Missing booster coin price and unsupported badge designs are not inferred |
| Normal board | Dart button, 21/26/25/24 moves, 2/0/0/3 darts; fully decoded reference goal readouts and 39/57/78/81/82/82 localized cells | Recognized patches cover only visible known pieces; new art/digits or unclear goal slots fail closed |
| Armed board | Explicit dart overlay; actual normal/armed pairs re-localized all 39 and 81 recognized cells with preserved prior confirmed goals and darts | Overlay hides counters; no independent armed-only goal readout, no stale reuse after mismatch |
| Rainbow Blast coin popup | Distinct item title, coin glyph, 900 price; balance decoded | Purchase still needs matching prior engine quote |
| Darts coin popup | Distinct item title, coin glyph, 3900 price | Balance not reliably decoded from this screenshot; cannot prove exhausted stock from popup alone |
| Continue / out of moves | Distinct title, coin glyph, 900 price, balance decoded | Positive +5/Continue paid modal implies out of moves in the supplied example; engine still validates purchase and balance |
| Victory | Gold star, localized title and Tap to Continue | No evidence of subsequent reward or home transition |
| App picker | UNKNOWN | No gestures; wrong or unknown package also blocked by dispatch policy |

The latest optional JUnit replay passed 9 tests in 6.893 s JVM wall time, including 16 full screenshots and six separate cropped fish artwork references. The optional JUnit replay test is `WgVisionReplayTest`. Set `WG_REPLAY_DIR` to an authorized local folder with `prep.jpg`, `board.jpg`, `armed.jpg`, `rainbow.jpg`, `darts.jpg`, `continue.jpg`, `victory.jpg`, `prep-unlimited.jpg`, `prep-selected.jpg`, `home.jpg`, `board-goals-26.jpg`, `board-goals-25.jpg`, `board-goals-24.jpg`, `armed-goals.jpg`, `fish-locked.jpg`, `fish-closed.jpg`, `fish-open.jpg`, `fish-loose.jpg`, `board-goals-23.jpg`, `board-goals-22.jpg`, `fish-packet-open.jpg`, `fish-individual.jpg`. It runs positive scene assertions, two-frame stability/reset, detected point containment, known board counters and coin prices. The test is skipped if screenshots are not provided. These are reference-fit checks, not independent accuracy estimates, not a physical Android/Redfinger test, and not proof of closed-loop continuous wins.

## Booster state details

Blue tile + matched owned numeric badge means zero-cost selection. Green tile + matched checkmark means selected. The center green Rainbow Blast tile must additionally exhibit a matched infinity badge and blue timer component before it is treated as already selected. The timer's exact changing digits are not part of the stored fingerprint. Green alone, an unknown glyph, or an unverified coin price conveys neither selection nor purchase authorization.

The first real reference yields selected set 2 and owned map 1=0, 3=0; the second real reference yields selected set 1,2,3 with no pending price. The private test uses a synthetic intermediate assembled from the two reference images and proves the planner taps only the first and third tiles, then Play; the masked-badge negative test proves green color alone is insufficient. These are not physical gestures.

## Home button checks

The detector requires a lower-right red rounded triangular component, its gold-rim evidence, a readable positive level number, and separate top HUD star and coin components. No garden imagery or fixed level value is included in the fingerprint. The actual reference decoded level 19002 and detected normalized START bounds x 0.84583–0.92083, y 0.82282–0.92793. The private synthetic garden-blanking test retained exactly the same bounds/level; the number-removal decoy emitted no START. Copying the captured zero glyph over the last digit produced a synthetic level 19000, which decoded successfully with the same bounds. These are controlled image variations, not additional live screenshots or device actions.

## Board goal, inventory and armed-state checks

The goal reader locates the left HUD component and independently localizes recognized target artwork within it. It decodes isolated count glyphs; only a positively identified green completion check gives zero. It rejects an incomplete result if any unmatched artwork or unknown count remains; a missing goal must never be treated as complete. A positive green plus on the actual dart button gives zero stock, while positive blue numeric badges give observed stock. The generalized board detector no longer requires the previous board's teal rack.

| Real reference | Moves | Darts | Goal counts | Localized cells |
|---|---:|---:|---|---:|
| Original board | 21 | 2 | rainbow 16, ice 36, bow 20 | 39 |
| New board (first) | 26 | 0 | box 10, owl 60, bone 10, fish 12 | 57 |
| New board (second) | 25 | 0 | box 10, owl 54, bone checked / 0, fish 12 | 78 |
| New board (third) | 24 | 3 | box 10, owl 47, bone checked / 0, fish 12 | 81 |
| Open released packet | 23 | 3 | box 10, owl 47, bone checked / 0, fish 12 | 82 |
| Separated fish | 22 | 3 | box 10, owl 47, bone checked / 0, fish 12 | 82 |

The supplied new armed frame independently matches the Darts overlay and all 81 previously recognized cell patches from the immediately preceding stable normal reference, with current localized bounds; the original pair similarly re-localizes all 39. Neither hidden counters nor stale tap coordinates are guessed. Armed-only and mismatched-prior cases must not authorize a goal action.

User-confirmed artwork associations: red owl house to owl; purple lower-right drawers to box; blue closed/open fish container art to fish. Fish container stages are matched using whole-object visual fingerprints on the measured board lattice: locked orange sides (ordinal 5), closed lid without locks (ordinal 4), open crate with two packs (ordinal 3), released sealed packet (legacy label fish_loose, ordinal 2), released opened packet showing two fish (ordinal 1), and individually released fish (ordinal 0). The ordinal is stored in obstacleLayers solely as stage order, not a claim about the number of required hits. A detected 2×2 crate, 1×2 packet, or 1×1 individual fish emits one actual matched row-local point per occupied row rather than multiple guesses on the same row. The actual first new board contains 3 locked crates (6 row representatives); the second contains one locked, one closed and one open crate (2 representatives each); the third contains one closed, one open crate and two loose packs (2, 2 and 4 representatives respectively). The 23-move reference contains the newly recognized opened packet (2 row representatives), and the 22-move reference contains two separate individual fish (one anchor each). The left fish count remains 12 in both despite the visible stage transitions: no fish collection is inferred. All six isolated user-provided artwork crops were correctly classified and solid-color negatives rejected. Purple locked upper artwork remains an unmapped label; no bone association was invented. Left HUD decreases/checks are evidence of goal progress, not a guarantee that a particular blocker was collected. These are reference-fit replays of provided images, not evidence that a real gesture caused the displayed changes. Synthetic negative cases mask the tick, unknown goal art or dart plus; none may fabricate completion/stock.

## Generic board visual discovery

Unknown artwork does not require a hand-authored name. A measured free lattice slot with an actual compact foreground component may receive a deterministic anonymous visual fingerprint (visual_ plus 12 lowercase hex digits). Only positive evidence of nonordinary structure (filled-corner compact rectangle, or separated saturated hues including blue/cyan), after a broad ordinary-fruit similarity veto, yields obstacle_ plus 12 hex digits. Fingerprints have bounded geometry confidence, no target IDs, and retain no raw pixels. Actual reference unknowns remained visual_ only; the positive obstacle_ example is a controlled synthetic rectangle, and the same-color curved decoy is rejected as an obstacle. The planner can use positively identified nonordinary objects as a limited fallback; passive visual fingerprints never authorize an arbitrary tap. Learned associations require verified left-HUD before/after evidence and are weak ranking hints.

This does not establish general recognition of unseen left-HUD goal artwork. Unknown or incomplete goal readouts still fail closed, rather than invent a target identity or count. No new independent unknown-HUD example was supplied to validate a generic goal-icon reader.

## Unsupported / safe pause
Generalization to unseen target art, complete board coverage, real action outcomes, defeat, reward and real-money dialogs lack enough independent positive visual references. Unsupported or visually ambiguous dialogs emit UNKNOWN; known Play billing packages are marked PAYMENT and never have a tap target. No real-money payment, purchase or device gesture was executed during these local replays. The system must be validated in the intended game environment using current captures before use.
