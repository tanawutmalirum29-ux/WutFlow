# WP Live Physics Lab — สมุดส่งต่องาน

แผนหลัก: [WP_LIVE_PHYSICS_LAB_TH.md](WP_LIVE_PHYSICS_LAB_TH.md)

## สถานะปัจจุบัน
- **Phase 01–04 รวมอยู่ใน PR เปิดเดียว** [#225](https://github.com/tanawutmalirum29-ux/WutFlow/pull/225); มี commits ของ [#224](https://github.com/tanawutmalirum29-ux/WutFlow/pull/224) และ [แผน #223](https://github.com/tanawutmalirum29-ux/WutFlow/pull/223) ครบ. รวม #226 และ #227 พร้อมเชื่อม controller และ replay; ยังไม่เข้า main. เก็บสาขาเดิมไว้เป็นฐานอ้างอิง
- อ่าน [ทะเบียนและสัญญาโปรไฟล์](WP_PHYSICS_PARAMETERS_TH.md) ก่อนรับช่วง ตรวจ main และ PR ล่าสุดทั้งสอง repo อีกครั้ง

| Phase | Status | PR / branch / commit | ข้อจำกัด |
|---|---|---|---|
| 01 | PR OPEN (รวมใน #225) | [#225](https://github.com/tanawutmalirum29-ux/WutFlow/pull/225) · จาก feat/wp-live-lab-p01 · a151937 | ยังไม่ทดสอบเครื่องจริง |
| 02 | PR OPEN | [#225](https://github.com/tanawutmalirum29-ux/WutFlow/pull/225) · feat/wp-live-lab-p02 · a430d25 | Local Lab เท่านั้น; รอ Android CI/เครื่องจริง |
| 03 | PR OPEN (รวมใน #225) | [#226](https://github.com/tanawutmalirum29-ux/WutFlow/pull/226) · cdccb69 | replay และ journal |
| 04 | PR OPEN (รวมใน #225) | [#227](https://github.com/tanawutmalirum29-ux/WutFlow/pull/227) · 814d1d6 | Android bridge ต้องทดสอบกับ Host จริง |
| 05 | TODO | — | ต้องต่อจาก 04; ทำใน WutBrowser |
| 06 | TODO | — | ต้องต่อจาก 05 |
| 07 | TODO | — | ตรวจจริงทั้งสอง repo |

## ส่งต่อ Phase 01

- WutFlow main `f0701825cc61e266f7366a0a4f2476f96fe2fddd` รุ่นเผยแพร่ v1.4.7 สาขานี้เริ่มจาก #223 `e0e3dd95b2fda5a53fb8a48cbd25d49c47242072` เป้า PR คือ main โค้ดและชุดทดสอบที่ `a1519376945add776cd23df4ffdae5dc69b392d8` หลังจากนั้นเป็นบันทึกส่งต่อ ดู HEAD ล่าสุดจาก #224
- Wut-Browser main `afcc8207349ec879164054e5b60f4bda883c68d3` รุ่นเผยแพร่ v0.6.9 มี [#66](https://github.com/thanawutmalirum29-creator/Wut-Browser/pull/66) `7d149a42d1371bc3073a9f80af2d4bd12726e35d` เฟสนี้ไม่มี dependency ด้าน runtime และไม่ได้แก้ repo คู่
- เพิ่ม PoolPhysicsParameters, PoolPhysicsProfile และทดสอบ PoolPhysicsProfileTest, PoolRemoteStoreTest เชื่อม PoolStore, Model, PoolPhysics และทางคำนวณ WP ตามทะเบียน ปรับเลขเสนอใน app/build.gradle.kts เป็น 1.4.8 (172) และอัปเดต README กับ docs/releases/1.4.8.md
- schema 1 / wp-play-v1 อ่าน 31 ID ใน 11 กลุ่ม แก้ได้ 10 ค่า รวม 5 ค่านอก signed model ค่าอื่น RO ฐาน v3 เดิมไม่ต้องย้ายตาราง แถว wp-live-experiment แยกส่วนตัว สลับกลับด้วย reset หรือเปิด Lab ใหม่ ข้อมูลไม่เข้ากันจะไม่ถูกเปิดใช้
- ผลตรวจในเครื่อง Gradle 9.9.4 และ JDK 21 ผ่าน :app:testDebugUnitTest 176/176 (14 คลาส ได้แก่ PoolPhysicsProfile, PoolCore, PoolExpert, PoolPreview, PoolBank, PoolRoll, PoolMouths, PoolStroke, PoolRelease, PoolKickForecast, PoolAutoPlay, PoolCut, GridLab, SoloPractice ลงท้ายด้วย Test) และ :app:compileDebugAndroidTestKotlin ผ่านแยกอีก 1/1 ด้วย -I tools/wp_lab_host.gradle บน Robolectric API 35 กรณี PoolRemoteStoreTest.liveProfileRestartsInactiveAndCannotOverwriteOrFollowAnotherModel ตรวจทะเบียน 31 ID และ git diff --check ผ่าน
- ไม่ได้รัน lint, ชุดเต็ม, emulator หรือเครื่องจริง เกมจริง/Redfinger **NOT TESTED** ไม่รอ CI ไม่มี merge ไม่มี APK หรือการแก้ signed model/channel
- รับช่วง Phase 02 จาก main หลังรวม หรือหัว #224 เมื่อเจ้าของสั่งให้ต่อก่อน จัด UI และ cache ตามแผน ใช้ PoolParameter.entries และ lab.snapshot() หนึ่งครั้งต่องาน ส่ง model ทั้งชุด ห้ามลดเหลือเพียง model.k หรือนำค่าทดลองไปเขียน current

## ส่งต่อ Phase 02

- ต่อจาก #224 HEAD 0d535f325fb2def8559e527c438949247c29f9d1. สาขา feat/wp-live-lab-p02, candidate 1.4.9 (173). Phase 03/04 ทำพร้อมกันจาก #224 ตามเจ้าของสั่ง; ผู้รวมต้องรักษางานทั้งสามเฟส. ไม่รวม main หรือเผยแพร่ APK เอง
- [คู่มือ/จุดเชื่อม](WP_LIVE_LAB_LOCAL_TH.md): Local Lab UI, input จาก FocusFrame ที่ยืนยันด้วยแถบแรงซ้าย, A/B preview แยกจาก normal tracker/recording, save/reset/undo/redo และภาพพัก. ไม่เปลี่ยน signed model; 10 writable/31 IDs ตาม Phase 01. ขยาย 21 read-only เป็นค่าที่เชื่อมสูตรและมีการทดสอบจริงใน Phase 01B/งานเพิ่มเติมก่อนจูนครบทุกกลุ่ม
- pure core PoolLivePreview.kt มี PoolLiveEdits / LivePreviewInput / PoolLivePreview; ใช้ interface นี้ต่อกับ Phase 03/04 โดยไม่จำลอง ACK หรืออ้างผลจริง; UI ใน PoolLiveLabPanel.kt, จุดเปิดหน้าใน PoolPanel.kt, focusability ใน FloatingOverlayService.kt. Phase 03/04 แยกไฟล์และใช้ controller interface ภายหลัง
- Host JVM 22/22 ผ่านจาก 3 คลาส (4 tests ใหม่) และ compile UI ใหม่ด้วย Kotlin compiler/Android API jar + resource stub ผ่าน. ไม่ได้รัน Gradle Android เต็ม/lint/API 35/37/Redfinger; ไม่ได้ทดสอบ UI จริง. ไม่มีภาพคลิปผู้ใช้เพิ่มใน Git; ผลก่อน/หลังเป็น unit fixture ไม่ใช่ประสิทธิภาพเกมจริง

## ตรวจ CI และรวม PR 01–02 (2 ม.ค.)

เจ้าของให้เก็บแผนและทั้งสองเฟสใน PR #225 เดียว ไม่ใช่รวม main. ตรวจ ancestry แล้วพบ #223 และ #224 ครบใน branch ของ #225. รักษาสาขาเดิมไว้สำหรับเฟสอื่น. Android APK CI ของ Phase 02 ก่อนแก้ผ่าน; pool/API 35 ใน Phase 01 รายงาน OK (6 tests) ครบทั้งหก แต่สคริปต์ CI คาดข้อความ OK (5 tests) จึงแดง. ปรับ .github/scripts/device-case.sh ให้ตรวจจำนวนที่ runner ประกาศตรงกับจำนวนผ่านจริงและผลสำเร็จรายกรณี ไม่ลดการตรวจ ไม่มองข้าม failed/skipped. ทวน log จริง 6/6 ผ่าน และจงใจเปลี่ยนจำนวน/ขาดหนึ่งผลถูกปฏิเสธ. รอ CI ใหม่ ไม่อ้างผ่านจนมีผลจริง.

## ส่งต่อ Phase 03 (คู่ขนานกับ Phase 02)

- ฐาน #224 HEAD `0d535f325fb2def8559e527c438949247c29f9d1`; main ที่ตรวจ `f0701825cc61e266f7366a0a4f2476f96fe2fddd`. PR เป้า main, สาขา `feat/wp-live-lab-p03` ไม่แตะ Phase 02; ดู HEAD/PR ที่เปิดจากสาขานี้. WutBrowser main `afcc8207349ec879164054e5b60f4bda883c68d3`, PR #66 ยังเปิด ไม่แก้ repo คู่.
- [สัญญา replay/report](WP_LIVE_LAB_PHASE03_TH.md): frozen stationary forecast, A/B ผ่าน integrator เดิม, gap/partial evidence, matched-only comparison, group stats, private SQLite journal, versioned local index/report. เพิ่ม PoolShotReplayInput, PoolShotComparison, เชื่อม PoolForecast, PoolTracker, PoolStore, WpShotTrace. ทดสอบ PoolShotComparisonTest และเพิ่ม PoolShotReplayStoreTest สำหรับ Android.
- Phase 02 ใช้ frozen input กับ profile ที่ตรง model และส่ง appCode/shot ID/elapsed frame ID. UI ไม่อยู่ใน PR นี้. รวม Phase 01/02 ก่อนเปิดการเข้าถึง replay จากเมนู; Phase 04 ต้องเรียก read-only API บน worker หลังยืนยัน pairing/capability/revision, ไม่เปิด raw path หรือคำสั่งยิง. Legacy ไม่มี frozen input ให้แสดงสถานะ missing; study/grid ต้องเชื่อม journal ของตนหากจะเก็บเพิ่มแบบ opt-in.
- ผลทดสอบเฉพาะในเครื่อง: JDK 21 / Kotlin JVM compiler, JUnit **107/107 ผ่าน** จาก 11 คลาส (PoolShotComparison, PoolPhysicsProfile, PoolMouths, PoolKickForecast, PoolReplayBank, PoolPreview, PoolRest, PoolContinuity, PoolSpinDrag, PoolRoll, PoolContact ลงท้ายด้วย Test), รวม 7 tests ใหม่, deterministic replay, A/B/no outcome leakage, matched IDs, missing/gaps, invalid input, split/duplicate, privacy. Compile ซอร์ส PoolStore และ dependencies ด้วย Android API 35 android-all + host declarations สำหรับ BuildConfig/Game/studyFreeBytes ผ่าน (ไม่ใช่ Gradle Build). `git diff --check` ผ่าน; ไม่ได้รัน full Gradle Build/lint หรือ Android instrumentation ในเครื่องนี้.
- หมายเหตุ: การแสดงผลปกติเดิม, ทะเบียน Phase 01, versionName/code ของฐาน, release/signing ไม่เปลี่ยน. Android CI, SQLite instrumentation และเกมจริง/Redfinger ยังไม่ยืนยัน. ไม่รอ CI, ไม่ merge หรือเผยแพร่ APK. การเปรียบเทียบความแม่นจากช็อตจริงยังไม่ได้ทำ; tests เป็น contract/regression เท่านั้น.

## ส่งต่อ Phase 04

- ฐาน: #224 `0d535f325fb2def8559e527c438949247c29f9d1`, main `f0701825fcc61e266f7366a0a4f2476f96fe2fddd`; branch `feat/wp-live-lab-p04`, [PR #227](https://github.com/tanawutmalirum29-ux/WutFlow/pull/227) เทียบ main; implementation commit `c99d9f01c5790551b433a61ee2c0bbed30d64bc8` (dependency #224 ต้องรวมก่อนหรือ resolve ตามลำดับ). Phase 02/03 พัฒนาขนานกัน ไม่แก้ UI / replay ของสองเฟส.
- ทำ: explicit Android Binder IPC, owner consent READ/EXPERIMENT + notification stop, UID/package/cert pin และ live peer lease; JSON strict version/game/session/device/request/revision/expiry, atomic registry validation, real ACK, cancellation, anti-replay/reconnect. เพิ่ม monotonic command revision แยก profile revision; ไม่เปลี่ยน format signed model/ค่าปกติ.
- ไฟล์: `pool/bridge/*`, AndroidManifest, PoolPhysicsProfile, WpCommandBridgeTest, WpCommandServiceTest และ [สัญญา Phase 04](WP_COMMAND_BRIDGE_TH.md) รวมรายละเอียด Parcel/lease/scope/errors/ขั้นตอนผู้รวมงาน.
- ผลทดสอบ: Kotlin 2.2.21 CLI (Android API35 android-all, org.json, JUnit 4.13.2) คอมไพล์ source WP ที่เกี่ยวข้องรวม Binder/Activity; รัน WpCommandBridgeTest 8 + PoolPhysicsProfileTest 7 = 15/15. ใช้ฟังก์ชัน sha256 ที่คัดจาก Embedding.kt โดยตรงใน harness แยก (ไม่แก้ source). Gradle wrapper ผ่านเครือข่ายไม่สำเร็จ จึงยังไม่ได้รัน full Android build, lint, instrumentation WpCommandServiceTest หรือ CI. ไม่ใช่หลักฐานทดสอบ Binder ข้าม process จริง.
- ข้อจำกัด: app เดิมยังไม่มี lease callback; Phase05 ต้อง bind จาก Host ทางการและตรวจ PeerGrants ที่ยัง active ทุกครั้ง. Phase02 ต้อง install live controller เดียวจาก session จริง + persistence; Phase03 ต้องให้ extension snapshot/replay/compare จริง ไม่พร้อมคืน NOT_READY. ไม่ได้ทดสอบ Android/Redfinger จริง; ไม่ merge main, ไม่สร้าง APK และไม่รอ CI. ใช้ version ของฐาน Phase01 (1.4.8/172) ไม่แย่ง version เฟสอื่น.
- ขั้นต่อไป: ผู้รวมงานเชื่อม 02/03 ตาม contract, ให้ Phase05 ทำ lease + consent + relay ที่เข้ารหัสเดิม แล้วทดสอบ paired host และ receiver จริง รวม revoke/disconnect/ACK ที่สูญหายและ concurrent local/remote.

## รวมระบบ Phase 01–04 (PR #225)
- รวม commit ของ #226 cdccb69 และ #227 814d1d6 ตามคำสั่งเจ้าของ. รุ่นเสนอ 1.4.9 (173) คงเลขเดิม; ยังไม่เผยแพร่. ปรับ seam ให้ PoolLiveEdits และ PoolLabCommandController ใช้ PoolLiveLab เดียวกันจริง เปิด Local Lab แล้ว install, ปิดแล้ว revoke/uninstall. คำสั่ง remote setParameters ตรง ไม่ผ่านภาพ, token เดียวกับ local undo/reset/save.
- WpCombinedLabExtension ส่งผล preview/freeze ของภาพจริง, replayShot worker จาก private SQLite และ getComparison ที่อ่านผลจริง/รายชื่อช็อต. NOT_READY/BUSY ตามสถานะ, คุม expiry/session/revision และยกเลิกผลค้างเมื่อ stop; จำกัด Binder reply และระบุ traceOmitted เมื่อเกิน. อ่านรายละเอียดที่ WP_COMMAND_BRIDGE_TH.md. Phase 05 ต้องทำ external UI / Host lease ใน repo WutBrowser; ฝั่งนี้ไม่มีการอนุญาตยิงหรือ gesture remote ผ่าน API.
- ทดสอบ Kotlin CLI/JVM แบบรวม 39/39 จาก 6 คลาส (PoolLivePreview, PoolPhysicsProfile, PoolPreview, PoolShotComparison, WpCommandBridge, WpCombinedLab); compile Binder/UI กับ Android API jar และ resource/host declarations ผ่าน. นี่คือ host checks ไม่ใช่ Android instrumentation หรือ Redfinger. เพิ่ม poolShotReplayStore และ wpCommandService เป็น case ที่เรียกจาก device-case.sh ได้; workflow matrix ยังไม่เรียกสอง case นี้ (สิทธิ์แก้ workflow ไม่พร้อม). ใช้ทดสอบแยกบน Android ต่อไป.
- CI ก่อนรวม: APK ผ่าน, remote store ผ่าน 6/6 และตัวตรวจ count ใหม่ผ่าน; poolObservation แดงเพราะ UI test ค้น accessibility label เก่า “WP ช่วยเล็ง” ซึ่งถูกเปลี่ยนใน #222 เป็นสองปุ่ม. แก้ selector ให้ตรวจปุ่ม manual/auto ปัจจุบันพร้อมรักษาการตรวจ drag/active capture; รอ CI ใหม่ ไม่อ้างผ่านเครื่องจริง.
- Phase 05 API contract: เปิด Local Lab ก่อน consent หนึ่งครั้ง, จากนั้นย่อได้; WutBrowser ส่ง JSON ผ่าน signed host/lease โดยไม่ต้องกดภาพ. ไม่มี login ใหม่. หลังแก้ค่า ACK จาก profile revision, preview/replay ให้ poll ด้วย requestId ใหม่; ดู contract. ค่าที่แก้ได้ยัง 10/31, ขยาย 21 ค่า read-only ด้วยหลักฐานและการทดสอบภายหลัง (Phase 01B).
- ไม่รวม main/ออก APK. งานพร้อมส่งต่อเฟส 05.

## Audit โค้ดร่วมหลังรวม
[รายงานตรวจ Phase 01–04](WP_LIVE_LAB_AUDIT_TH.md): commit รวมก่อนตรวจ CI APK และ device 6/6 ผ่าน; แก้ freshness ของ live snapshot, reset origin, ความทนทานของ private sidecar และ IDs ใน replay ACK. Host 149 tests ผ่าน (41+108 ไม่ซ้ำ); ทวน tracker/bridge อีกครั้งผ่าน. CI หลัง audit ยังรัน; ยังไม่ทดสอบ WutBrowser Host/Redfinger จริง. ทำ Phase 05 จาก HEAD ล่าสุดของ #225.

## แบบฟอร์มอัปเดตก่อนจบเซสชัน

```text
Phase:
Status: TODO / WIP / PR OPEN / VERIFIED / BLOCKED
Repository:
Base ref + SHA:
Branch / HEAD SHA:
PR URL (ต้องเปิดไว้):
Cross-repo dependency PR/SHA:
Done:
Files changed:
Pending / exact next step:
Tests run + exact result:
Tests not run / CI status at handoff:
Real game / Redfinger evidence (or NOT TESTED):
Profile/schema version + migration notes:
Known limitations / rollback:
```

อัปเดตไฟล์นี้ใน branch เฟสที่ทำจริง (ถ้าทำงานต่าง repo ฝาก reference และผลในบันทึก PR พร้อมอัปเดตที่นี่เมื่อทำได้). หากเหลือโควตาน้อย ให้ commit/push จุดที่ปลอดภัยและบันทึก WIP ก่อนหยุด; ไม่ซ่อนข้อมูลค้าง ไม่ทำต่อเฟสใหม่และไม่รอ CI โดยไม่จำเป็น. เปิด PR หรืออัปเดต PR ที่มีอยู่ แล้วจบงาน. ห้ามใส่ความลับหรือภาพผู้ใช้ในบันทึก.

## Phase 05 — WutBrowser external Lab
- PR #67: https://github.com/thanawutmalirum29-creator/Wut-Browser/pull/67 ; commit 4ea7e2bfe516692c1b5980b11d821b1ea9b407f8.
- เพิ่ม Relay Binder ที่ตรวจ signer/paired lease และ local consent, web/Desktop/Android receiver ที่กรอกเลขตรงได้และดูภาพแยกจากคำสั่ง, fullscreen, preview/replay, revision ACK; คง 10/31 writable ตาม schema. FLAG_SECURE ในหน้าขอสิทธิ์ และ host หยุดการส่งภาพ/รับ input ระหว่าง consent.
- ผู้ใช้สั่งข้ามทดสอบ Phase05; ยังไม่ได้ build, ไม่ยืนยันอุปกรณ์จริง. PR นี้และ WutBrowser #67 รอรวมและออกแพ็กคู่กัน; WutBrowser 0.7.0 เดิมกำลังเผยแพร่จาก main จึงไม่ทับเลขรุ่นหรืองานเดิม.
- Phase05B บันทึก MP4 จาก Android host โดยตรง ไม่ใช้ FPS ภาพแชร์: แผนใน WutBrowser docs/WP_LIVE_LAB_PHASE05_TH.md. ยังไม่ได้ implement.
