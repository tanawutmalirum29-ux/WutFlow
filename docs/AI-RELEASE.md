# อัปเดต AI แยกจาก APK
การขอออกรุ่น AI ให้แก้ `tools/ai-release-request.json` โดยตั้งรุ่นสูงกว่า
latest-v5 (สำหรับ APK code 34+), ระบุ base_version ให้ตรงกับรุ่นล่าสุด และวางแพ็กเวกเตอร์ที่ตรวจแล้ว
พร้อม layout.json ใน tools/ai-candidates/<version> จากนั้นเปิด PR เข้า main
PR ตรวจข้อมูลโดยไม่เข้าถึงกุญแจ เมื่อรวม main แล้ว workflow Sign and publish
AI snapshot จะลงนามด้วย Secrets เดิมและตรวจความถูกต้องก่อน commit
แพ็กเต็มและ latest-v5.json พร้อมกัน ไม่มี APK ใหม่และไม่มี release ทดสอบ

Secrets ต้องใช้กุญแจเดิมที่ตรงกับ wutflow-vision/release-public-v3.der:
- WUTFLOW_VISION_V3_KEY_BASE64 (ไฟล์ PEM encode base64) หรือ
- WUTFLOW_VISION_V3_KEY_PEM (PEM เดิม)

GitHub ไม่เปิดเผยค่า secret กลับมา หากไม่ได้ตั้งไว้ต้องกู้กุญแจเดิมผ่าน
ช่องทางจัดเก็บที่ปลอดภัย ไม่ส่งกุญแจในแชต ไม่เปลี่ยน public key เพื่อให้ผ่าน
ถ้าลงนามผิดหรือ push main ชนกับงานอื่น workflow ล้มเหลวโดยไม่เปลี่ยน
รุ่นที่เปิดให้โหลด ให้ตรวจสาเหตุแล้วรันใหม่จาก main ล่าสุด

ตั้งแต่ AI 1.6.3 / APK 0.8.6 (code 31) ใช้ epoch 3 ใหม่ ไม่แก้ key หรือ channel เดิม: latest-v3 คง 1.6.2 สำหรับ APK รุ่นก่อน และ release-public-v2.der คงไว้ตรวจแพ็กเก่า

ตั้งแต่ AI 1.6.5 / APK 0.8.9 (code 34) ใช้ข้อมูลไอคอนเมล็ดแบบแยกจากแปลง จึงเปิดช่อง latest-v5 (schema 5) โดยใช้กุญแจ epoch 3 เดิม คง latest-v4 ไว้ที่ 1.6.4 สำหรับ APK code 32–33 และไม่แก้แพ็กเก่าหรือกุญแจ public
