# WP left power bar, optical calibration v1

Android 0.14.11 ships this reader in `PoolGauge.kt`. The signed physics channel stays unchanged. The percentages below measure the display scale. The game does not report its internal shot power, finger coordinates or intended percentage in this recording.

## Screen evidence

The input was one uninterrupted 0.14.10 / WP 1.0.2 session, 26 original 1024 × 576 screen segments, 3,814 frames over 307.497 s with median spacing 82 ms. The verifier checked each R2 part, MP4 and paired D1 trace against SHA-256, WP game/mode, frame count and presentation timestamps. The SHA-256 of concatenated lowercase MP4 hash strings in segment order, without separators, is `7b09feb57567f260c3b2517e8bcd7573cc220364117be62391740878ad0af36c`. No game pixels, raw reports or replay drawings are included here.

The 25 linked observation batches contained 28 motion records. There were 11 recorded pulls, four forecasts, zero scored endpoints and 27 uncertain tracks. The original frame metadata exposed no independent power samples. No record had a requested percentage or a WP gesture. These counts cannot establish repeatability at fixed force.

## Calibration

Only parts 9–25 were used to fit the bar. In the inspected layout the resting white tip centre was at y = 192.5 px and the sustained lower limit at y = 455.5 px. The initial shaft detector spanned 279 px. Only 263 px were traversed between these two observed positions. The final 14 saturated frames in the deep draw in part 11 still showed the tip after the shaft detector lost the wood.

For a separate pixel reference we inspected the left slot and tracked the first contiguous neutral-white band in the central five columns, accepting 3–9 rows with three or more neutral pixels per row. Neutral requires every RGB channel above 160 and spread below 55. The reference is the centre of that band relative to the two observed limits. The detector uses the live bar geometry and its colour response. It never uses the injected gesture as a label.

| Input patch in the reviewed layout | Observations for fit | Linear fit for median red, fraction p |
| --- | ---: | --- |
| x 39–43, y 210–223, tip centre below y 229 | 292 | 118.66 + 134.29 p |
| x 39–43, y 190–199, tip centre below y 205 | 315 | 117.67 + 135.70 p |

The two fits overlap. Runtime patch offsets scale with measured shaft height. The shorter patch is used only when exposed and the ordinary patch would include the tip. Both rails must be present, the tip must be unambiguous and colour and displacement must agree within 4.5 percentage points. Other layouts, lighting and skins require separate validation.

## Replay evaluation

Parts 0–8 were held out. Replaying identical MP4 frames with the original timing through the baseline and candidate JVM readers gave the following results. On this layout the reference filter requires a visible moving tip and active rails on both sides (red above 90 at x 34, y 240 and x 47, y 454). These coordinates apply only to this offline comparison.

| Metric | 0.14.10 | 0.14.11 |
| --- | ---: | ---: |
| Active reference frames | 303 | 303 |
| Shaft displacement available | 261 | 292 |
| Independent bar reading available | 0 | 252 |
| Mean absolute difference from optical reference on reported frames | unavailable | 0.39 percentage points |
| 95th percentile absolute difference | unavailable | 0.93 percentage points |

The new reader abstained on 51 active frames. Both the reference and the colour measurement observe the same bar. The agreement check selects which readings are reported. Adjacent frames are correlated. This is a single-session consistency check with no ground truth for physical force or gesture precision.

In part 3 the cue reached the striped blue ball at 8.834 s. Its subsequent centre displacement was about 16 px left and 4 px up between 8.913 and 8.992 s. With a 389 px cloth height that gives approximately 0.54 table heights/s. The replay returned 0.536 and a contact estimate at (0.286, 0.212) of cloth width and height. The two reviewed cue launch intervals in parts 15 and 17 were consistent with the logged 1.79 and 2.52 table heights/s at different pulls. These local checks do not establish complete trajectories or justify publishing new physics coefficients.

## Recording path check in 0.14.13

Two additional sessions from 0.14.11 contained seven original 1024 × 576 recordings and 400 frames. All seven MP4/trace pairs passed hash and frame timestamp checks. Their five tracked events linked to three observation batches. None of these decisions or events contained a WP power command. The monitor shown in the images was the observation monitor. The five separate simulator batches were excluded.

Using the same decoded frames, session ordering, presentation times and a 1024 × 576 test display, both revisions produced the same eligible paths for 25%, 50%, 75%, 100% and 43% on 207 of 400 frames. In the most recent segment the bar and table passed the gate on 75 of 80 frames. The idle controller generated zero commands without a button tap. This test exercises reading and planning only. It cannot measure Android gesture success or repeated shot variance.

## Release review in 0.14.15

One session on 0.14.13 contained 12 screen segments (1,715 frames at 1024 × 576) and 11 observation batches. All 23 pairs passed hash verification. Screen timestamps matched the MP4 frames. All 12 observations linked to screen decisions, including nine distinct W commands. Three events without a command were excluded from power statistics.

### Measurements logged on the device

The target was 50% on a 1280 × 720 display in the ≤100 ms frame interval group. The controller used the same start (51, 244), vertical direction, 600 ms drag and 300 ms hold. These times describe the plan. Completion callbacks arrived 935–968 ms after dispatch.

| Phase | Command in display pixels | Attempts | Verified bar readings | Mean bar | Sample SD in percentage points |
|---|---:|---:|---:|---:|---:|
| Before correction | 164 | 7 | 5 | 51.60% | 0.083 |
| Fixed correction | 159 | 2 | 1 | 49.96% | unavailable |

The app recorded three unreadable attempts. They remain excluded. The two pre-correction misses had four hold readings each but lost the cue at release. The other miss lost cue identity in the last hold frame. The single verified reading after correction does not establish lower variance. No other target, cue or display can be calibrated from this session.

The reference band described above was visible at rest at y = 192.5. Its final held centre was at 324.5 in all seven initial attempts and 320.5 in both corrected attempts. The corresponding 132 and 128 capture pixels map to 165 and 160 display pixels. In early frames the shaft had started moving before the rails brightened. Resetting the origin then understated some displacements by up to 8.26 display pixels. The reader now preserves the idle reference and checks the entire range of tip positions and colour readings in the contiguous hold. The colour reading and the displacement remain separate signals.

### Offline check on the same session

Both revisions decoded the same MP4s in order with the original timestamps and a continuous tracker. The guide is visible in the encoded video. A bright cyan stroke crossing the ivory disk sometimes split the foreground. On glossy blue cloth, neutral pixels on opposite sides can support a narrow gap. The disk still needs visible white rim and ivory support. The pale ball-in-hand halo alone cannot supply that evidence.

| Replay metric | 0.14.13 | 0.14.15 |
|---|---:|---:|
| Frames with a cue identity | 1,469 | 1,531 |
| W releases linked to a stroke | 4/9 | 9/9 |
| Complete shots eligible for endpoint scoring | 0 | 0 |

We checked all 62 added cue positions against the underlying frame crops. No prior cue frame was lost. A release matched when the recorded start of a stroke fell within 130 ms of the final visible held tip for that command. This comparison tests the vision and tracking code on the development session. Encoding changes colour values, and live tracking also filters recent guide strokes. The offline counts do not replace device measurements or represent a new set of Android gestures.

One visible contact with the green six had a replay surface estimate of (0.6772, 0.0708) in cloth coordinates. The six moved about 9 px left and 3 px up over the next two post-contact frames 82 ms apart. This agrees with the local replay speed of 0.297 table heights/s on a 389 px cloth. Unresolved identities elsewhere prevent whole-shot scoring. No replay, inferred endpoint or simulated frame was promoted to a physics training label.

## Measured rolling continuation and cushion calibration (0.14.15)

Re-reviewed the **same 23 WP pairs** directly through authenticated Cloudflare D1/R2: 12 original screen MP4s with verified chunk, movie, and trace SHA-256, plus 11 linked observation JSON reports verified against their trace digests. The observation replays' generated pictures were not used. The screen session contained 1,715 frames, 1024 × 576, and all frame presentation timestamps matched the original report. No real game pixels, private record IDs or raw reports are committed.

The previous signed physics model uses a normal cushion coefficient of .78. The new rolling continuation estimates current velocity from 8+ continuously identified positions over .56–1.10 seconds (actual sample timestamps), with a separate slow-roll drag candidate .086 table heights/s². It does not use predicted or future endpoints. It abstains on ambiguous tracks, occlusion, nearby balls, pockets, and corner/rail uncertainty. After a rail collision only the normal velocity reverses; normal and tangent have separate damping. The cue-specific rolling constants apply to the low-speed observed continuation, not the cue launch or initial slide, and do not replace the signed WP coefficient pack. Other balls continue to use the signed model for provisional bank estimates.

The three independently measured cue-ball rebounds used four samples on either side of the closest-to-rail frame, excluding the straddling frame, with slopes fitted in table-height coordinates and extrapolated to the rail time using the slow-roll drag. Normal outgoing/incoming ratios were .539, .482 and .483; tangential ratios were .861 and .654 for the oblique rebounds (near-zero tangent excluded). The rounded development coefficients are .49 and .76. Neither ratio is fitted to the final stop itself.

| Offline check, identical development session | Before rolling-rail fit | After fit |
| --- | ---: | ---: |
| Captured real frames replayed | 1,715 | 1,715 |
| Independently resolved rolling stops | 6 | 6 |
| Unresolved paths (gaps; no error score) | 5 | 5 |
| Straight stops (n=3), MAE in table heights | .005123 | .005123 |
| Cue bank stops (n=3), MAE in table heights | .148980 | .014547 |
| Approximate bank error on 389 px cloth | 58.0 px | 5.7 px |

A leave-one-rebound-out arithmetic check used the measured velocity ratios from the other two rebounds, not the excluded stop: errors .03920, .02342 and .01258 table heights (mean .02507). This is within one session, **not independent device validation**. The comparison is against the rolling continuation using the old signed rail coefficient, not a claim that all pre-shot forecasts have comparable endpoint scores: the old full-trajectory replay had zero scored endpoints. No object-ball bank calibration or spin behavior is established by these three cue rebounds. The actual-stop confirmation is independent of the predicted destination; gaps, new ball contacts or obscuration do not get scored as successes.

WP displays a provisional continuation and a stop circle only when the track is sufficiently clear; the existing action report now includes the prediction, original timestamp, rail sequence, measured stop (if available), and error. No additional button or automatic aiming. Android real-game gestures and generalization to new tables/shots remain untested.
