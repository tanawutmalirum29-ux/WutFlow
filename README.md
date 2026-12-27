# WutFlow

See. Decide. Execute.

แอป Android อเนกประสงค์สำหรับสร้าง workflow จากภาพหน้าจอ โดยไม่ต้องใช้ AI เป็นหลัก ประมวลผลในเครื่อง ไม่ต้องรูท และเน้น Hay Day เป็นโปรไฟล์แรก

## Development
- Native Kotlin, package `com.wutflow.app`, version `0.1.4`
- Vision, Flow Studio, Rule Engine, Touch Engine, Profile Library, Live Monitor, optional AI Lite
- Target devices: Vivo V2026 and OPPO A5x (verify exact variants before benchmarking)
- Hay Day: read-only analysis and recommendations first; automated gestures tested in our simulator and authorized apps only.
- [แผนพัฒนาทั้งหมด / Roadmap](docs/ROADMAP.md)

## Status
**ต้นแบบ P0 / 0.1.4**: หน้าหลัก, Floating W, แผงควบคุมลอย, Capture Studio จับภาพจริงด้วยการยืนยันของ Android, คลังตัวอย่างภาพและ ROI, Flow Studio แบบมีเงื่อนไข/วนซ้ำแบบจำกัด/ทดสอบทีละขั้น, โปรไฟล์ในเครื่อง และฟาร์มจำลองแบบโต้ตอบได้. การตรวจภาพใช้ RGB template matching และไม่ส่งภาพออกนอกเครื่อง. Hay Day เป็นโหมดสังเกตและแนะนำเท่านั้น; ยังไม่ส่งคำสั่งสัมผัสไปยังเกมจริง.

- [ดาวน์โหลด APK ล่าสุดจาก Releases](https://github.com/tanawutmalirum29-ux/WutFlow/releases)
- 0.1.4: ขอสิทธิ์ MediaProjection หนึ่งครั้งต่อเซสชัน, แคปปกติ/Debug ซ้ำได้, บันทึกในแอปและ Pictures/WutFlow บน Android 10+ พร้อมปุ่มหยุด. แชร์/นำเข้าโปรไฟล์กรอบและเทมเพลตที่เลือกแบบออฟไลน์เป็น .wutflow.zip โดยไม่เขียนทับของเดิม.
- 0.1.3: Debug ตีกรอบสี่มุมบนจอจริง, อ่าน/คัดลอกพิกัดพิกเซลและสัดส่วนจอ, บันทึกกลุ่มแปลงและแนวลากแบบ preview; แคปปกติซ่อน UI และแคป Debug ติด W/กรอบ โดยแยกไฟล์ Debug ออกจากภาพสำหรับตรวจจับ. ยังไม่ส่งคำสั่งสัมผัสเกมจริง.
- 0.1.2: เพิ่มเมนูเลือกเกม → Hay Day → เก็บเกี่ยว/ปลูกข้าวตามแปลงในฟาร์มจำลองแบบหนึ่งรอบ มีหยุด/ตรวจทรัพยากรและวิเคราะห์ภาพจริงแบบอ่านอย่างเดียว; แก้ race/สถานะค้างของ overlay/capture และกรองผลตรวจจับที่ไม่ชัดเจน
- 0.1.1: แยก task ขออนุญาต MediaProjection จากหน้าหลักเมื่อกดแคปผ่าน W ลอย เพื่อกลับสู่แอปเป้าหมายก่อนแคป
- [การสร้างและเซ็น APK อัตโนมัติ](docs/SIGNING.md)
- [Android Builds ใน GitHub Actions](https://github.com/tanawutmalirum29-ux/WutFlow/actions)
- การตรวจรับต้นแบบ: Build, Lint และ Unit Test บน GitHub; [PR #1](https://github.com/tanawutmalirum29-ux/WutFlow/pull/1) เก็บหลักฐาน Android Emulator แยกจากมือถือจริง
- สถานะเครื่องจริง: ยังไม่ทดสอบ Vivo หรือ OPPO; ไม่อ้างผลวัด performance จากเครื่องจริง.
