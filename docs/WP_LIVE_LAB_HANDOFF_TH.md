# WP Live Physics Lab — สมุดส่งต่องาน

แผนหลัก: [WP_LIVE_PHYSICS_LAB_TH.md](WP_LIVE_PHYSICS_LAB_TH.md)

## สถานะปัจจุบัน
- **Phase 01 PR OPEN** [#224](https://github.com/tanawutmalirum29-ux/WutFlow/pull/224) ต่อจาก [แผน #223](https://github.com/tanawutmalirum29-ux/WutFlow/pull/223) ที่ยังเปิดอยู่ เฟสถัดไปคือ 02 เมื่อเจ้าของมอบหมาย
- อ่าน [ทะเบียนและสัญญาโปรไฟล์](WP_PHYSICS_PARAMETERS_TH.md) ก่อนรับช่วง ตรวจ main และ PR ล่าสุดทั้งสอง repo อีกครั้ง

| Phase | Status | PR / branch / commit | ข้อจำกัด |
|---|---|---|---|
| 01 | PR OPEN | [#224](https://github.com/tanawutmalirum29-ux/WutFlow/pull/224) · feat/wp-live-lab-p01 · a151937 | ยังไม่ทดสอบเครื่องจริง |
| 02 | TODO | — | ต้องต่อจาก 01 |
| 03 | TODO | — | ต้องต่อจาก 02 |
| 04 | PR OPEN | [#227](https://github.com/tanawutmalirum29-ux/WutFlow/pull/227) · feat/wp-live-lab-p04 · [สัญญา IPC](WP_COMMAND_BRIDGE_TH.md) | ฐานหัว #224; รอเชื่อมตัวจริง 02/03/05 |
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

## ส่งต่อ Phase 04

- ฐาน: #224 `0d535f325fb2def8559e527c438949247c29f9d1`, main `f0701825fcc61e266f7366a0a4f2476f96fe2fddd`; branch `feat/wp-live-lab-p04`, [PR #227](https://github.com/tanawutmalirum29-ux/WutFlow/pull/227) เทียบ main; implementation commit `c99d9f01c5790551b433a61ee2c0bbed30d64bc8` (dependency #224 ต้องรวมก่อนหรือ resolve ตามลำดับ). Phase 02/03 พัฒนาขนานกัน ไม่แก้ UI / replay ของสองเฟส.
- ทำ: explicit Android Binder IPC, owner consent READ/EXPERIMENT + notification stop, UID/package/cert pin และ live peer lease; JSON strict version/game/session/device/request/revision/expiry, atomic registry validation, real ACK, cancellation, anti-replay/reconnect. เพิ่ม monotonic command revision แยก profile revision; ไม่เปลี่ยน format signed model/ค่าปกติ.
- ไฟล์: `pool/bridge/*`, AndroidManifest, PoolPhysicsProfile, WpCommandBridgeTest, WpCommandServiceTest และ [สัญญา Phase 04](WP_COMMAND_BRIDGE_TH.md) รวมรายละเอียด Parcel/lease/scope/errors/ขั้นตอนผู้รวมงาน.
- ผลทดสอบ: Kotlin 2.2.21 CLI (Android API35 android-all, org.json, JUnit 4.13.2) คอมไพล์ source WP ที่เกี่ยวข้องรวม Binder/Activity; รัน WpCommandBridgeTest 8 + PoolPhysicsProfileTest 7 = 15/15. ใช้ฟังก์ชัน sha256 ที่คัดจาก Embedding.kt โดยตรงใน harness แยก (ไม่แก้ source). Gradle wrapper ผ่านเครือข่ายไม่สำเร็จ จึงยังไม่ได้รัน full Android build, lint, instrumentation WpCommandServiceTest หรือ CI. ไม่ใช่หลักฐานทดสอบ Binder ข้าม process จริง.
- ข้อจำกัด: app เดิมยังไม่มี lease callback; Phase05 ต้อง bind จาก Host ทางการและตรวจ PeerGrants ที่ยัง active ทุกครั้ง. Phase02 ต้อง install live controller เดียวจาก session จริง + persistence; Phase03 ต้องให้ extension snapshot/replay/compare จริง ไม่พร้อมคืน NOT_READY. ไม่ได้ทดสอบ Android/Redfinger จริง; ไม่ merge main, ไม่สร้าง APK และไม่รอ CI. ใช้ version ของฐาน Phase01 (1.4.8/172) ไม่แย่ง version เฟสอื่น.
- ขั้นต่อไป: ผู้รวมงานเชื่อม 02/03 ตาม contract, ให้ Phase05 ทำ lease + consent + relay ที่เข้ารหัสเดิม แล้วทดสอบ paired host และ receiver จริง รวม revoke/disconnect/ACK ที่สูญหายและ concurrent local/remote.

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
