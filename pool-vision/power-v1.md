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
