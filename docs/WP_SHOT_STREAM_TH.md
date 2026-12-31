# WP — ส่งและตรวจคลิปแต่ละช็อต

WP 1.1.0 เพิ่มทางเลือก ไม่เปลี่ยนวิธีของ WF/WG: เปิดตัวเลือกส่งช็อตอัตโนมัติ แล้วเริ่มอัดหน้าจอหรือเริ่มฝึกหันคิว หลังเชื่อมสิทธิ์ครั้งเดียว ระบบส่งไฟล์คู่ทันทีที่ปิดช็อต ไม่ต้องกดส่ง; ปิดตัวเลือกเพื่อใช้วิธีเดิม ไม่เปิดเส้นทำนายก็ยังคำนวณภายใน

## Gateway
ใช้ `/v1/wp-shots/session` และ `PUT /v1/wp-shots/{session}/{sequence}/{shot}.mp4|json` ใน learning-relay Worker เดิม. ต้องตั้ง SHA-256 ของ capability เฉพาะผู้ใช้ใน secret `WP_SHOT_KEY_HASH` และ server-side credential `WP_LAB_GITHUB` ที่มี Contents write เฉพาะ private `tanawutmalirum29-ux/WutFlow-Learning` เท่านั้น. ไม่ใส่ credential ใน APK, source, dashboard output หรือ log. ตรวจสถานะ private ทุกครั้ง. ไม่ใช้ D1/R2 หรือ cache สำหรับเส้นทางนี้. GitHub สร้าง release shard ละ 300 shots โดยอัตโนมัติ; receipt และคู่ assets ไม่เกิน 900 assets, ต่ำกว่าขีดจำกัด 1000. Video ต้องมาก่อน JSON; SHA-256 จาก GitHub ต้องตรงทั้งคู่. Network retry ใช้ ID เดิม, ไม่ overwrite.
คลิปใหญ่กว่า 80 MiB จะส่งช่วงไบต์แยกใน release เฉพาะช็อต พร้อม manifest ตรวจแฮชทุกส่วนและประกอบเป็น MP4 เดิมเมื่อรีวิว; ไม่มีการบีบอัดซ้ำหรือพักใน Cloudflare. ขีดจำกัดภายนอกของ GitHub 1000 assets/release ยังใช้บังคับ.

## ผู้ตรวจ (GPT/AI)
1. ตรวจ main และ PR ล่าสุดก่อนแก้. ใช้ GitHub CLI ที่เจ้าของอนุญาต: `python3 learning-relay/review_wp_shots.py list`. ไม่ใช้คลิปหรือภาพสังเคราะห์.
2. `python3 learning-relay/review_wp_shots.py download SHOT_ID --directory PRIVATE_FOLDER`. ตรวจ MP4/JSON และ SHA-256 คู่กัน. ตรวจแต่ละช็อตตามเวลา `video_start_elapsed_ms`; เปรียบเทียบ prediction/observation, ระยะ/การชน/เด้งขอบ/จุดหยุดจริง, ระบุกรณีหลักฐานไม่พอ. ห้ามสรุปว่า AI ถูกเมื่อไม่มีผลจริง.
3. สร้างหลักฐานที่ตรวจยืนยันแล้วเป็น JSON เฉพาะตัวเลขหรือข้อสรุป โดยมี `shot_id`, `video_sha256`, `report_sha256`, `verified: true`, `finding`. สงวนชุดวัดจริงที่ไม่ใช้ปรับสูตรไว้ทดสอบเปรียบเทียบ. แก้ซอร์สจากหลักฐาน เปิด PR ไม่ทับงานอื่น.
4. หลังวิเคราะห์สำเร็จเท่านั้น `python3 learning-relay/review_wp_shots.py consume SHOT_ID --finding FINDING.json`. สร้าง receipt ไม่ใช่คลิปก่อนลบ raw pair; ตรวจว่าทั้งสอง asset หายไป. ลบสำเนา MP4/JSON ชั่วคราวหลังตรวจ. Receipt ป้องกันการอัปโหลดซ้ำหลังรีวิว. ไม่ลบโมเดลหรือคลิปค้างที่ตรวจไม่ได้.
5. ตรวจ 3–5 ช็อตเกมจริงก่อนรอบ 24 ชั่วโมง, ตรวจข้อมูลช่วงก่อนปล่อยและหลังแถบแรงกลับ, การ retry, จำนวนคู่, การลบ และยืนยันไม่เกิด WP raw record ใหม่ใน R2/D1. แยกผล Android/CI จากหลักฐานเกมจริง. เมื่อผู้ใช้เริ่ม 24 ชั่วโมง ให้ตรวจคลิปใหม่เป็นช่วง ๆ และหยุดตามเวลาที่กำหนด.
