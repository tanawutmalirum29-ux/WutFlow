# คู่มือ AI วิเคราะห์คลิปจาก Cloudflare (WF / WP / WG)

## ขั้นตอนหลักเมื่อได้รับงานดูคลิปและปรับแก้

1. อ่าน `AGENTS.md` และเอกสารนี้ ตรวจ main และ PR ที่เกี่ยวข้องเพื่อไม่ให้แก้ทับงานอื่น
2. ใช้การเชื่อมต่อ Cloudflare ที่มีอยู่หรือขออนุมัติ Login/OAuth ของ AI เองครั้งเดียว อ่านเฉพาะคลิปของเกมที่ผู้ใช้ระบุ ตรวจ MP4 และ JSON คู่กันพร้อมแฮชและเวอร์ชัน
3. วิเคราะห์ภาพจริงเทียบเวลาและข้อมูล AI หาสาเหตุ แล้วปรับซอร์สตามโจทย์ ตรวจเฉพาะส่วนที่ทำได้ทันที โดยระบุหลักฐานและข้อจำกัดตามจริง
4. หากมีการแก้ไข ให้ commit และ push branch เปิด PR เทียบกับ main (หรืออัปเดต PR เดิมของงานเดียวกัน) และคง PR ไว้ในสถานะเปิด ให้ GitHub Actions ทำงานตามปกติโดยไม่ต้องรอผลทดสอบจนเสร็จ
5. ส่งลิงก์ PR สรุปปัญหา สิ่งที่แก้ และสถานะการทดสอบที่ทราบในขณะนั้น แล้วจบงานทันที ไม่ต้องเฝ้า CI หรือรอจนพร้อมรวม งานรวมเข้า main และเผยแพร่รุ่นทางการเป็นขั้นตอนแยกเมื่อผู้ใช้สั่งโดยเฉพาะ
6. หากผู้ใช้ขอวิเคราะห์อย่างเดียวโดยไม่สั่งแก้ ให้ส่งผลวิเคราะห์โดยตรง

## วิธีหลักสำหรับ AI: Cloudflare Login ครั้งเดียว

**เจ้าของไม่ต้องสร้าง token ไม่ต้องวางไฟล์ลับ ไม่ต้องส่งรหัสผ่านหรือค่า token ในแชต** AI ใช้การเชื่อมต่อ Cloudflare ที่มีอยู่ก่อน หากยังไม่มี ให้เปิดคำขออนุมัติ OAuth/device login ในสภาพแวดล้อมของ AI เอง ส่งเฉพาะลิงก์และรหัสยืนยันให้เจ้าของกด รอผลแล้วทำต่อเอง

- ใช้สิทธิ์ D1 และ R2 สำหรับอ่านข้อมูลโครงการ WutFlow เท่าที่จำเป็น หาก Wrangler OAuth ไม่รองรับสิทธิ์รายทรัพยากร ให้ใช้คำขอ scope ที่ CLI รองรับตามคำสั่งต่อไปนี้ และปฏิบัติงานผ่าน SELECT/GET เฉพาะเกมที่ได้รับมอบหมาย หาก OAuth ไม่รองรับการอ่าน R2 ให้ใช้ dashboard/connector ที่ล็อกอินแล้วสำหรับ bucket นี้ ไม่ขอ Billing, Pages, Zone หรือ Secrets และไม่ให้เจ้าของจัดเตรียมไฟล์ token
- สำหรับ CLI ที่รองรับ device authorization: `npx --yes wrangler@4.177.0 login --device --no-browser --scopes account:read user:read d1:write workers:write` เมื่อได้รับอนุมัติ ใช้ `npx --yes wrangler@4.177.0 whoami` เลือกบัญชีที่มี Worker/D1/R2 ตามรายการด้านล่าง AI หา account ID จากบัญชีที่ยืนยันแล้วเอง ไม่ดึง token จาก CLI หรือส่ง credential ไปยังบริการอื่น
- ใช้ `python3 learning-relay/review_cloudflare_login.py --game pool --account-id <บัญชีที่ยืนยันแล้ว> list` (WF ใช้ `hayday`, WG ใช้ `gardenscapes`, WB ใช้ `wb`) เลือก ID ของคลิปจริง จากนั้น `python3 learning-relay/review_cloudflare_login.py --game pool --account-id <บัญชีที่ยืนยันแล้ว> download <id> --directory <ไดเรกทอรีส่วนตัว-0700>` โปรแกรมอ่าน D1 SELECT เฉพาะเกมและดึงชิ้นส่วน R2 ตาม ID/แฮช ก่อนประกอบ MP4/JSON
- หาก CLI ไม่มีทางอ่าน R2 จาก OAuth ให้ใช้ dashboard ที่อนุมัติแล้ว: D1 `wutflow-learning-inbox` → Console ค้น `large_videos` state `queued` ด้วย `settings.game_id` / `mode` ตามตัวกรองของ `review_cloudflare_login.py` อ่าน `large_video_parts` ของ ID เดียว แล้วดึง R2 `wutflow-video-staging` เฉพาะ `staged/<id>/<index>` ตามลำดับ เปรียบ SHA-256 ทุกส่วนและ SHA-256/ความยาวรวมกับ metadata ตรวจ trace คู่กัน ห้ามเปิด bucket public หรือส่งคลิปข้ามเกม
- เอกสารทางการ: [Wrangler login](https://developers.cloudflare.com/workers/wrangler/commands/general/), [D1 query](https://developers.cloudflare.com/d1/best-practices/query-d1/), [R2 object get](https://developers.cloudflare.com/r2/reference/cli-commands/)

## จุดรับข้อมูลและทางเลือกกรณีมีสิทธิ์อ่านแยกเกมที่ตั้งไว้แล้ว

- โครงการ WutFlow: `tanawutmalirum29-ux/WutFlow`
- Cloudflare Worker: `wutflow-learning-inbox` (`https://wutflow-learning-inbox.tanawutmalirum29.workers.dev`), D1 `wutflow-learning-inbox` สำหรับ JSON และ metadata; R2 ส่วนตัว `wutflow-video-staging` สำหรับชิ้นส่วน MP4
- หากมี WF_REVIEW_TOKEN, WP_REVIEW_TOKEN หรือ WG_REVIEW_TOKEN ที่ตรงเกมอยู่แล้ว สามารถใช้ `python3 learning-relay/review_clip.py --game pool --token-file <ไฟล์ลับ> list` และ `python3 learning-relay/review_clip.py --game pool --token-file <ไฟล์ลับ> download <id> --directory <ไดเรกทอรีส่วนตัว-0700>` ได้ เปลี่ยน game ตามงาน เก็บไฟล์ลับ permission 0600 หากยังไม่มีสิทธิ์ ใช้ Cloudflare Login ตามวิธีหลัก ไม่เผยแพร่ secret ลง repo/แชต/log
- เส้นทาง `GET /review/v2/video/<game>/list` แสดงรายการล่าสุดก่อน พร้อมเวลา แฮช ขนาด ระยะเวลา และ source ใช้ next_cursor สำหรับหน้าถัดไป; `/review/v2/video/<game>/<id>/trace` และ `/chunk/<n>` ให้ข้อมูลตามสิทธิ์ของเกมนั้นเท่านั้น
- อ่านคลิปเกมจริงจาก Cloudflare โดยตรง และใช้ GitHub สำหรับ PR ซอร์สโค้ด/ข้อมูลโมเดลตามงานเท่านั้น

## การตรวจภาพเกมจริง

- WF: game_id `hayday`
- WP: game_id `pool`, mode `POOL_REPLAY`; เลือก source `screen` สำหรับเกมจริง ผลจำลองไม่ใช่หลักฐานเกมจริง
- WG: game_id `gardenscapes`, mode `WG_SESSION`
- WB: game_id `wb`, mode `OBSERVE`; MP4 และ JSON รอบเดียวกันส่งเมื่อผู้ใช้เลือกเท่านั้น ตรวจ `wb_frame`, `wb_shape_batch`, `wb_collection_summary` และเหตุผลของการไม่พบกระดาน/ถาด/หน้ากาก ห้ามใช้คลิปเป็นรูปทรงยืนยันอัตโนมัติ
- เครื่องมือตรวจ SHA-256 ของทุกส่วน MP4/JSON และ schema ของเกม ตรวจด้วย ffprobe ว่าเล่นได้จริง จากนั้นอ่านภาพ เวลา และ JSON ให้ตรงกัน ไม่เดาชื่อวัตถุหรือผลที่ยังไม่ยืนยัน
- WP ใช้ `video_clock=surface_elapsed` ใน pool_screen โดยเวลา elapsed ของตัวอย่าง AI กับ PTS ของ MP4 เป็นคนละลำดับ ใช้ `tools/review_pool.py` ตรวจแฮชและเล่น MP4 จริงตาม PTS ไม่สร้างภาพจากผลทำนาย
- คลิป **ฝึกหันคิว** มี `aim_stage` ในรายการรีวิวและ `events[0].data.aim_drill` ในไฟล์ ตรวจรหัสเซสชันให้ตรงกัน อ่าน `attempts` ได้สูงสุด 32 รอบท้าย ประกอบด้วยขาว เป้า หลุมถ้าเลือก มุมเริ่ม เป้าหมาย มุมจริง เวลา และผล LOCKED, ALIGNED, FAILED หรือ CANCELLED ค่า ALIGNED คือเริ่มตรงอยู่แล้ว รอบ POCKET เป็นผลจำลองตามแนวที่เห็น ไม่มีการแทงจริง
- ใน `lab_control.events` ใช้ `drag_no` เป็นหมายเลขการกดเริ่มที่ Android รับ `arc_part` เป็นช่วงต่อในครั้งเดียวกัน `path_px` เป็นเส้นทางที่สั่งบนหน้าจอ ไม่ใช่การอ่านตำแหน่งนิ้วจากระบบ ยืนยันผลจาก `response_deg` และภาพ กรอง `reset=true` ออกเมื่อวัดการหาเป้า เมื่อพื้นที่รายละเอียดเต็มจะเหลือส่วนท้ายพร้อม `omitted` ใช้ `lab_control.aim` ดูสรุปทั้งรอบ และ `first` กับ `recent` สำหรับ 10 ครั้งแรกและล่าสุดที่ยืนยันมุมหลังลากสำเร็จ สองช่วงอาจซ้อนกันในรอบสั้น
- เครื่องมือทวนแสดงจำนวนลากเฉลี่ย เวลาเฉลี่ยตั้งแต่รับลากแรกจนยืนยันมุม สัดส่วนครั้งที่ลากเดียวสำเร็จ และจำนวนลากที่ยังไม่ยืนยันผล ดูยอดล้มเหลวและมุมเริ่มประกอบก่อนเปรียบเทียบระหว่างรอบ
- คลิป WP ที่อัดใน TRAIN ตั้งแต่ 1.0.16 แสดง `has_training` ในรายการของตัวตรวจรุ่นใหม่ เมื่อดาวน์โหลด ตรวจ `events[0].data.training.session_id` ให้ตรงกับ `events[0].data.session_id` และ SHA-256 ของ checkpoint เครื่องมือรีวิวแสดงจำนวนช็อต รุ่นชนะ และประวัติที่แนบมาใน `training` เวลา `nearest_video_ms` ใช้เลื่อนไปใกล้คำสั่งใน MP4 เท่านั้น ถ้าไม่มีเฟรมภายในครึ่งวินาทีจะเว้นไว้ ตรวจผลจากภาพจริงทุกครั้ง
- รักษาข้อมูลฝึกและโมเดลแยกตามเกม ไม่ใช้ภาพสังเคราะห์แทนข้อมูลเกมจริง

## WP ตั้งแต่ 1.1.0 (เฉพาะโหมดส่งช็อต GitHub)
อ่าน [คู่มือ WP Shot Streaming](WP_SHOT_STREAM_TH.md) และใช้ CLI ตรวจคู่ Release assets ใน WutFlow-Learning โดยตรง ไม่ต้องขอสิทธิ์อ่าน R2 สำหรับโหมดใหม่นี้. โหมดเดิมยังใช้ Cloudflare ตามคู่มือข้างต้น.
