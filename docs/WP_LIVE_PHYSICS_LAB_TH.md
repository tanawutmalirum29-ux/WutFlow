# WP Live Physics Lab — แผนพัฒนาทีละเฟส

สถานะ **Phase 01 เปิด PR [#224](https://github.com/tanawutmalirum29-ux/WutFlow/pull/224)** ดู [ทะเบียน](WP_PHYSICS_PARAMETERS_TH.md) และ [ผลทดสอบ](WP_LIVE_LAB_HANDOFF_TH.md) · 2 มกราคม 2027 (ไทย)
โครงการหลัก: [WutFlow](https://github.com/tanawutmalirum29-ux/WutFlow)  
โครงการคู่: [Wut-Browser](https://github.com/thanawutmalirum29-creator/Wut-Browser)

## เป้าหมาย

ให้เจ้าของหรือ AI ที่ได้รับสิทธิ์ดูเกมจริงจาก WutBrowser บนอีกเครื่อง ปรับค่าทำนาย WP จากระยะไกล แล้วเห็นเส้นและผลคำนวณใหม่ทันทีโดยไม่ปิดเกม ไม่ติดตั้ง APK ทุกครั้ง และไม่ต้องแตะเมนูบนจอเกมทุกครั้ง สามารถทวนช็อตจริงเดิมหลายชุดค่าและเก็บผลก่อน–หลังได้ ให้การทดลองต่อเนื่องในสนามฝึกเดี่ยวที่เจ้าของอนุญาตเป็นเฟสท้าย ไม่ใช่ระบบยิงแทนในแมตช์ทั่วไป

ภาพปัจจุบัน: WutFlow main เมื่อเขียนแผนคือ 1.4.7; WutBrowser README ระบุ 0.6.4 รองรับแชร์หน้าต่าง Hay Day + WutFlow บน Android 14+ แบบเลือกสิทธิ์ แต่ยังไม่มีสัญญาควบคุม WP โดยตรงหรือหลักฐาน Redfinger จริงครบถ้วน. ให้ตรวจ main, PR และรุ่นเผยแพร่ล่าสุดใหม่ก่อนทำทุกเฟส ไม่ยึดตัวเลขแอปนี้เป็นรุ่นเป้าหมายตายตัว

## สถาปัตยกรรมเป้าหมาย

    AI / เจ้าของ / iPad / Desktop
          │ ภาพสด + คำสั่ง JSON + ผลตอบรับ
    WutBrowser Receiver (Web/PWA/Android/Desktop)
          │ ช่องทางคู่เครื่องเดิมที่ยืนยันตัวตนและเข้ารหัส
    WutBrowser Android Host (เครื่องที่เล่นเกม เช่น Redfinger)
          │ IPC ที่ตรวจตัวตนของสองแอป
    WutFlow WP Lab Service
          ├─ Physics Profile → ตัวทำนายชุดเดียวกับ WP
          ├─ Snapshot / Replay → เทียบผลก่อน–หลัง
          └─ Game capture / WP training input ในเครื่อง

WutFlow เป็นเจ้าของข้อมูลฟิสิกส์และสถานะช็อต ไม่ให้ WutBrowser คำนวณฟิสิกส์อีกชุดจนผลคลาดกัน; WutBrowser เป็นตัวพาคำสั่ง/ภาพและแสดงหน้าควบคุม. การเล็งและสั่งแทงในโหมดปกติยังเป็นหน้าที่ผู้เล่นตามระบบเดิม. ใช้การจับภาพจริงเดิม (แยกภาพเกมล้วนจากภาพพร้อม Overlay); ไม่ฝัง API key, token หรือเปิดพอร์ตควบคุมสาธารณะ. ไม่มีบัญชีล็อกอินใหม่ใน WutFlow; ใช้การจับคู่ที่เจ้าของอนุญาตและเพิกถอนได้ต่อเครื่อง.

## วิธีแบ่งงานและประหยัดโควตา (บังคับสำหรับงานแผนนี้)

1. ทำ **เพียงหนึ่งเฟสต่อการมอบหมาย** โดยอ่าน AGENTS.md, แผนนี้ และบันทึกส่งต่อล่าสุดก่อน ไม่เริ่มเฟสถัดไปเอง. ตรวจ main, PR, head SHA ล่าสุดของทั้งสอง repo ตามขอบเขตงาน
2. เปิด PR ของเฟสนั้นตั้งแต่มี commit ที่สอดคล้องและปลอดภัย; เมื่อหยุดงาน ให้ commit/push ทุกส่วนที่เสร็จแล้ว อัปเดตบันทึกส่งต่อและ PR เดิม ไม่ทิ้งงานไว้แค่ในเครื่อง. หากยังไม่จบให้ระบุ WIP/draft พร้อมจุดค้าง ห้ามรายงานทดสอบที่ไม่ได้รัน
3. ตั้งชื่อแนะนำ `feat/wp-live-lab-p01` ... `feat/wp-live-lab-p07`, ชื่อ PR ระบุ Phase. ถ้าเฟสเดิมยังเปิดอยู่ ให้สานต่อ branch/PR เดิม ไม่สร้าง PR ซ้ำ. เฟสถัดไปเริ่มจาก main ที่รับเฟสก่อนแล้ว หรือถ้าเจ้าของสั่งให้สานต่อก่อนรวม ให้ใช้หัว commit ของเฟสก่อนและระบุ dependency ชัดเจน ไม่ reimplement หรือแก้ main โดยตรง. หากใช้ branch ต่อเนื่อง ให้อัปเดต PR เดิมที่เจ้าของเลือก เพื่อลด PR ค้าง
4. รันการทดสอบเจาะจงเฉพาะไฟล์ที่เปลี่ยนและตรวจ diff; ส่งมอบ PR ได้ทันที ไม่ต้องเฝ้ารอ CI จบ. ไม่รวม main, ไม่เผยแพร่ APK หรือเปลี่ยน signed model/channel จนเจ้าของสั่งแยกต่างหาก. เก็บแพ็กเกจและลายเซ็นเดิม; เฟสที่แก้ APK ตรวจเลข versionCode/versionName จาก main และ PR ล่าสุดก่อนกำหนดเลข ไม่จองรุ่นซ้ำ. เฟสเอกสารอย่างเดียวไม่เพิ่มเลข APK
5. เก็บภาพ/คลิปจริงและรายงานตามมาตรฐานเดิม แยก WP จากเกมอื่น; ไม่ใส่ข้อมูลบัญชี ภาพส่วนตัว หรือคีย์ใน Git. ไม่ใช้ภาพสังเคราะห์แทนหลักฐานเกมจริง; replay/simulation ใช้ตรวจสูตรและ regression ได้ แต่รายงานแยกจากผลบนเครื่องจริง

## ลำดับเฟส

| เฟส | ขอบเขต | โครงการหลัก | สิ่งส่งมอบ |
|---|---|---|---|
| 01 | Physics Profile + inventory | WutFlow | schema และค่าเดิมที่ทดสอบได้ |
| 02 | ปรับสดบนเครื่องเดียว | WutFlow | UI ทดลอง + เส้นใหม่ + คืนค่า |
| 03 | Shot Replay + Comparison | WutFlow | ทวนช็อตจริงเดิมและวัดความคลาดเคลื่อน |
| 04 | WP Command Bridge | WutFlow | IPC/command protocol ที่ควบคุมสิทธิ์ |
| 05 | Remote Lab UI + Host | WutBrowser | รูป/คำสั่ง/ผลตอบรับข้ามเครื่อง |
| 06 | Guided Auto Experiments | ทั้งสอง (WP ก่อน) | คิวทดลอง/จูนจากข้อมูลจริงในสนามฝึก |
| 07 | Integration & release readiness | ทั้งสอง | ตรวจ Android/Redfinger, ประสิทธิภาพและส่งมอบ |

### Phase 01 — โครงค่าฟิสิกส์แบบแก้ไขได้

- [x] ตรวจทุกจุดใช้งาน `PoolPhysics.kt`, `PoolCourse.kt`, `PoolStore.kt`, `PoolShotOptimizer.kt`, ตัว preview/roll predictor, pocket geometry, expert model และ pull history จาก main ปัจจุบัน; ทำทะเบียน parameter ระบุ ID, ชนิด, หน่วย, ค่าเริ่มต้น, ช่วงที่ตรวจได้, สูตรที่ใช้ และแหล่งหลักฐาน
- [x] เริ่มจาก `Coefficients` 5 ค่า: speed 2.10, drag 0.59, cushion 0.78, restitution 0.91, spin 0.095 (baseline ไม่ใช่ค่าปัจจุบันในทุกเครื่อง). ใน PoolPhysics ที่ตรวจมี named constants อีก 23 ตัว รวมค่าควบคุมการติดตามและ tolerance; ไม่เหมารวมว่าทุกตัวเป็นความเสียดทานที่ควรปรับ. แยก launch/slide/roll, normal/tangent rebound, cue/object, collision, pocket geometry, tracking; ทะเบียนเลขย่อยในสูตรเป็นรายการเพิ่มเติม ไม่อ้างว่า 28 ค่าครบทั้งระบบ
- [x] สร้าง immutable profile มี schema, revision, app/model/dynamics compatibility, units, origin, digest; แยก `original`, `active official/local`, `experiment` และ expert correction/ประวัติแรงที่วัดได้. อ่านค่าอย่าง atomic ทุกการคำนวณ; ทำ migration/fallback ที่ไม่เปลี่ยนผลเดิม. ค่าที่ยังไม่รองรับต้องแสดง read-only ไม่ silently ignore
- [x] ตรวจค่าตาม schema/range และการปัดเศษ; ปฏิเสธ NaN/Infinity, unknown ID และ profile ไม่เข้ากัน. เก็บ profile ทดลองในพื้นที่ส่วนตัว ไม่แทน signed model. ข้อจำกัดช่วงทดลองมีไว้กันค่าที่สูตรใช้ไม่ได้ ไม่ใช่เพดานจำนวนรอบฝึก
- [x] Test: ออกจากโหมดทดลองแล้วผล identical กับ baseline บน fixture เดิม; ปรับทีละ parameter แล้วส่วนที่เกี่ยวข้องตอบสนอง; invalid profile/ข้อผิดพลาด/รีสตาร์ตคืนค่าถูกต้อง; ไม่มีแก้ WF/WB/WG

### Phase 02 — Local Live Physics Lab

- [ ] เพิ่มทางเข้าเดียวในรายละเอียด WP ไม่เพิ่มปุ่มลอยหลายอัน; หน้าปรับค่ากระชับ แบ่งกลุ่มและค้นชื่อได้ ช่องเลข + slider/step สำหรับค่าที่รองรับ แสดงค่าเดิม/ทดลอง หน่วยและความหมาย
- [ ] `Preview`: เปลี่ยน profile → invalidate cache เฉพาะที่เกี่ยวข้อง → ใช้ภาพนิ่งล่าสุดที่ยืนยันได้คำนวณใหม่ของทุกลูก → แสดงเส้นเดิม/ทดลองต่างสีและสถานะ revision. ไม่คำนวณจากพิกัดเก่าหลังโต๊ะเปลี่ยน
- [ ] ปุ่มพักภาพ/กลับสด, undo/redo/reset, save local experiment, explicit apply; revert ได้ทันที และไม่ต้อง restart แอป. ค่าที่กำลังทดสอบ freeze ต่อช็อต; ถ้าลูกกำลังวิ่งรอใช้ช็อตถัดไปหรือทวนย้อนหลัง ไม่เปลี่ยนความหมายของ prediction ที่บันทึกแล้วกลางช็อต
- [ ] ไม่เปลี่ยนสวิตช์เปิดเส้นทำนายของผู้ใช้หรือให้การอัดคลิปยุ่งกับเส้น; โหมดช่วยเล็งเดิมและ W ยิงเองยังอยู่. ประมวลผลบน worker thread, latest-wins revision, ยกเลิกงานเก่าที่เลิกใช้, ไม่ทำงานหนักในทุกเฟรม
- [ ] Test: เลขเปลี่ยน/เส้นเปลี่ยนบน snapshot เดียว, cache isolation, rapid edit, reset, suspend/resume, การอัดคลิปไม่ปิดเส้น, โหมดปกติไม่ช้าลง

### Phase 03 — Shot Replay & Comparison

- [ ] Snapshot ก่อนแทง: frame ID/timestamp, โต๊ะและขนาด/หลุม/radii, ball identities & positions & confidence, มุม/แรงที่สั่งและที่วัด/สปิน/เส้นขาว, สูตรและ revision, ประวัติแรง/Expert ที่ใช้จริง. ระหว่างวิ่งเก็บเวลาที่วัดได้ต่อเฟรม, ตำแหน่ง/ความเร็ว, จุดชน/ชิ่ง/ลงหลุม, เหตุผลภาพขาด; หลังยิงเช็คแถบแรงซ้ายตามกติกา WP และบันทึกจุดหยุดจริง
- [ ] แสดงเส้นเดิม เทียบเส้นทดลอง และเส้นที่วัดได้จริง โดยคำนวณซ้ำจาก snapshot เดียวกับ profile A/B. ห้ามใช้ผลปลายทางมาป้อนเป็นข้อมูลเริ่มต้นตอนคำนวณก่อนยิง. ถ้าไม่มี observation ให้แสดง prediction-only ไม่แสดงว่าดีขึ้นจริง
- [ ] Metrics: error จุดหยุด (px และหน่วยโต๊ะ), ความคลาดมุม/ความเร็ว, จุดชน/ลำดับชิ่ง/หลุม, เวลา rolling; แยก cue/object และแรง/มุม/ชน/ชิ่ง. เทียบค่ามัธยฐาน, MAE, P95, จำนวนตัวอย่างที่ใช้ได้/ขาดหลักฐาน. เก็บ train/validation/holdout แยกตาม session/shot กันข้อมูลซ้ำ. Raw shots อยู่ในพื้นที่ส่วนตัวหรือช่องส่งเดิมที่เจ้าของเลือก; profile/summary ไม่ต้องอัดวิดีโอซ้ำ
- [ ] Test: replay determinism, matched/unmatched shot, missing frames, A/B same inputs, unit conversion, zero/nonfinite/outlier และ privacy; ตัวอย่าง drag 0.59→0.62 เป็นเพียงการสาธิต ไม่ใช่ผลที่รับรอง

### Phase 04 — WP Command Bridge ฝั่ง WutFlow

- [ ] ตรวจระบบแชร์และ pairing เดิม WutBrowser ก่อนออกสัญญา. ใช้ Android bound service/Binder (AIDL หรือ interface ที่เหมาะสม) แบบ explicit บนโฮสต์เดียวกัน ตรวจ caller UID/package และ certificate signing allowlist ที่กำหนดจากแอปทางการจริง; ถ้าสองแอปเซ็นคนละกุญแจอย่าบังคับใช้ signature permission อย่างเดียวจนใช้ไม่ได้. ให้เจ้าของเปิดสิทธิ์ remote lab ครั้งเดียวและปิด/เพิกถอนได้
- [ ] ใช้ protocol version + capability negotiation; request มี session ID, command ID, expected revision, device/game ID, expiry; response มี status, applied revision, snapshot/frame ID, errors. Idempotency, anti-replay, optimistic concurrency, timeout, heartbeat, reconnect/resync. ไม่เปิด endpoint ให้เกมหรือหน้าเว็บภายนอกเรียกเอง; ไม่อนุญาต arbitrary shell, Kotlin/JS eval, file path, APK installer, app-wide tap จาก Lab API
- [ ] ตัวอย่าง contract (ชื่อชั่วคราว): `getStatus`, `getSchema`, `getProfile`, `setParameters`, `preview`, `freezeSnapshot`, `replayShot`, `getComparison`, `resetExperiment`, `saveExperiment`, `stop`. Phase นี้ **ไม่สั่งเล่นเกมอัตโนมัติ**. แยก read-only/experiment/editor permissions; แสดงสถานะเครื่องที่กำลังควบคุม และปุ่มหยุดบนโฮสต์ที่ตัดสิทธิ์ทันที
- [ ] Local integration/test fixture: ส่ง JSON แล้ว application state และ ACK ถูกต้อง ไม่ต้องแตะ UI; reject เครื่อง/แอปที่ไม่ได้รับสิทธิ์, stale revision, duplicate command, wrong game, disconnection, malformed JSON; ไม่ต้องส่งภาพทั้งเครื่อง

### Phase 05 — WutBrowser Remote Lab & Android Host

- [ ] ตรวจ repo คู่ [Wut-Browser](https://github.com/thanawutmalirum29-creator/Wut-Browser), [WUTFLOW_OVERLAY_TH](https://github.com/thanawutmalirum29-creator/Wut-Browser/blob/main/docs/WUTFLOW_OVERLAY_TH.md) และโปรโตคอล pairing/host/receiver ล่าสุด. ส่งภาพ WP เกมจริงพร้อม W ที่ได้รับอนุญาต โดยใช้ app-specific selection และแยกภาพเกมสำหรับ vision; ห้าม broad display capture เป็น fallback โดยอัตโนมัติ. ทดสอบ Android ROM/API ที่อนุญาตจับ overlay; หากทำไม่ได้แสดงข้อจำกัด และใช้ direct command สำหรับแอปโดยไม่ต้องคลิก overlay
- [ ] เพิ่มเมนู WP Lab เฉพาะเมื่อโฮสต์ประกาศ capability; เครื่องรับเว็บ/PWA/iPad/Desktop/Android แสดงภาพจากเครื่องที่เลือก พร้อม profiles, parameter editor, compare, logs, stop; จัดหน้าไม่บังภาพโต๊ะ. ใช้ช่องส่งคำสั่งที่ยืนยันตัวตนและเข้ารหัสเดิม ผ่านโฮสต์ส่งถึง service, ไม่ส่ง credential ใน browser DOM/URL/log. API สำหรับ AI มี command/form ที่ allowlist เท่านั้น ใช้งานจาก automation ผ่าน interface เดียวกับ UI ได้โดยไม่ต้อง tap menu
- [ ] การแตะ/ลากที่ได้รับอนุญาตในสนามฝึกส่งไปยังเครื่องโฮสต์และตรวจ target window + geometry + fresh frame, mapped coordinates หลัง resize/rotate; เลือก owner/remote controller เพียงผู้เดียวและหยุดเมื่อเจ้าของขอคุม. หากต้องทำ multi-touch ต้องทดสอบแยก ไม่ถือว่ารองรับแล้ว. ไม่ข้าม Android permission prompts หรือ CAPTCHA; session ที่หมดสิทธิ์ต้องส่งสถานะตรงจริง
- [ ] Test: paired Android host ↔ receiver, กด set แล้วเห็น revision/เส้นใหม่, สิทธิ์ดูอย่างเดียว, revoke, two hosts, wrong tab, latency, disconnect/reconnect/duplicate, screen rotation; Android 14+/Redfinger จริงแยกจาก emulator. ทำ PR ฝั่ง WutBrowser พร้อมระบุ SHA/PR เฟส 04 ที่รองรับ และบันทึก cross-repo refs ใน WutFlow; ไม่ทับงานอื่น

### Phase 06 — ทดลองและจูนต่อเนื่อง (สนามฝึกเดี่ยวเท่านั้น)

- [ ] ตัวเลือกเริ่ม/หยุดทดลองจากเครื่องรับเมื่อเจ้าของเปิดโหมดฝึกและยืนยันเป้าหมาย/สิทธิ์ไว้แล้ว. เริ่มจากวิเคราะห์ replay หลายช็อตก่อนเลือกการทดสอบใหม่ที่ขาดข้อมูล เช่น แรง 25/50/75/100, หลายมุม/สปิน, ตรง/ชน/ชิ่ง/หยุด. ไม่ต้องไล่ทุกพิกเซลหรือทุกค่าพร้อมกัน
- [ ] ใช้ WP training controls บนเครื่องจริงที่รองรับ, อ่าน frame/แถบแรงซ้ายยืนยันแล้ววาง/หัน/ยิงเพื่อวัดผลเฉพาะสนามฝึกที่ผู้ใช้เลือกและเปิดการยิงทดลอง. ไม่เปิด auto-fire ในโหมดช่วยเล็ง/เล่นทั่วไป; ไม่ใช้ในเกมแข่งขันกับผู้อื่นหรือฝ่าฝืนข้อกำหนดเกม. ถ้าทำงานไม่ได้จริงให้รายงานสาเหตุ; เมื่อปัญหาชั่วคราว ให้พักแล้วกลับมาต่อ ไม่จบ session โดยไม่จำเป็น. ป้องกันคำสั่งยิงซ้ำจาก ACK หาย; ไม่ส่งสัมผัสเมื่อภาพ/สิทธิ์ stale
- [ ] ใช้การค้นหา parameter แบบ coordinate/group หรือ optimization ที่ควบคุมได้; fit จากหลักฐานจริง แยกผลเปลี่ยนค่าตามกลุ่ม; ถ้าผลไม่ดีลองค่าใหม่ตาม error ไม่เพิ่มรอบซ้ำอย่างไร้เหตุผล. เก็บ checkpoints และ profile candidate/best; เปรียบเทียบ held-out ด้วยเกณฑ์ที่ตกลงจากข้อมูลจริง ป้องกัน overfit หนึ่งช็อต. ไม่กำหนดจำนวนรอบตายตัวเป็นข้อสรุปว่าฝึกเสร็จ; จบเมื่อ coverage + validation ผ่าน หรือขาดหลักฐาน/สิทธิ์จริง หรือเจ้าของสั่งหยุด
- [ ] AI สามารถส่งคำสั่งปรับ parameter ที่รองรับได้สด; การเปลี่ยนสูตร/อัลกอริทึมที่ schema ไม่รองรับต้องทำ PR + APK ตามเดิม ไม่ใช้ remote code execution. เปิดใช้ candidate เฉพาะเมื่อผู้ใช้เลือกหรืออนุมัตินโยบายการทดลองไว้ใน Lab; ไม่ยกระดับเป็น official/signed model อัตโนมัติ
- [ ] Test: retry/resume, invalid observation, duplicate command, holdout regression, rollback, shot permission, immediate stop. เก็บ progress/coverage/error ก่อน–หลังและเหตุผลทุกครั้ง; รายงานภาพจริงและการจำลองแยกกัน

### Phase 07 — ตรวจรับและพร้อมออกเวอร์ชัน

- [ ] ทดสอบเข้าทาง UI จริงทั้ง WutFlow และ WutBrowser ตั้งแต่จับคู่ เปิด Lab ปรับเลข เทียบเส้น ทวนช็อต ย้อนค่า ออกจาก Lab และเล่นโหมดเดิม; ทดสอบอัด/ส่งคลิปตามมาตรฐานเดิม. ตรวจ multi-device และหลุดเน็ตโดยไม่มีคำสั่งค้างหรือยิงซ้ำ
- [ ] วัด latency ตั้งแต่ส่งคำสั่งถึง ACK และ preview (median/P95), CPU/RAM, FPS/งานคำนวณซ้ำ, แบนด์วิธ, เส้นทางค้าง, ผลจับภาพจริง. ไม่ตั้งตัวเลขสวย ๆ ก่อนวัด baseline; ห้ามลดคุณภาพคลิปจริงโดยพลการ. ไม่มี regression เมื่อ Lab ปิด
- [ ] Android unit/lint/CI/API 35/37 ตามปัจจุบัน, receiver web tests, compatibility matrix / device evidence. ตรวจ APK package/signature/versionCode/SHA-256 และ update channel เดิมเมื่อได้รับคำสั่งออกเวอร์ชัน. หากไม่ได้ทดสอบ Redfinger/มือถือจริงระบุชัดเจน ไม่ถือ emulator หรือ replay เป็นหลักฐานใช้งานจริง
- [ ] ส่ง PR เปิดไว้ พร้อมผลทดสอบและข้อจำกัด ไม่รวม/release เอง; หลังเจ้าของสั่งรวมและออกจริง ค่อยตรวจ release และการใช้งานจริงตามคู่มือ signing

## บันทึกส่งต่อ (ทุกเฟสต้องอัปเดต)

ใช้ [WP_LIVE_LAB_HANDOFF_TH.md](WP_LIVE_LAB_HANDOFF_TH.md) เป็นจุดเริ่มต้นสำหรับ AI ถัดไป. เก็บผลแยกตามเฟสและ reference ข้าม repo. เอกสารนี้กำหนดแผน ไม่ใช่คำสั่งให้เริ่มทุกเฟสพร้อมกัน.  

เมื่อได้รับคำสั่ง "ทำ Phase 0X" ให้อ่านบันทึกแล้วทำเฉพาะเฟสนั้น; ส่งลิงก์ PR ที่เปิดอยู่, สรุป done/todo, tests ที่รันจริง, commit และเฟสถัดไป แล้วจบเซสชัน.
