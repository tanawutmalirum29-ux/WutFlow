# WB phase status

Status at first implementation: audit and data contract established, Phase 1 read-only capture and calibration source implemented; pure JVM and actual static replay tested. Real device evidence not yet available. Do not label any phase Verified until its explicit gate passes.

| Phase | Status | Evidence/gap |
|---|---|---|
| 0 | Implemented | exact main audit, roadmap, v1 data contract and JSON Schema Draft 2020-12 checked, test plan |
| 1 | Tested (JVM + static replay only) | shared read-only capture, window guards, grayscale stability and high-resolution board proposal, manual calibration preview/profile, opt-in private recording; 13/13 JVM tests including private static replay, actual Android/Redfinger capture and resource gate not verified |
| 2–14 | Not Started | gated on real evidence and later PRs |

No real gameplay, dataset, simulator validation, trained model, benchmark, paid service, or production APK is claimed.

Synchronization: merged current main `1300d0ac231b272253576a25f7a930f9009d8851` (WP #178) into draft only, preserving WP 1.1.9 release notes and bumping WB candidate to 1.1.10 / code 130. Prior head `21cbda9` full Android JVM/instrumentation compile and lint passed; exact resync CI pending. Device workflow farm failed at SDK archive unpack before emulator; capture/pool/recording/overlay had passed, profiles still running at resync. No Redfinger live verification.

Latest synchronization: prior exact draft `83b5c294bf36967fe4b3523487e7038b5cda9844` passed both Android APK workflow 53032215634 and independent device workflow 53032215704. Owner subsequently authorized #177 only. Main advanced to `3072ddefbcb8c1d37087292a03ec963e91428c53` (WP #180, 1.1.10/code 130); preserved existing WP changes and bumped WB candidate to 1.1.11/code 131. Fresh exact-head CI pending before merge; no real WB Redfinger capture or long-run gate claim.


1.2.1 correction: user-provided Redfinger screenshots established live capture/board proposal in 1.1.11, but the modal blocked game visibility and partial tray could not complete calibration. This candidate reduces the UI and adds conservative automatic region geometry; corrected live-device acceptance remains pending. Private screenshots are not committed.
