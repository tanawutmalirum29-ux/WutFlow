# WutFlow — แผนพัฒนา
สถานะ: กำลังพัฒนาต้นแบบ 0.1.0; แยกสิ่งที่มีในซอร์สออกจากผลทดสอบจริงในรายงานแต่ละรอบ

## เป้าหมาย
แอป Android อเนกประสงค์สำหรับอ่านภาพหน้าจอ สร้าง workflow แบบไม่ใช้ AI และควบคุมการสัมผัสที่ผู้ใช้อนุญาต เน้น Hay Day เป็นโปรไฟล์แรก แต่ไม่ผูก core กับเกมใด ไม่ใช้ API เกม ไม่รูท ไม่แก้ APK ไม่ส่งภาพออกเครื่องโดยปริยาย
Hay Day ห้ามบอตตามข้อกำหนด Supercell: https://supercell.com/en/terms-of-service/ ดังนั้นโปรไฟล์เกมจริงเริ่มแบบอ่านภาพและแนะนำเท่านั้น; ทดสอบการควบคุมอัตโนมัติในฟาร์มจำลองของเรา ไม่เปิดใช้กับเกมจริงหากไม่ได้รับอนุญาต

## สถาปัตยกรรม
- Kotlin native, Android SDK, UI ภาษาไทย/อังกฤษ, package com.wutflow.app, version 0.1.0; minSdk 26 เป็นข้อเสนอเริ่มต้น
- Capture: MediaProjection + foreground service, ขอความยินยอมตาม Android แต่ละรุ่น; หยุดเมื่อสิทธิ์ถูกถอนหรือจอล็อก; ไม่บันทึกภาพโดยอัตโนมัติ
- Vision: pixel/color, ROI, template matching, multi-scale แบบจำกัดช่วง, confidence threshold; ใช้ OpenCV เฉพาะส่วนจำเป็น; OCR แบบ on-demand
- Rule engine: state machine, conditions AND/OR, wait, timeout, bounded repeat, branch, cancellation, dry-run; ไม่มีการรันโค้ด arbitrary จากโปรไฟล์นำเข้า
- Touch engine: AccessibilityService dispatchGesture สำหรับแอปที่อนุญาต, ตรวจ foreground package ก่อนทุก action, พิกัด normalized และตรวจ orientation/insets, หยุดเมื่อผู้ใช้สั่งหรือหน้าจอเปลี่ยนผิดคาด
- Flow Studio: สร้าง node จากภาพตัวอย่าง, เลือก ROI, เงื่อนไข, ลำดับ, preview, undo, validate, export/import JSON versioned
- Profile store: Room หรือไฟล์ JSON ภายในเครื่อง; แยก template และ workflow ตามแอป; ไม่มี credential เกม
- Live monitor: overlay แบบเลือกเปิด, notification หยุดฉุกเฉิน, log เหตุผล/เวลา/confidence; ไม่บันทึกข้อมูลลับ
- AI Lite: optional LiteRT INT8 MobileNetV3 Small หรือ detector nano ที่ฝึกเอง; โหลดเมื่อจำเป็น, ปิดเป็นค่าเริ่มต้น; ไม่ใช้ LLM
- Performance: latest-frame-only, reuse buffers, crop ROI, downscale, adaptive sampling, ไม่ทำงานซ้อน, หยุดเมื่อร้อน/หน่วยความจำต่ำ; ไม่ต้องใช้ cloud

## Floating UI — ฟังก์ชันหลักตั้งแต่ 0.1.0
- Android native overlay (Settings → Display over other apps), ไอคอน W ลอยเหนือแอปที่ผู้ใช้อนุญาต; เปิด/ปิดอย่างชัดเจน, ลากย้าย, เก็บขอบจอ, บันทึกตำแหน่งตามสัดส่วนจอ, ปรับขนาด/ความโปร่งใส และจัดพื้นที่สัมผัสเฉพาะหน้าต่างลอย
- แผงควบคุมลอย: เริ่ม/พัก/หยุด/ฉุกเฉิน, เลือกโปรไฟล์และชุดคำสั่ง, แสดงสถานะ/ขั้นตอน, เปิดตรวจจับภาพ, Capture, ROI, คลังภาพ, Settings, เปิดแอปหลัก/กลับแอปเป้าหมายที่ผู้ใช้เลือก; ตัวเลข CPU/RAM/FPS เป็น option เท่านั้นและแยกตัวเลขวัดจริงจากประมาณการ
- ออกแบบ state กลางให้ overlay, แอปหลัก, capture service และ Flow Studio สอดคล้องกัน ไม่จำลองสถานะว่ากำลังทำงานเมื่อไม่มี executor จริง; สิทธิ์ overlay, capture, touch เป็นคนละสิทธิ์ และถอนสิทธิ์ได้

## Screen Capture Studio
- ผู้ใช้ยืนยัน MediaProjection ต่อ session ตาม Android; foreground notification มี Stop; ปิดเมื่อจอล็อก/สิทธิ์ถูกถอน/บริการตาย, ตรวจสถานะเครื่องร้อนแล้วหยุดหรือปรับ sampling; ปิด overlay ก่อนจับภาพและแสดงกลับเมื่อเสร็จหรือหยุด/ผิดพลาด
- ภาพต้นฉบับบันทึกใน app-private storage เฉพาะเมื่อผู้ใช้สั่ง; ไม่อัปโหลดภาพออกเครื่องอัตโนมัติ ไม่เก็บ frame ทุกเฟรม; จำกัด resolution/memory, recycle และปิด ImageReader/VirtualDisplay/MediaProjection เมื่อเสร็จ
- Studio: ซูม, ลากกรอบ/crop, ตั้งชื่อวัตถุ, หมวดตามโปรไฟล์, หลายตัวอย่างต่อวัตถุ, ROI และ confidence ขั้นต่ำ, สาธิตตรวจจับพร้อม bounding box และ confidence จริง, เก็บ reference image แยกจากผลจับภาพ
- Vision แบบไม่ใช้ AI เป็นค่าเริ่มต้น: pixel/color, template matching และ ROI, scale/zoom จำกัด, unknown เมื่อไม่ผ่าน threshold และ analysis เฉพาะเมื่อจำเป็น

## Flow Studio — Visual Editor
- editor แบบ node/รายการขั้นตอน: เงื่อนไข AND/OR, รอ, ตรวจจับภาพจากคลัง, branch, loop แบบจำกัดครั้ง, timeouts, cancel; validate import JSON และแยก detection engine ออกจาก action executor
- บันทึกพิกัดสัมผัส/ท่าทาง normalized สำหรับแอปที่ได้รับอนุญาต; ตรวจ package/orientation/insets ก่อนทุก action; dry run, step-by-step, preview, undo, บันทึก/นำเข้า/ส่งออกโปรไฟล์และคำสั่ง
- ไม่เปิดการควบคุมเกมจริงโดยพลการ; ฟาร์มจำลองและแอปที่ได้รับอนุญาตเท่านั้นเป็นเป้าหมายทดสอบ touch, Hay Day เริ่ม read-only

## Hay Day first
1. เก็บภาพตัวอย่างที่ผู้ใช้อนุญาตจากหลายความละเอียด/ภาษา/ระดับ zoom; ไม่เผยแพร่ภาพเกมโดยไม่มีสิทธิ์
2. จำแนกหน้าฟาร์ม ยุ้งฉาง ไซโล เครื่องผลิต ร้านริมทาง หนังสือพิมพ์ และ dialog; unknown state ต้องหยุดหรือขอผู้ใช้
3. ตรวจพืชโตแล้ว/ยังไม่โต, เครื่องผลิตพร้อมเก็บ, สัตว์พร้อมให้อาหาร, ช่องผลิตว่าง; อ่านจำนวนสินค้าและเวลาเมื่อภาพชัด
4. Dashboard แนะนำงานตามวัตถุดิบและพื้นที่เก็บ; ผู้ใช้ยืนยันและทำในเกมเอง
5. สร้างฟาร์มจำลองด้วยภาพต้นฉบับของเรา: ปลูก/เก็บเกี่ยว, ผลิต, ให้อาหาร, ร้านค้า, รถ/เรือ; ใช้ทดสอบ workflow แบบครบวงจรและกรณีคลังเต็ม/เน็ตหลุด/หน้าต่างไม่คาดคิด
6. ไม่ซื้อของ ใช้เพชร ส่งสินค้า หรือดำเนินธุรกรรมโดยไม่ยืนยัน; ไม่พัฒนาการหลบระบบตรวจจับหรือ bypass การป้องกันเกม

## Roadmap และเกณฑ์ผ่าน
- P0: Android project + Gradle wrapper + CI, หน้าหลัก/สิทธิ์/diagnostics, simulator, Floating W และ Control Panel, prototype Capture Studio/Flow Studio; build debug APK/unit tests/lint และ signed release APK ผ่านก่อนส่งมอบรุ่น 0.1.0
- P1: ขยาย Capture Studio, vision + screenshot fixture tests, multiple templates, ROI/scale/threshold, ทดสอบไม่มี overlay ติดภาพ, ไม่สะสม frame, หยุด capture ได้ทันที
- P2: ขยาย Visual Flow Editor, rule engine + profile import/export; ทดสอบ timeout, loop limit, cancellation, invalid JSON, rotation, capture fixture integration, dry-run/step
- P3: touch engine สำหรับ simulator/แอปที่อนุญาต; ทดสอบ tap/swipe, package guard, emergency stop, permission revoke
- P4: Hay Day read-only profile + farm planner; วัด precision/recall จากภาพทดสอบที่แยกจากภาพฝึก; เป้าหมาย precision >=95% สำหรับสถานะหลัก และแสดง unknown เมื่อไม่มั่นใจ
- P5: optional OCR/AI Lite เฉพาะเมื่อวิธีธรรมดาไม่พอ; เปรียบเทียบ latency, RAM, battery ก่อนเปิดใช้
- P6: ขยายโปรไฟล์แอปทั่วไป, polish UI, accessibility, release APK, คู่มือและ changelog; signing key เก็บใน CI secrets ไม่ commit
- ทุกระยะ: lint, unit/instrumentation tests, ตรวจ diff, ไม่มี PR ค้างโดยไม่อธิบาย; ไม่อ้างว่าทดสอบเครื่องจริงถ้ายังไม่ได้ทดสอบ

## เครื่องขั้นต่ำและงบทรัพยากร
เป้าหมายเครื่องจริง Vivo V2026 (ต้องยืนยันชื่อรุ่น/Android/RAM) และ OPPO A5x (ต้องยืนยันรุ่นย่อย) โดยใช้ RAM 4GB เป็นสมมติฐานทดสอบเบื้องต้น
- default 1–2 FPS, 640x360 สำหรับ landscape, รักษา aspect ratio; OCR crop จากภาพต้นฉบับเมื่อจำเป็น
- เป้าหมาย RAM PSS เพิ่ม 50–150 MB, CPU เฉลี่ยเพิ่ม <5 percentage points ของทั้งเครื่อง, APK base <30 MB; เป็นเป้าหมายไม่ใช่ผล benchmark
- วัด baseline เกมอย่างเดียวเทียบเกม+WutFlow 30 นาทีและ soak 2 ชั่วโมง; บันทึก PSS, CPU, latency p50/p95, thermal, battery drain, dropped frames
- หากไม่ผ่าน ลด sampling/ROI/feature ก่อนเพิ่ม AI; ทดสอบจอหมุน, app switch, battery saver, Android 14+ consent, process death
- ไม่ต้องมีเซิร์ฟเวอร์หรือบัญชี WutFlow ใน MVP; ไม่สัญญาทำงานขณะจอล็อก

## เกณฑ์ตรวจรับเพิ่มเติม
- ทดสอบหน้าต่างลอยแนวตั้ง/แนวนอน จัดตำแหน่งหลังหมุนจอ, สัมผัสนอก overlay, ยุบ/ขยาย/ลาก, สลับ main/target, ถอนสิทธิ์ และ emergency stop
- ทดสอบ consent/capture/คืนหน้าต่าง, ภาพไม่มี UI ของ WutFlow ติดเข้าไป, แยก image fixture และหน้าจอจริง, crop/ROI/detection confidence และ unknown
- ตรวจ memory leak, CPU/RAM/battery และ thermal บนอุปกรณ์จริงตามแผนระยะ 30 นาที/soak; ถ้าทดสอบได้แค่ emulator ต้องระบุว่าไม่ใช่ Vivo/OPPO
- CI ต้องสร้างและทดสอบ APK จริง; [ระบบลงลายเซ็น](SIGNING.md) ใช้กุญแจ release เดิมใน Secrets, ตรวจ fingerprint + hash ทุกครั้ง

## งานถัดไป
รวมต้นแบบ P0 พร้อม Floating UI, Capture และ Flow Studio รุ่นต้นก่อน; พัฒนา P1/P2 ต่อโดยคงสถาปัตยกรรมเดิม ทดสอบทั้ง simulator และภาพ Hay Day ที่เจ้าของอนุญาตในโหมด read-only. รายงานสิ่งที่ทดสอบจริงกับข้อจำกัดอย่างแยกชัดเจน.
