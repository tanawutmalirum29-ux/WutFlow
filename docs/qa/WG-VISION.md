# WG visual recognition QA

## Implementation
The WG detector works on the captured ARGB frame, without an external vision service. It extracts color-connected components, compares compact UI-only raster fingerprints from the supplied reference images, performs restricted numeric glyph recognition, and validates two consecutive observations. Control points and bounds derive from detected current-frame components and localized templates, not a fixed pixel coordinate table. ROI relationships narrow searches. The model is a conservative, reference-trained local computer-vision classifier, not a general OCR/AI model.

Only the compact button/title/icon and isolated digit fingerprints are included in the code; the original reference screenshots and personal UI details are not stored in the repository. Board recognition is currently limited to observed repeated pieces and lattice geometry. Armed mode only carries prior confirmed board metadata if all prior cell visual patches match current-frame pixels; otherwise the engine must pause. It retains a bounded downsampled frame rather than the original capture.

## Actual screenshot replay
Seven distinct positive reference scenes and a separately supplied app-picker screenshot were replayed in the JVM. A duplicated screenshot supplied with the initial set is not independent evidence.

| Scene | Verified recognition | Limitations |
|---|---|---|
| Level prep | Three booster tiles, play button, visible owned stock for booster 1 and 3 | Selected booster state and price for a missing booster not established by reference; no inferred price |
| Normal board | Dart button, 21 moves, 2 darts, 19 red/green/yellow cells | Target counts and complete board coverage not reliable; no automatic target gesture |
| Armed board | Explicit dart overlay | Overlay hides counters; re-localization cannot authorize firing without prior confirmed goals |
| Rainbow Blast coin popup | Distinct item title, coin glyph, 900 price; balance decoded | Purchase still needs matching prior engine quote |
| Darts coin popup | Distinct item title, coin glyph, 3900 price | Balance not reliably decoded from this screenshot; cannot prove exhausted stock from popup alone |
| Continue / out of moves | Distinct title, coin glyph, 900 price, balance decoded | Positive +5/Continue paid modal implies out of moves in the supplied example; engine still validates purchase and balance |
| Victory | Gold star, localized title and Tap to Continue | No evidence of subsequent reward or home transition |
| App picker | UNKNOWN | No gestures; wrong or unknown package also blocked by dispatch policy |

The final optional JUnit replay passed all seven positive samples (one test containing seven subcases, 3.995 s JVM wall time). The optional JUnit replay test is `WgVisionReplayTest`. Set `WG_REPLAY_DIR` to an authorized local folder with `prep.jpg`, `board.jpg`, `armed.jpg`, `rainbow.jpg`, `darts.jpg`, `continue.jpg`, `victory.jpg`. It runs positive scene assertions, two-frame stability/reset, detected point containment, known board counters and coin prices. The test is skipped if screenshots are not provided. These are reference-fit checks, not independent accuracy estimates, not a physical Android/Redfinger test, and not proof of closed-loop continuous wins.

## Unsupported / safe pause
Home, selected booster, target/move transitions, complete target/icon inventory, defeat, reward and real-money dialogs lack enough independent positive visual references. Unsupported or visually ambiguous dialogs emit UNKNOWN; known Play billing packages are marked PAYMENT and never have a tap target. No real-money payment, purchase or device gesture was executed during these local replays. The system must be validated in the intended game environment using current captures before use.
