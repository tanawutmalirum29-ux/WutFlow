# WP Live Physics Lab — Phase 03: Shot Replay & Comparison

ฐาน: PR #224, `0d535f325fb2def8559e527c438949247c29f9d1`. Phase 03 ทำ parallel กับ Phase 02; ไม่แก้เมนู/การควบคุม/ทะเบียน Phase 01, version ไม่เพิ่มจากฐาน. ไม่ merge, ไม่ release.

## เก็บข้อมูลจริงโดยไม่เพิ่มภาระทุกเฟรม

- `PoolForecast.make` สร้าง `PoolShotReplayInput` จากภาพนิ่งที่อ่านผ่านกติกาเดิม: frame/table bounds, ตำแหน่ง/radius/confidence ทุกลูก (ID ชั่วคราวสำหรับลูกไม่ทราบหมายเลข), หลุมที่ใช้จริง, มุม, pull, gauge ที่อ่านได้, สปินที่อ่าน/เลือก/สมมติ, เกม white-contact guide, raw prior-history launch (speed, samples, drag), โมเดลและค่าในทะเบียนทั้งหมด. ทั้ง live forecast และ replay เรียก `PoolShotReplayInput.predict → PoolPhysics.play` เดิม; ไม่มีสูตร integrator ใหม่. กฎเลือก launch จาก raw history ขึ้นกับ profile เหมือน forecast เดิม. เส้นเดิมคำนวณซ้ำจากค่าที่ freeze ก่อนยิง ไม่ใช้ความเร็วของช็อตที่เพิ่งยิงกลับเป็น launch. เส้น forecast เดิมแบบย่อในรายงานเก็บไว้ด้วย.
- Predictor stationary เดิมไม่ได้ใช้ Expert weights หรือ practice tune เป็น input integrator: ระบุ `expert_used=false` ชัดเจน; เก็บ practice metadata เพื่อ compatibility ไม่อ้างว่านำ Expert ของ rolling predictor มาใช้. `historicalLaunch` คือค่าประวัติที่คัดเลือกแล้ว (ค่าทั้งหมดที่ stationary predictor ใช้ ไม่เก็บฐานประวัติทั้งหมด).
- `PoolTracker` ผูก snapshot กับ UUID ของ shot record เมื่อ forecast ตรงภาพปล่อยไม้และ lead 1–350 ms; geometry, raw inputs และ physics ถูก freeze ก่อนเห็นผลการยิง. บันทึก elapsed frame ID และ app code/version, model version, digest ของค่าจริง. กรณี Phase 01/02 มี profile อยู่ให้ส่ง profile ที่ตรง model ใน `freeze` เพื่อเก็บ origin/revision/digest จริง; legacy tracker ไม่มี revision ของ experiment จึงใช้ `unversioned_live_model` ไม่ปลอมค่า. บันทึกเหตุผล gap ใน sidecar สูงสุด 64 ครั้ง. เลข command/measured power จากผล action เป็น metadata สำหรับเทียบ ไม่เข้าตัวทำนาย.
- `PoolStore.saveObserved` ถอด private sidecar ก่อนเขียน records และ outbox; journal SQLite `wp_replay_private` สร้าง lazy ใน transaction เดียว ไม่แก้ DB schema version 3 ไม่แก้ signed model. เก็บเฉพาะกรณีที่ระบบบันทึกช็อตปกติได้รับอนุญาตอยู่แล้ว. `WpShotTrace.finish` ถอด sidecar จากรายงานที่จะส่งด้วย แม้ grid/study ไม่ผ่าน saveObserved. ไม่ส่งข้อมูลหรือคลิปใหม่อัตโนมัติ, ไม่เก็บ pixel ใน replay snapshot, ไม่ใส่คลิปจริงใน Git. Manifest เดิมปิด backup.
- Phase 03 ไม่เพิ่มการเก็บให้ผู้เล่นทั่วไปที่ปิด recording และไม่บันทึกแยกสำหรับ study/grid ที่ใช้ journal คนละตัว. Phase 02/04 ต้องเรียก API หลังเจ้าของเลือกบันทึกเฉพาะ Lab หากต้องการ coverage เพิ่ม; ต้องไม่เปิด upload เอง. รายงานเก่าที่ไม่มี frozen inputs จะได้ MISSING_PRE_SHOT_SNAPSHOT ไม่ใช้ model ปัจจุบันย้อนหลังเพื่อทำให้ดูว่า replay สำเร็จ.

## Local API / data contract (สำหรับ Phase 02 และ 04 → WutBrowser)

ทำบน worker, ไม่มีสิทธิ์แตะ/ยิง, ไม่มี remote transport ในเฟสนี้. ค่าคงที่ schema=1, game_id=pool, predictor=wp-stationary-forecast-v1, dynamics=wp-play-v1. Roadmap Phase 04 ทำ authorization/command negotiation ก่อนอนุญาต client ภายนอกอ่านข้อมูลส่วนตัว.

| API | สัญญา |
|---|---|
| `PoolForecast.replayInput` | input ของ forecast ที่คำนวณบนภาพเดียวกัน |
| `PoolShotReplayInput.freeze(appCode, appVersion, frameMs, shotId, profile?)` | JSON envelope payload + SHA-256 (ตรวจความเสียหาย ไม่ใช่ authentication signature); optional profile ต้องตรง model จริง |
| `PoolShotReplayInput.read(envelope)` | ตรวจ digest, schema, dynamics, ค่า finite/range และค่าทะเบียน readonly; คืน metadata + input |
| `PoolShotComparison.compare(record, snapshot, a?, b?)` | ใช้ profile A/B ที่ compatible, null = frozen original; ผล JSON ไม่แก้ profile หรือข้อมูล learner |
| `PoolStore.replayIndex(limit=50,beforeSeq=Long.MAX_VALUE)` | local pagination: seq, shot_id, session_id, has_snapshot (รวม legacy เพื่อแสดงข้อจำกัด) |
| `PoolStore.replayShot(id,a?,b?)` | อ่าน record + sidecar กลับจากพื้นที่ส่วนตัว, null ถ้าไม่มี shot |
| `PoolShotComparison.summarize(List<Case>)` | caller จัด session และ train/validation/holdout; ปฏิเสธ duplicate shot และ session ที่อยู่หลาย partition |

Profile compatibility: app code, dynamics, model version, practice metadata และ experiment base digest ต้องตรง snapshot. การปรับเลข app รุ่นใหม่ไม่ได้หมายความว่า formula revision เก่าใช้ได้อัตโนมัติ ต้องมี explicit schema compatibility migration ในเฟสรวม. A/B ไม่เปลี่ยนช็อต/launch/geometry และไม่อ่าน post-shot fields จนคำนวณครบ.

### Fields
- `snapshot`: metadata ข้างต้น; เลขพิกัด x/y **ทั้งคู่เป็น H** ใน snapshot (โต๊ะ 2×1). `table_px` เป็น l,t,r,b พิกเซลจริง, hole width จากทะเบียน. `shot` [angle degree, active power fraction, spinX, spinY]. `balls` [solverId, observedId หรือ -1, xH, yH, radiusH, confidence, remembered]. ศูนย์คือ cue. ID ไม่ทราบเป็นตัวกีดขวางเท่านั้น.
- `original_recorded`: forecast ย่อที่อยู่ในรายงานก่อนยิง; `original`: trace คำนวณซ้ำจากโมเดลที่ freeze; `a/b.trace`: เส้น integrator เดิม format `Trace.json()` (x/2 และ y ใน 0..1, speed H/s, ms). `a/b.model`, profile digest/revision. 
- `observed.path`: ตัวอย่างตำแหน่งจริงจาก tracker; `segments` แยก trajectory ต่อ ball เมื่อเวลาข้าม 240ms หรือพบเหตุขาดภาพ. `gaps`: timestamp+reason; `stops`: จุดหยุด; `potted`: ID ที่ระบบเดิมยืนยัน; `contact_candidates`: ลำดับชน/ชิ่งจากหลักฐานภาพ (ไม่ใช่ ground truth ของทุก impact). ไม่ตีเส้นยาวข้ามช่องขาด.
- `status`: MEASURED_COMPARISON, PREDICTION_ONLY, PREDICTION_INCOMPLETE, MISSING_PRE_SHOT_SNAPSHOT, UNMATCHED_SNAPSHOT, INCOMPATIBLE_PROFILE, MALFORMED_EVIDENCE, UNSUPPORTED_SOURCE, RECORD_TOO_LARGE. หากข้อมูลไม่ครบยังแสดงแยก observation / prediction ได้ (ถ้ามี); ไม่ให้คะแนน.
- `a/b.metrics`: error จุดหยุดรายลูก H/px (scale ทั้งสองแกน), pot mismatch, predicted collision/rail count vs observed candidate matches ตามลำดับ, first contact error เมื่อ ID ตรง, candidate pocket index เมื่อเห็นปลายสุดใกล้ปากเดียว, angle/speed error จาก clear interval ก่อนชนที่เทียบเวลาตรงกันโดยประมาณ (ไม่ใช่ exact release speed), delta ระหว่าง predicted stop กับ last sample ตอน control กลับมา (มี observation/confirmation lag ไม่ใช่เวลาหยุดจริงระดับ ms). ไม่ตีความ absence ของ contact candidate ว่าไม่มีการชน.
- Scoring gate: source observation, shot UUID/ตำแหน่ง/pull ตรง, forecast lead >0 ≤350, สปินอ่านได้หรือเลือกก่อนยิง, ID ครบ, trace ต่อเนื่องและตรงจุดหยุด, geometry ตรง, finite/range, stop_basis=LEFT_CONTROL พร้อม failed_cases=none, ไม่มี gap ที่บันทึกไว้. กรณี next aim/timeout/recovered หรือ anonymous/remembered เป็น prediction-only. Simulator ไม่ให้คะแนนเป็นหลักฐานเกมจริง.
- `summarize`: แบ่ง partition, active power 4 กลุ่ม, angle 8 กลุ่ม, observed collision/bank group; paired ball IDs ที่ให้คะแนนได้ทั้ง A/B เท่านั้น คิด mean ต่อ shot ก่อนรวม MAE/median/P95; cue/object/all แยก H และ px; total/paired/unscored. ไม่รวมข้าม split และไม่อนุมานว่าพารามิเตอร์ดีกว่าจากตัวอย่างไม่ครบ. Session ID จากระบบบันทึกเดิม; legacy ที่ไม่มี session ห้ามเดาแบ่ง split.

## ข้อจำกัด/การตรวจรับต่อ

- ยังไม่มี UI แสดง overlay เปรียบเทียบและ command bridge (งาน Phase 02/04), ไม่มีการส่ง JSON ไป WutBrowser, ไม่มีอัปเกรดสูตรหรือเรียนรู้จากผล A/B อัตโนมัติ.
- ยังไม่วัดความแม่นกับช็อตใหม่จาก Redfinger/มือถือจริง. ข้อมูล unit fixtures ใช้ทดสอบ contract เท่านั้น. ภาพเกมจริงต้องผ่าน pipeline เดิม; ไม่มีการใช้ synthetic image เป็นหลักฐานความแม่น. การวัดเวลาหยุดกับชน/หลุมบางกรณีจำกัดด้วย FPS/การบัง.
- ตัวอ่านเก่าที่ไม่รู้ `wp_replay_private` ยังใช้ records และ outbox ปกติได้; ตารางแยกไม่มีผลต่อโมเดล official. หาก rollback code เก่าจะไม่อ่าน journal; ไม่ล้างข้อมูลเดิม.
