# WG visual recognition QA

## Implementation
The WG detector works on the captured ARGB frame, without an external vision service. It extracts color-connected components, compares compact UI-only raster fingerprints from the supplied reference images, performs restricted numeric glyph recognition, and validates two consecutive observations. Control points and bounds derive from detected current-frame components and localized templates, not a fixed pixel coordinate table. ROI relationships narrow searches. The model is a conservative, reference-trained local computer-vision classifier, not a general OCR/AI model.

Only the compact button/title/icon and isolated digit fingerprints are included in the code; the original reference screenshots and personal UI details are not stored in the repository. Board recognition is currently limited to observed repeated pieces and lattice geometry. Armed mode only carries prior confirmed board metadata if all prior cell visual patches match current-frame pixels; otherwise the engine must pause. It retains a bounded downsampled frame rather than the original capture.

## Actual screenshot replay
Ten positive reference screenshots across eight distinct gameplay scene types and a separately supplied app-picker screenshot were replayed in the JVM. The newest paired prep images show an active timed Rainbow Blast before and after selecting the other two boosters. The later duplicate victory JPEG is byte- and pixel-identical to the previous reference and is not independent evidence.

| Scene | Verified recognition | Limitations |
|---|---|---|
| Home | Actual lower-right red/gold level-button and dynamic OCR (19002), independent top HUD star/coin fingerprints | Only one real home screenshot; no background-art template; other skins or unsupported digits fail closed |
| Level prep | Three verified booster art tiles, play button, visible owned stock (1 and 3), selected checkmarks, and center infinity with visible timer | Missing booster coin price and unsupported badge designs are not inferred |
| Normal board | Dart button, 21 moves, 2 darts, 19 red/green/yellow cells | Target counts and complete board coverage not reliable; no automatic target gesture |
| Armed board | Explicit dart overlay | Overlay hides counters; re-localization cannot authorize firing without prior confirmed goals |
| Rainbow Blast coin popup | Distinct item title, coin glyph, 900 price; balance decoded | Purchase still needs matching prior engine quote |
| Darts coin popup | Distinct item title, coin glyph, 3900 price | Balance not reliably decoded from this screenshot; cannot prove exhausted stock from popup alone |
| Continue / out of moves | Distinct title, coin glyph, 900 price, balance decoded | Positive +5/Continue paid modal implies out of moves in the supplied example; engine still validates purchase and balance |
| Victory | Gold star, localized title and Tap to Continue | No evidence of subsequent reward or home transition |
| App picker | UNKNOWN | No gestures; wrong or unknown package also blocked by dispatch policy |

The latest optional JUnit replay passed 4 tests (including 10 real screenshot subcases) in 4.648 s JVM wall time. The optional JUnit replay test is `WgVisionReplayTest`. Set `WG_REPLAY_DIR` to an authorized local folder with `prep.jpg`, `board.jpg`, `armed.jpg`, `rainbow.jpg`, `darts.jpg`, `continue.jpg`, `victory.jpg`, `prep-unlimited.jpg`, `prep-selected.jpg`, `home.jpg`. It runs positive scene assertions, two-frame stability/reset, detected point containment, known board counters and coin prices. The test is skipped if screenshots are not provided. These are reference-fit checks, not independent accuracy estimates, not a physical Android/Redfinger test, and not proof of closed-loop continuous wins.

## Booster state details

Blue tile + matched owned numeric badge means zero-cost selection. Green tile + matched checkmark means selected. The center green Rainbow Blast tile must additionally exhibit a matched infinity badge and blue timer component before it is treated as already selected. The timer's exact changing digits are not part of the stored fingerprint. Green alone, an unknown glyph, or an unverified coin price conveys neither selection nor purchase authorization.

The first real reference yields selected set 2 and owned map 1=0, 3=0; the second real reference yields selected set 1,2,3 with no pending price. The private test uses a synthetic intermediate assembled from the two reference images and proves the planner taps only the first and third tiles, then Play; the masked-badge negative test proves green color alone is insufficient. These are not physical gestures.

## Home button checks

The detector requires a lower-right red rounded triangular component, its gold-rim evidence, a readable positive level number, and separate top HUD star and coin components. No garden imagery or fixed level value is included in the fingerprint. The actual reference decoded level 19002 and detected normalized START bounds x 0.84583–0.92083, y 0.82282–0.92793. The private synthetic garden-blanking test retained exactly the same bounds/level; the number-removal decoy emitted no START. Copying the captured zero glyph over the last digit produced a synthetic level 19000, which decoded successfully with the same bounds. These are controlled image variations, not additional live screenshots or device actions.

## Unsupported / safe pause
Target/move transitions, complete target/icon inventory, defeat, reward and real-money dialogs lack enough independent positive visual references. Unsupported or visually ambiguous dialogs emit UNKNOWN; known Play billing packages are marked PAYMENT and never have a tap target. No real-money payment, purchase or device gesture was executed during these local replays. The system must be validated in the intended game environment using current captures before use.
