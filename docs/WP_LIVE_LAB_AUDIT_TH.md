# ตรวจรับโค้ดรวม WP Live Lab Phase 01–04 (2 มกราคม 2027)

ขอบเขต: PR #225 ซึ่งรวมงาน #223/#224/#226/#227; ตรวจซอร์สและทดสอบการเชื่อมกัน ไม่ใช่การทดสอบฟิสิกส์จากช็อตเกมจริงรอบใหม่

| ส่วน | ผลตรวจ |
|---|---|
| 01 Profile | ทะเบียน 31 ID แก้ได้จริง 10 ค่า (5 หลัก + 5 ค่าชดเชย). Profile immutable, schema/range และ digest, save แยกจาก signed/active model. อีก 21 ID ยังอ่านอย่างเดียว; ต้องทำ Phase 01B เพื่อเชื่อมค่าที่เกี่ยวกับฟิสิกส์และพิสูจน์ผลทีละกลุ่ม ไม่เปิดช่วงสุ่มให้ทุกค่า |
| 02 Preview | ใช้ตัวคำนวณ PoolPreview/PoolPhysics จริงบน input A/B เดียวกัน แยกค่าทดลองจากเส้นเล่นปกติ; undo/redo/reset และ remote ใช้ state เดียวกัน |
| 03 Replay | Freeze ก่อนยิงจาก prior pull history, ไม่ป้อนผลหลังยิงกลับเป็นข้อมูลทำนาย, แยก private snapshot จาก standard report/outbox/clip, ตรวจความเข้ากันของ profile, score เฉพาะ evidence ที่ผ่าน gate และใช้ left control stop; legacy/no evidence แสดง missing/uncertain |
| 04 Bridge | Binder caller UID/package/signer ตรง WutBrowser docs/UPDATES.md (production SHA-256), owner consent/lease/revision/expiry, reject malformed/repeated/stale/unauthorized. การเปลี่ยนค่าไม่พึ่งภาพจอ; Preview/Replay คืน actual result หรือ NOT_READY. ไม่มี shell, arbitrary code execution, remote gesture/fire |

## จุดที่แก้หลังตรวจซอร์สรวม
- ภาพสดต้องหมดอายุเมื่อไม่มี frame ใหม่: เพิ่ม 1.5 วินาทีสำหรับความสดของหลักฐาน ไม่ใช่ข้อจำกัดการฝึก; หากภาพเปลี่ยนระหว่าง throttle ไม่ให้ old preview เป็นผลปัจจุบัน; freeze อนุญาตเฉพาะภาพที่มีจริงและระบุว่าพักภาพ
- reset ต้องกลับ origin ACTIVE แม้ปรับเลขทั้งหมดกลับมาเท่าค่าฐานก่อนกดคืนเดิม
- การสร้าง sidecar ถ้าสร้างไม่ได้ต้องไม่ทำการบันทึกช็อตปกติพัง และไม่เพิ่มฟิลด์ที่ผู้ตรวจ upload schema ไม่รองรับ
- Replay ACK ส่ง frameId/snapshotId จาก metadata จริง (ไม่สร้าง ID ปลอม); revision และ scope เดิมยังบังคับ

## หลักฐาน
- commit ก่อน audit 420d16b: GitHub Android APK unit/lint ผ่าน, independent device checks API 28/35 ทั้ง 6 suites ผ่าน (runs 53187785822 และ 53187785749)
- Audit host: Kotlin JVM focused 41/41 และชุด regression ฟิสิกส์เพิ่มเติม 108/108 (149 tests ไม่ซ้ำ); ทวน bridge ID assertions 2 และ tracker regression 26 เพิ่มอีกครั้งผ่าน. UI/Binder source compile ด้วย Android API jar/resource stub. การรัน host เฉพาะชุดที่รองรับไม่ใช่ full Android build
- Audit commit ใหม่ต้องรัน CI ซ้ำ; ไม่กล่าวว่าผลของ commit ก่อนเป็น CI ของ commit หลัง
- ยังไม่ได้ยืนยันสองแอปบน Redfinger/Android จริง, Phase 05 Host lease และหน้า external UI ยังต้องทำ; WutFlow ไม่รับคำสั่งจาก Host รุ่นเก่าที่ไม่รองรับ. ครบ 4 เฟสในระดับ implementation ที่ร่วมกันได้ แต่ยังไม่ใช่ระบบข้ามเครื่องที่ผ่านตรวจรับจริง. ไม่วัดอัตราแทงลงหรือความแม่นจริงใหม่จาก fixture

ไม่รวม main หรือออกรุ่นในงานตรวจนี้.
