# อัปเดต AI แยกจาก APK
การขอออกรุ่น AI ให้แก้ `tools/ai-release-request.json` โดยตั้งรุ่นสูงกว่า
latest-v3, ระบุ base_version ให้ตรงกับรุ่นล่าสุด และวางแพ็กเวกเตอร์ที่ตรวจแล้ว
พร้อม layout.json ใน tools/ai-candidates/<version> จากนั้นเปิด PR เข้า main
PR ตรวจข้อมูลโดยไม่เข้าถึงกุญแจ เมื่อรวม main แล้ว workflow Sign and publish
AI snapshot จะลงนามด้วย Secrets เดิมและตรวจความถูกต้องก่อน commit
แพ็กเต็มและ latest-v3.json พร้อมกัน ไม่มี APK ใหม่และไม่มี release ทดสอบ

Secrets ต้องใช้กุญแจเดิมที่ตรงกับ wutflow-vision/release-public-v2.der:
- WUTFLOW_VISION_V2_KEY_BASE64 (ไฟล์ PEM encode base64) หรือ
- WUTFLOW_VISION_V2_KEY_PEM (PEM เดิม)

GitHub ไม่เปิดเผยค่า secret กลับมา หากไม่ได้ตั้งไว้ต้องกู้กุญแจเดิมผ่าน
ช่องทางจัดเก็บที่ปลอดภัย ไม่ส่งกุญแจในแชต ไม่เปลี่ยน public key เพื่อให้ผ่าน
ถ้าลงนามผิดหรือ push main ชนกับงานอื่น workflow ล้มเหลวโดยไม่เปลี่ยน
รุ่นที่เปิดให้โหลด ให้ตรวจสาเหตุแล้วรันใหม่จาก main ล่าสุด
