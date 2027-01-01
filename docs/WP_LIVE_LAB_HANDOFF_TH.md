# WP Live Physics Lab — สมุดส่งต่องาน

แผนหลัก: [WP_LIVE_PHYSICS_LAB_TH.md](WP_LIVE_PHYSICS_LAB_TH.md)

## สถานะปัจจุบัน
- แผนพร้อมให้ตรวจ; **Phase 01 ยังไม่เริ่ม**
- งานนี้เป็นเอกสารเท่านั้น ไม่มีการปรับสูตรจริง ไม่มีการเปลี่ยนเลขแอป ไม่มี APK ใหม่
- เริ่มต่อ: ตรวจ main และ PR ล่าสุดทั้ง WutFlow/Wut-Browser แล้วทำ Phase 01 เท่านั้น
- หากยังไม่รวม PR แผน ให้ใช้ branch `docs/wp-live-physics-lab` เป็นแหล่งอ่านแผน; อย่าทำงานซ้ำ

| Phase | Status | PR / branch / commit | ข้อจำกัด |
|---|---|---|---|
| 01 | TODO | — | inventory + compatibility |
| 02 | TODO | — | ต้องต่อจาก 01 |
| 03 | TODO | — | ต้องต่อจาก 02 |
| 04 | TODO | — | ต้องต่อจาก 03 |
| 05 | TODO | — | ต้องต่อจาก 04; ทำใน WutBrowser |
| 06 | TODO | — | ต้องต่อจาก 05 |
| 07 | TODO | — | ตรวจจริงทั้งสอง repo |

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
