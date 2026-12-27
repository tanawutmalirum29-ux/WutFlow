# WutFlow — แผนพัฒนา
สถานะ: ข้อกำหนดเบื้องต้น ยังไม่ใช่แอปที่สร้างหรือทดสอบแล้ว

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

## Hay Day first
1. เก็บภาพตัวอย่างที่ผู้ใช้อนุญาตจากหลายความละเอียด/ภาษา/ระดับ zoom; ไม่เผยแพร่ภาพเกมโดยไม่มีสิทธิ์
2. จำแนกหน้าฟาร์ม ยุ้งฉาง ไซโล เครื่องผลิต ร้านริมทาง หนังสือพิมพ์ และ dialog; unknown state ต้องหยุดหรือขอผู้ใช้
3. ตรวจพืชโตแล้ว/ยังไม่โต, เครื่องผลิตพร้อมเก็บ, สัตว์พร้อมให้อาหาร, ช่องผลิตว่าง; อ่านจำนวนสินค้าและเวลาเมื่อภาพชัด
4. Dashboard แนะนำงานตามวัตถุดิบและพื้นที่เก็บ; ผู้ใช้ยืนยันและทำในเกมเอง
5. สร้างฟาร์มจำลองด้วยภาพต้นฉบับของเรา: ปลูก/เก็บเกี่ยว, ผลิต, ให้อาหาร, ร้านค้า, รถ/เรือ; ใช้ทดสอบ workflow แบบครบวงจรและกรณีคลังเต็ม/เน็ตหลุด/หน้าต่างไม่คาดคิด
6. ไม่ซื้อของ ใช้เพชร ส่งสินค้า หรือดำเนินธุรกรรมโดยไม่ยืนยัน; ไม่พัฒนาการหลบระบบตรวจจับหรือ bypass การป้องกันเกม

## Roadmap และเกณฑ์ผ่าน
- P0: Android project + Gradle wrapper + CI, หน้าหลัก/สิทธิ์/diagnostics, simulator; build debug APK และ unit tests ผ่าน
- P1: capture + vision เบื้องต้น + screenshot fixture tests; ไม่มีการสะสม frame; หยุด capture ได้ทันที
- P2: rule engine + studio + profile import/export; ทดสอบ timeout, loop limit, cancellation, invalid JSON, rotation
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

## งานถัดไป
เริ่ม P0 ก่อน จากนั้น P1/P2 และโปรไฟล์ Hay Day แบบอ่านภาพ; ส่ง APK debug และรายงานทดสอบเมื่อ build สำเร็จจริง
