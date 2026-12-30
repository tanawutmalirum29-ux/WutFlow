# คู่มือ AI วิเคราะห์คลิปจาก Cloudflare (WF / WP)

## จุดรับข้อมูลและสิทธิ์ที่ต้องขอ

- โครงการ WutFlow: `tanawutmalirum29-ux/WutFlow`.
- Cloudflare Worker: `wutflow-learning-inbox` (`https://wutflow-learning-inbox.tanawutmalirum29.workers.dev`), ฐาน D1 `wutflow-learning-inbox` สำหรับ JSON และ metadata; R2 ส่วนตัว `wutflow-video-staging` สำหรับชิ้นส่วน MP4. ไม่เปิด public bucket.
- AI ที่ผู้ใช้สั่งว่า “ดูคลิป Hay Day / WF” ขอ **WF_REVIEW_TOKEN** แบบอ่านอย่างเดียว; “ดูคลิป 8 Ball Pool / WP” ขอ **WP_REVIEW_TOKEN** แบบอ่านอย่างเดียว. ขอจากผู้ดูแลเจ้าของผ่านช่องทางจัดการความลับ ไม่ต้องขอ API token ของ Cloudflare ทั้งบัญชี ไม่ต้องขอ GitHub เพื่ออ่านคลิป. ห้ามเผยแพร่หรือคัดลอก token ลง repo/แชต/log. Token ยังไม่ถูก provision ให้ขอผู้ดูแลจัดให้เฉพาะเกม. เจ้าของดูได้ด้วย admin เดิม แต่ห้ามแจก admin token ให้ AI ผู้วิเคราะห์.
- เส้นทาง `GET /review/v2/video/hayday/list` หรือ `/review/v2/video/pool/list` แสดงรายการล่าสุดก่อน พร้อมเวลา, แฮช, ขนาด, ระยะเวลา, `source`. `next_cursor` ใช้หน้าถัดไปจนหมด; ไม่จำกัดจำนวนรายการทั้งหมด. ไม่ส่งคลิปหรือ trace ในรายการ. `/review/v2/video/<game>/<id>/trace` และ `/chunk/<n>` ให้ข้อมูลของเกมที่สิทธิ์ตรงเท่านั้น; ไม่ตอบเกมอื่นและไม่ลบเมื่ออ่าน.

## ขั้นตอนตรวจ

1. อ่าน `AGENTS.md` และเอกสารนี้. ขอเฉพาะสิทธิ์อ่านเกมที่ผู้ใช้ระบุ; token ต้องอยู่ในไฟล์ส่วนตัว permission 0600. ให้ผู้ดูแล provision หากยังไม่มี ห้ามใช้ token จากแอปหรือเดาสิทธิ์.
2. ใช้ `python3 learning-relay/review_clip.py --game hayday --token-file <ไฟล์ลับ> list` หรือเปลี่ยน game เป็น `pool`. เลือกคลิปล่าสุดตามเวลา/ID; WP ให้เลือก `source=screen` สำหรับเกมจริง, `source=simulator` ไม่ใช่ภาพเกมจริง และห้ามใช้ภาพสังเคราะห์วัดความแม่นยำตามคำสั่งผู้ใช้.
3. ดาวน์โหลดเฉพาะ ID ที่ผู้ใช้ขอ: `python3 learning-relay/review_clip.py --game pool --token-file <ไฟล์ลับ> download <id> --directory <ไดเรกทอรีส่วนตัว-0700>`. เครื่องมือตรวจ SHA-256 ทุกส่วน, SHA ของ MP4 และ JSON, schema เกม และ ffprobe ว่าเล่นได้จริง. อ่านภาพ+เวลา+JSON ให้ตรงกัน สรุปปัญหาและเวอร์ชันแอป/AI ตามข้อมูลที่มี ไม่เดา.
4. ถ้าผู้ใช้สั่งแก้ ให้แก้และตรวจรุ่นทางการตามกระบวนการโครงการ. ไม่ฝึกจากคำทายที่ยังไม่ยืนยัน และไม่ใช้งานภาพเกมอื่น.
5. เมื่อเจ้าของสั่งลบหลังวิเคราะห์ ให้ผู้ดูแล (ไม่ใช่ AI ที่มี read token) ใช้ `POST /admin/v2/video/<id>/ack` กับ `X-WutFlow-SHA256` และ `X-Trace-SHA256` ตรงกับคลิปที่ตรวจแล้ว. ตรวจให้ชิ้นส่วน R2 และ JSON ดิบถูกลบ, เก็บเพียงใบรับ hash/metadata. ห้าม ack ตอนอ่านหรือตอนส่งเข้า; ห้ามลบคลิปอื่นหรือภาพสอน/โมเดล. การส่งจากแอปถึง Cloudflare สำเร็จที่ state `queued`; `stored` คือปิดคิวหลังจัดการโดยเจ้าของ (รวมระบบเก่าที่เคยส่ง GitHub).

## GitHub

ไม่เผยแพร่คลิปหรือ JSON วิดีโอใหม่เข้า GitHub อีก. คลิปเก่าที่เคยส่งยังอยู่ private `WutFlow-Learning` release `recordings-YYYY-MM` / `wp-recordings-YYYY-MM` จัดการตามคำสั่งเจ้าของ. Crop ที่ยืนยันแล้วและข้อมูลโมเดลที่ลงนามยังใช้กระบวนการเดิม. ห้ามใช้ `video_publish.py` กับคลิปใหม่ (เก็บไว้สำหรับตรวจย้อนหลังเท่านั้น).
