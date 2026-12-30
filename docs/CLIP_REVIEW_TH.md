# คู่มือ AI วิเคราะห์คลิปจาก Cloudflare (WF / WP)

## วิธีหลักสำหรับ AI อีกตัว: ให้เจ้าของอนุมัติ Cloudflare Login ครั้งเดียว

**เจ้าของไม่ต้องสร้าง token ไม่ต้องวางไฟล์ลับ ไม่ต้องส่งรหัสผ่านหรือค่า token ในแชต.** AI ต้องใช้การเชื่อมต่อ Cloudflare ที่มีอยู่ก่อน หากยังไม่มี ให้เปิดคำขออนุมัติ OAuth/device login ของ Cloudflare ในสภาพแวดล้อมของ AI เอง ส่งเฉพาะลิงก์และรหัสยืนยันให้เจ้าของกด จากนั้นรอผลและทำต่อเอง. ห้ามหยุดงานเพื่อขอ `WP_REVIEW_TOKEN` หรือ `WF_REVIEW_TOKEN` หากใช้ Cloudflare Login ได้.

- งานนี้ต้องอ่านและลบคลิป/รายงานหลังจบ จึงใช้สิทธิ์ D1 และ R2 ที่ครอบคลุมอ่านและลบของ WutFlow เท่านั้น. Wrangler OAuth ปัจจุบันไม่ได้มีสิทธิ์รายทรัพยากรอย่างละเอียด; ถ้าจำเป็นต้องใช้ CLI ให้เลือกเฉพาะ `account:read user:read d1:write workers:write` ผ่านคำสั่งด้านล่างและขอเจ้าของอนุมัติ scope ที่ CLI ระบุ ใช้ SELECT/GET ของ WutFlow ระหว่างตรวจ และสิทธิ์ลบ/อัปเดตเฉพาะคู่คลิปที่ตรวจเสร็จตามข้อจบงาน. ห้ามขอ Billing, Pages, Zone หรือ Secrets เพื่ออ่านคลิป. ถ้า OAuth ไม่มีสิทธิ์ R2 ให้ใช้ Cloudflare dashboard/connector ที่ล็อกอินแล้วเพื่ออ่าน bucket นี้ หรือขอสิทธิ์ R2 ที่อ่านและลบเฉพาะข้อมูล WutFlow ได้ ห้ามให้เจ้าของสร้างไฟล์ token เอง.
- สำหรับ cloud CLI ที่รองรับ device authorization: `npx --yes wrangler@4.177.0 login --device --no-browser --scopes account:read user:read d1:write workers:write`. รอจนล็อกอินสำเร็จ; `npx --yes wrangler@4.177.0 whoami` เพื่อเลือกบัญชีที่มี Worker `wutflow-learning-inbox` และ D1/R2 ชื่อตรงด้านล่าง. AI หา account ID เองจากบัญชีที่ยืนยันแล้ว ไม่ถามเจ้าของให้คัดลอก ID. ไม่ดึง token ออกมาจาก CLI หรือส่ง credential ไปยังบริการอื่น.
- ใช้โปรแกรม `python3 learning-relay/review_cloudflare_login.py --game pool --account-id <บัญชีที่ยืนยันแล้ว> list` (สำหรับ WF เปลี่ยนเป็น `hayday`). เลือก ID ของคลิปเกมจริง จากนั้น `python3 learning-relay/review_cloudflare_login.py --game pool --account-id <บัญชีที่ยืนยันแล้ว> download <id> --directory <ไดเรกทอรีส่วนตัว-0700>`; โปรแกรมอ่าน D1 SELECT เฉพาะเกมและดึงชิ้นส่วน R2 ที่ตรงกับ ID/แฮช ก่อนประกอบ MP4/JSON. ไม่ใช้ GitHub, ไม่ต้องใช้ token file. เมื่ออ่านสำเร็จ ให้ตรวจคลิป แก้ซอร์สใน WutFlow และรัน tests ต่อทันที. เมื่อจบงานตามคำสั่งผู้ใช้แล้ว ให้ลบคลิปและรายงานที่ใช้โดยอัตโนมัติด้วยคำสั่ง cleanup ด้านล่าง ไม่ขออนุมัติแยกอีกครั้ง.
- ถ้า CLI ไม่มีทางอ่าน R2 จาก OAuth ให้ใช้ dashboard ที่อนุมัติแล้ว: D1 `wutflow-learning-inbox` → Console, ค้นรายการ `large_videos` state `queued` ด้วย `settings.game_id`/`mode` ตามตัวกรองใน `review_cloudflare_login.py` แล้วอ่าน `large_video_parts` ของ ID เดียว, ไป R2 `wutflow-video-staging` ดึงเฉพาะ `staged/<id>/<index>` ตามลำดับ. เปรียบ SHA-256 ทุกส่วนและ SHA-256/ความยาวรวมกับ metadata ตรวจ `trace` คู่กัน. ห้ามเปิด bucket public หรือส่งคลิปข้ามเกม.
- เอกสารอ้างอิงทางการ: [Wrangler login](https://developers.cloudflare.com/workers/wrangler/commands/general/), [D1 query](https://developers.cloudflare.com/d1/best-practices/query-d1/), [R2 object get](https://developers.cloudflare.com/r2/reference/cli-commands/), [สิทธิ์](https://developers.cloudflare.com/workers/authorization/).

## จุดรับข้อมูลและทางเลือกกรณีมีสิทธิ์อ่านแยกเกมที่ตั้งไว้แล้ว

- โครงการ WutFlow: `tanawutmalirum29-ux/WutFlow`.
- Cloudflare Worker: `wutflow-learning-inbox` (`https://wutflow-learning-inbox.tanawutmalirum29.workers.dev`), ฐาน D1 `wutflow-learning-inbox` สำหรับ JSON และ metadata; R2 ส่วนตัว `wutflow-video-staging` สำหรับชิ้นส่วน MP4. ไม่เปิด public bucket.
- ทางเลือกสำหรับ AI ที่มีสิทธิ์อ่านแยกเกมอยู่แล้ว: ใช้ **WF_REVIEW_TOKEN** หรือ **WP_REVIEW_TOKEN** ตามเกมเท่านั้น; ไม่ต้องขอ GitHub เพื่ออ่านคลิป. ไม่ให้เจ้าของวางไฟล์ token เอง; ถ้าไม่มี token ใช้วิธี Cloudflare Login ข้างบน. ห้ามเผยแพร่ secret ลง repo/แชต/log. ห้ามแจก admin token ให้ AI ผู้วิเคราะห์.
- เส้นทาง `GET /review/v2/video/hayday/list` หรือ `/review/v2/video/pool/list` แสดงรายการล่าสุดก่อน พร้อมเวลา, แฮช, ขนาด, ระยะเวลา, `source`. `next_cursor` ใช้หน้าถัดไปจนหมด; ไม่จำกัดจำนวนรายการทั้งหมด. ไม่ส่งคลิปหรือ trace ในรายการ. `/review/v2/video/<game>/<id>/trace` และ `/chunk/<n>` ให้ข้อมูลของเกมที่สิทธิ์ตรงเท่านั้น; ไม่ตอบเกมอื่นและไม่ลบเมื่ออ่าน.

## ขั้นตอนตรวจด้วยตัวอ่านแยกเกม (ทางเลือกสำรองเมื่อมีสิทธิ์อยู่แล้ว)

1. อ่าน `AGENTS.md` และเอกสารนี้. ใช้เฉพาะ token ที่มีอยู่แล้วตามเกมและเก็บในไฟล์ส่วนตัว permission 0600. หากไม่มี ใช้ Cloudflare Login วิธีหลัก ห้ามขอให้ผู้ใช้วางไฟล์ token หรือใช้ token จากแอป.
2. ใช้ `python3 learning-relay/review_clip.py --game hayday --token-file <ไฟล์ลับ> list` หรือเปลี่ยน game เป็น `pool`. เลือกคลิปล่าสุดตามเวลา/ID; WP ให้เลือก `source=screen` สำหรับเกมจริง, `source=simulator` ไม่ใช่ภาพเกมจริง และห้ามใช้ภาพสังเคราะห์วัดความแม่นยำตามคำสั่งผู้ใช้.
3. ดาวน์โหลดเฉพาะ ID ที่ผู้ใช้ขอ: `python3 learning-relay/review_clip.py --game pool --token-file <ไฟล์ลับ> download <id> --directory <ไดเรกทอรีส่วนตัว-0700>`. เครื่องมือตรวจ SHA-256 ทุกส่วน, SHA ของ MP4 และ JSON, schema เกม และ ffprobe ว่าเล่นได้จริง. อ่านภาพ+เวลา+JSON ให้ตรงกัน สรุปปัญหาและเวอร์ชันแอป/AI ตามข้อมูลที่มี ไม่เดา.
4. ถ้าผู้ใช้สั่งแก้ ให้แก้และตรวจรุ่นทางการตามกระบวนการโครงการ. ไม่ฝึกจากคำทายที่ยังไม่ยืนยัน และไม่ใช้งานภาพเกมอื่น.
5. เมื่อจบงานที่ได้รับมอบหมาย ผู้ใช้มีคำสั่งให้ลบคู่คลิป/รายงานที่ใช้เสมอ หากใช้ read token ทางเลือกสำรอง ให้ใช้ Cloudflare Login วิธีหลักหรือผู้ดูแล ใช้ `POST /admin/v2/video/<id>/ack` กับ `X-WutFlow-SHA256` และ `X-Trace-SHA256` ตรงกับคลิปที่ตรวจแล้ว. ตรวจให้ชิ้นส่วน R2 และ JSON ดิบถูกลบ, เก็บเพียงใบรับ hash/metadata. ห้าม ack ตอนอ่านหรือตอนส่งเข้า; ห้ามลบคลิปอื่นหรือภาพสอน/โมเดล. การส่งจากแอปถึง Cloudflare สำเร็จที่ state `queued`; `stored` คือปิดคิวหลังจัดการโดยเจ้าของ (รวมระบบเก่าที่เคยส่ง GitHub).

## จบงาน: ลบคลิป/รายงานที่ใช้แล้ว ไม่ถามเจ้าของซ้ำ

ผู้ใช้ 30 ธ.ค. 14:05 ยืนยันว่าทุกงานวิเคราะห์ต้องเก็บกวาดคลิปและ JSON หลังจบงาน. หากเป็นงานวิเคราะห์อย่างเดียว ให้จบการวิเคราะห์และส่งผลก่อน; หากเป็นงานแก้โค้ด ให้แก้จริง ทดสอบ/ตรวจ CI และยืนยันรุ่นตามงานก่อนลบ. ลบเฉพาะคู่ที่ใช้จริงจากเกมที่ได้รับมอบหมาย ไม่ลบระหว่างงานล้มเหลวหรือคลิปที่ยังไม่ได้ตรวจ. ไม่มีการลบจากการรับเข้าอัตโนมัติ.

ใช้ Cloudflare Login เดิมครั้งเดียว: `python3 learning-relay/review_cloudflare_login.py --game pool --account-id <บัญชีที่ยืนยันแล้ว> cleanup <id> --sha256 <แฮช MP4 ที่ตรวจแล้ว> --trace-sha256 <แฮช JSON ที่ตรวจแล้ว> --job-complete <หลักฐานงานจบ>` (WF ใช้ `hayday`). โปรแกรมตรวจเกมและแฮชคู่เดิม ก่อนเปลี่ยน state เป็น `cleanup`, ลบ R2 ทีละชิ้นที่ตรง ID, ตรวจไม่พบไฟล์, ลบแถวชิ้นส่วนและ JSON ดิบใน D1, เก็บเพียงใบรับ `stored`/hash. ไม่ลบข้อมูลฝึกหรือโมเดล. หากขั้นหนึ่งล้มเหลวให้ตรวจและทำซ้ำ ID เดิมจนยืนยันได้ ไม่รายงานว่าลบแล้วเมื่อยังไม่ผ่าน. ลบสำเนาชั่วคราวของคลิป/JSON ที่ดาวน์โหลดมาด้วยเมื่อเสร็จ.

## GitHub

ไม่เผยแพร่คลิปหรือ JSON วิดีโอใหม่เข้า GitHub อีก. คลิปเก่าที่เคยส่งยังอยู่ private `WutFlow-Learning` release `recordings-YYYY-MM` / `wp-recordings-YYYY-MM` จัดการตามคำสั่งเจ้าของ. Crop ที่ยืนยันแล้วและข้อมูลโมเดลที่ลงนามยังใช้กระบวนการเดิม. ห้ามใช้ `video_publish.py` กับคลิปใหม่ (เก็บไว้สำหรับตรวจย้อนหลังเท่านั้น).

### WP ตั้งแต่ 0.15.1: กล้องและหน้าส่งเดียวกับ WF

คลิปใหม่ที่มาจาก GameRecording ร่วมกันระบุ video_clock=surface_elapsed ใน pool_screen ใช้เวลา elapsed ของตัวอย่าง AI กับ PTS ของ MP4 จริงเป็นคนละลำดับ ห้ามตรวจความยาว/เวลาแบบหนึ่ง sample ต่อหนึ่งเฟรมเหมือนตัวเข้ารหัส WP รุ่นเก่า ใช้ tools/review_pool.py รุ่นล่าสุดตรวจแฮชและเล่น MP4 จริงตาม PTS โดยไม่สร้างภาพจากผลทำนาย และเก็บรายงานต้นฉบับที่ตรวจแฮชไว้ไม่แก้ไข

### WG (Gardenscapes) ตั้งแต่ 0.15.1
ใช้ตัวกรอง `--game gardenscapes` ของ review_cloudflare_login.py (หรือ review_clip.py กับ WG_REVIEW_TOKEN ที่แยกเกมเมื่อ Worker รุ่นใหม่ถูก deploy) ตรวจ game_id gardenscapes, mode WG_SESSION; ใช้ขั้นตอนอ่านและลบหลังงานจบเดียวกับ WF/WP ไม่ใช้สิทธิ์ของเกมอื่น
