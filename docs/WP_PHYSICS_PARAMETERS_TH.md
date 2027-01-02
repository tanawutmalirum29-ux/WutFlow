# WP Live Physics Lab • ทะเบียนพารามิเตอร์ Phase 01

ตรวจจาก WutFlow main `f0701825` และแผน [#223](https://github.com/tanawutmalirum29-ux/WutFlow/pull/223) โค้ดอยู่ใน [app/pool](../app/src/main/java/com/wutflow/app/pool/) ตารางนี้ระบุที่มาของสูตรและข้อมูลที่มีอยู่เดิม ยังไม่มีผลทดสอบเกมจริงของเฟสนี้

## การอ่านค่า

- ใช้ [PoolParameter.entries](../app/src/main/java/com/wutflow/app/pool/PoolPhysicsParameters.kt) เป็นรายการสำหรับแสดงผลทุกกลุ่ม อ่านค่าจริงจาก `profile.value(id)` แสดง `baseline` แยกจากค่าของเครื่อง ดู `group`, `type`, `unit` และ `range` ราย ID หาก `editable=false` ให้แสดงแบบอ่านอย่างเดียว (RO) การส่ง ID นี้เข้า edit จะถูกปฏิเสธ
- หน่วย H คือความสูงของผ้าโต๊ะ พิกัดจำลองกว้าง 2H สูง 1H ใน JSON เดิม x ตำแหน่งหารสอง แต่เวกเตอร์ความเร็วใช้ H/s มุมเป็นองศาตามเข็มนาฬิกา แกน y ลงล่าง ค่า ratio เป็นสัดส่วนไร้หน่วย
- ทุกค่าในทะเบียนหลักเป็น Double ยกเว้น `roll_gap_ms` เป็น Int ช่วงระบุรวมปลายสองข้าง RO มีค่าเดียวตามคอลัมน์ค่าเดิม ช่วงทดลองเป็นขอบเขตตรวจอินพุตตามสูตร ไม่รับรองความแม่นยำที่ขอบช่วงและไม่จำกัดจำนวนรอบฝึก
- ข้อมูลจากการวัด, Expert และ Practice แยกจากค่าตั้งต้น ดูตารางท้ายหน้า ไม่มีการแก้ค่าในประวัติหรือฝึก Expert จากผลทำนาย

## ค่าจากช่องโมเดล WP

ค่าตั้งต้นตรงกับ [โมเดล 1.0.0](../pool-vision/releases/1.0.0/model.json) และ `PoolCourse.baseline` ลำดับห้าช่องใช้เฉพาะสัญญาโมเดลเดิม [PoolData.kt](../app/src/main/java/com/wutflow/app/pool/PoolData.kt) และ [PoolRelease.kt](../app/src/main/java/com/wutflow/app/pool/PoolRelease.kt) ช่วงเดิมมาจาก `Coefficients.init` ที่ main ค่าปัจจุบันมาจาก `PoolStore.model()`

| ID | กลุ่ม | ค่าเดิม | ช่วง | หน่วย | จุดใช้และหลักฐาน |
|---|---|---:|---|---|---|
| speed | launch | 2.10 | 1–3 | H/s | play ใช้ power × speed เมื่อไม่มีความเร็ววัด/ค่าปล่อย/โค้งฝึก และกำหนดอัตราก้าวขั้นต่ำ ดู PoolLearning.estimate และ PoolCourse.compare |
| drag | flat | 0.59 | 0.25–1.2 | H/s² | play สาขาปกติลดความเร็วด้วย (drag ที่วัดได้หรือค่านี้) × (1 − 0.16 spin.y) × dt ดู PoolCoreTest |
| cushion | rail | 0.78 | 0.5–1 | ratio | bounce ใช้กับองค์ประกอบตั้งฉากและเป็นฐานผสมค่าชิ่งบางกรณี ดู PoolBankTest, PoolRollTest และ PoolShotOptimizer.ratio |
| restitution | collision | 0.91 | 0.65–1 | ratio | แรงดลต่อมวลเท่ากัน n × (1 + e) × closing / 2 ปรับ e เข้าหา 1 ขณะไถลเร็ว ดู PoolCutTest |
| spin | spin | 0.095 | 0–0.25 | gain | คูณ spin.x ในการเลี้ยวและชิ่ง คูณ spin.y ตอนชนในสาขาปกติ สปินบนผ้าหลุมลึกมีกฎหมุนอีกชุด ดู PoolSpinDragTest |

## ค่าคงที่มีชื่อเดิม 23 ตัวใน PoolPhysics

ที่มาและสูตรใน [PoolPhysics.kt](../app/src/main/java/com/wutflow/app/pool/PoolPhysics.kt) ชื่อ ID ตรงกับชื่อค่าคงที่ตัวพิมพ์เล็ก ค่าที่เปิดทดลองในตารางนี้ส่งผ่าน `Model.dynamics` โดยไม่เพิ่มช่องในโมเดลทางการ

| ID | กลุ่ม | ค่าเดิม | ช่วง | หน่วย | จุดใช้และหลักฐาน |
|---|---|---:|---|---|---|
| release_offset | launch | 0.078 | 0–0.1485 | H/s | estimate เพิ่ม offset × fit เฉพาะช่วงวัดกลางคิว ครอบคลุมการชดเชยถึง 90 ms × 1.65 ตามแถบครึ่งแรงใน play |
| full_release | launch | 5.26 | RO | H/s | เป้าความเร็วปล่อยเต็มเกจ เทียบช่วงวัดประมาณ 4.67 ใน play และ SoloPractice.nominal |
| full_correction | launch | 0.59 | RO | H/s | จำกัดส่วนเพิ่ม clamp(full_release − speed, 0, full_correction) |
| slide_drag | slide | 2.1 | RO | H/s² | ฐานกฎไถล 2/7 และขอบบนที่ clearTicks ใช้ข้ามก้าว |
| centre_slide_drag | slide | 1.65 | 1.1–2.1 | H/s² | launchDrag ผสมตาม fit, ระยะไถล 12v²/(49a) และชดเชยช่วงวัด ใช้ขอบจาก contact_slide_drag ถึง slide_drag ดู PoolBankTest |
| full_slide_drag | slide | 1.67 | RO | H/s² | ผสม launchDrag และ railDrag ตาม drive เต็มเกจ รวมลูกเป้าแรกที่รับแรงไถล |
| contact_slide_drag | slide | 1.1 | RO | H/s² | หลังตัดลูกหรือชนจากการกลิ้ง ก่อนเข้าสู่ roll ดู PoolCutTest |
| roll_drag | roll | 0.086 | 0.025–0.25 | H/s² | ช่วง ExpertKind.DRAG ใช้ช่วงกลิ้งใน play คูณ practice.friction และเป็นฐานของ PoolForecast, PoolRoll.freeRoll เมื่อไม่มี Expert ที่ตรงกลุ่ม ดู PoolRollTest |
| rail_normal | object | 0.46 | RO | ratio | ตั้งฉากหลังกลิ้งของลูกเป้าบนโต๊ะหลุมลึก และฐาน cueBank/diagonalBank |
| rail_tangent | object | 0.94 | RO | ratio | แนวสัมผัสคู่กับ rail_normal และฐานผสม cueTangent, driveTangent, soloBank |
| cue_roll_rail_normal | cue | 0.49 | RO | ratio | ลูกขาวกลิ้งช้า อ้างอัตรา 0.539/0.482/0.483 ที่บันทึกในซอร์ส 0.14.13 |
| cue_roll_rail_tangent | cue | 0.76 | RO | ratio | แนวสัมผัสลูกขาวช้า อ้าง 0.861/0.654 ในซอร์สเดียวกัน มีการผสมเมื่อชิ่งเฉียง |
| full_rail_normal | rail | 0.88 | RO | ratio | bounce ผสมตั้งฉากเมื่อ drive/pair มีน้ำหนัก และใช้หารอัตราทแยง |
| full_rail_tangent | rail | 0.85 | RO | ratio | driveTangent ผสมกับ rail_tangent ตามมุมและเวลาถึงขอบ ดู PoolKickForecastTest |
| diagonal_tangent | rail | 0.932 | RO | ratio | firstKick และ slidingDiagonal ปรับสัดส่วนแนวสัมผัสต่อแนวตั้งฉากของชิ่งทแยง |
| quick_cut_tangent | rail | 0.87 | RO | ratio | ผสมจาก impact_tangent เมื่อชิ่งเร็วหลังตัด |
| fast_tangent | rail | 0.98 | RO | ratio | cueBank/driveBank ชิ่งเร็วเฉียดขอบ อ้างข้อมูล 0.15.14 ในซอร์ส |
| early_normal | rail | 0.65 | RO | ratio | ตั้งฉากใกล้สิ้นสุดช่วงไถล ใช้ใน cueBank, firstKick และ Kick.afterCut |
| impact_normal | rail | 0.90 | 0.25–1 | ratio | ความเร็วตั้งฉากเมื่อกระทบก่อนกลิ้งใน bounce และชิ่งลูกเป้าขณะไถล ใช้ช่วงอัตราส่วนของ ExpertKind.NORMAL |
| impact_tangent | rail | 0.80 | 0.25–1 | ratio | แนวสัมผัสตอนกระทบก่อนกลิ้ง รวม soloBank และการผสม quickCut ใช้ช่วง ExpertKind.TANGENT ดู PoolBankTest กรณี fastObliqueBank |
| slow_cue_limit | tracking | 0.46 | RO | H/s | เกณฑ์แยกกลิ้งช้าใน freeRoll, PoolRoll.observe และการผสมชิ่งลูกขาว |
| roll_gap_ms | tracking | 240 | RO | ms | ช่องว่างสูงสุดระหว่างภาพใน freeRoll, PoolRoll และ GridRun รองรับเฟรมมาช้า ดู WP_MOTION_TH |
| contact_tolerance | collision | 0.20 | RO | ratio | ระยะเบี่ยงจากแนวผีเทียบผลรวมรัศมี ใช้ตรวจเส้นขาวและระยะกันชนของ clearTicks |

## รูปทรงและการวัดเพิ่มเติม

| ID | กลุ่ม | ค่าเดิม | ช่วง | หน่วย | จุดใช้และหลักฐาน |
|---|---|---:|---|---|---|
| corner_width | pocket | 0.074 | RO | H | PoolMouths.approach, entry, endNormal และ returnNormal ใช้ปากมุมและแนวลาด ดู PoolMouthsTest |
| side_width | pocket | 0.058 | RO | H | ครึ่งความกว้างปากกลางใน nearClearance และ sideJaw ดู PoolMouthsTest |
| active_fraction | tracking | 263/279 | RO | ratio | GaugeSample แปลงระยะไม้กับเปอร์เซ็นต์เกจ ดู [หลักฐานการวัด](../pool-vision/power-v1.md) |

## ตัวเลขในสูตรและอินพุตนอกทะเบียนหลัก

รายการเสริมนี้แยกจาก ID ที่ส่งให้ edit ได้ ทุกแถวเป็น RO ชื่อใช้ค้นสูตรในไฟล์ ไม่ส่งเป็นพารามิเตอร์ จำนวนรายการหลักจึงไม่ใช่จำนวนค่าทั้งระบบ

| จุดอ้างอิง | ชนิดและหน่วย | ค่าเดิมหรือช่วง | สูตรและแหล่งที่มา |
|---|---|---|---|
| play.step | Int Hz, s, ms | 360, 240–1200, 15 s, 50 ms | rate = max(hz, ceil(2 max(speed,release)/rMin)) จำกัดเวลาจำลองและช่วงบันทึก path |
| play.ball | Int, Double H | 1–16, r 0.014–0.04 เริ่ม 0.025 | โต๊ะ 2×1 และหลุม 6 จุด ตรวจหมายเลขต่างกันใน play |
| play.slip | Double ratio | 2/7, 5/7, 2.5 | Δv จำกัดที่ 2/7 ของ slip, การหมุนจากโมเมนต์ทรงกลม 2mr²/5 |
| play.spinDecay | Double s⁻¹ | 1.25 | exp(−1.25 dt) ต่อก้าว และคงสปิน 0.35 หลังชน |
| play.drive | Double H/s | 4–6 | smoothstep ตามความเร็วและแรง 90–100% แยกแถบ fast 1.8–3.3 ดู play.ramp |
| play.contact | Double H/s, H | 1e−7, 1e−6 | ตัดการชนที่แยกออกและยอมให้ย้อนภายในหนึ่งก้าวในสาขา inStep |
| freeRoll.fit | Int, ms, Double H | ≥8, 560–1100, 10–240, ≥2r | คัดจุดตามเวลาจริง residual ≤ max(0.006,3.5/height), ความเร็วล่าสุด ≥0.08 H/s |
| rollPath.clear | Int, Double H | ≤3 ชิ่ง, 2.6r + margin | ระยะหยุด v²/(2a) ตัดเส้นกำกวมใกล้หลุมและลูกอื่น |
| PoolMouths.slot | Double H | ต่างแกนละ <0.085 | หลุมลึกกลาง 0.018–0.065 มุม 0.003–0.055 ข้อยกเว้นมุมบังได้หนึ่งมุมตาม recessed |
| PoolMouths.entry | Double H | 0.058−0.8r, 0.055−0.35r | ระยะผ่านขอบใกล้/ไกล ตัดกลับใช้ 0.058−0.65r และ 0.055−0.72r มุมเฉียงเผื่อ 0.15r โต๊ะหลุมเรียบใช้ระยะ 1.92r ใน play |
| PullHistory | Int, Double | เริ่มว่าง ช่อง 10% และ 5%, ≥3 ตัวอย่าง | PoolStroke คำนวณค่าเฉลี่ยและความแปรปรวน ≤0.09 เท่าของค่าเฉลี่ยยกกำลังสอง แยก speed และ drag, previewSpeed ใช้จุดเพิ่มขึ้นเท่านั้น |
| MeasuredLaunch | Double H/s, H/s² | (0,10] ทั้งคู่, drag อาจว่าง | PoolForecast.make ใช้ประวัติก่อนช็อต แยก lateRoll ที่ 0.75–1.30 เท่าของ roll_drag และ earlySlide ≥3 เท่า |
| SoloPractice.nominal | Double H/s | 0.71, 0.849, 1.498, 2.70, 5.26 | โค้งปล่อย 25/30/50/75/100% โต๊ะหลุมลึกสปินกลาง ดู SoloPracticeTest |
| PracticeTune | Double ratio, H/s | friction 1 [0.8,1.2], follow 1 [0.7,1.3], bend 0 ±0.6, residual 0 ±0.05 | PracticeFit, StudyCurve และ SoloPractice แยกชุดฝึกจาก signed model, GridFit มี launch สี่ช่วงและ drag ของตัวเอง |
| PoolExpertModel | Double H/s², ratio | DRAG 0.025–0.25, NORMAL/TANGENT 0.25–1 | หกผลลัพธ์แยกลูกขาว/เป้า ใช้ bias, speed/0.5 และ incidence จำกัด 0–1 เฉพาะผลที่ผ่าน holdout จาก PoolExpertEvidence และ PoolExpertTrainer ดู PoolExpertTest |

## การใช้โปรไฟล์และเส้นทางคำนวณ

1. เรียก `PoolStore.livePhysics()` บน worker เมื่อเปิด Lab อ่าน original, current, ข้อมูล Expert และประวัติแรงใน SQLite transaction เดียว ฐานข้อมูล v3 เดิมไม่ต้องแปลงตารางหรือเขียนค่าเริ่มต้น `original()` อ่านสำเนาทางการที่ตรวจ digest แล้วหรือ baseline ที่ฝังในแอป `ACTIVE_OFFICIAL` ใช้เมื่อโมเดลทั้งชุดตรงกับ original หากต่างแม้ใช้เลขรุ่นเดียวกันให้เป็น `ACTIVE_LOCAL`
2. เรียก `lab.edit(mapOf("roll_drag" to .1, "speed" to 2.2))` จะตรวจทุก ID ปฏิเสธค่าที่ไม่ finite และค่านอกช่วงก่อนปัดตาม `Double.rounded()` ห้าตำแหน่ง ไม่ปัดค่าที่สืบทอด หากรายการใดผิด จะไม่เปลี่ยนค่าหรือ revision เลย
3. อ่าน `val input = lab.snapshot()` ครั้งเดียวต่องาน ใช้ `input.model` ทั้งชุดกับ `PoolPhysics.play` หรือ `PoolCourse.measure` การส่งเฉพาะ `input.model.k` เป็นทางเดิมที่ไม่มีค่าเพิ่มเติม งานหลายก้าวต้องถือ snapshot เดียวจนจบ `reset()` คืน active เดิมทันทีโดยงานเก่ายังเห็นค่าเดิมของตน ค่าทดลองมี revision เพิ่มใน session ส่วน original/active มี revision 0
4. `input.preview` ใช้ PoolPreview → PoolPreviewPhysics เช่นเดียวกับ DirectShot เลือกความเร็วจากประวัติที่ผ่านเกณฑ์ก่อนโค้งปล่อยกลางคิวของ SoloPractice ไม่ใช้ Expert ในเส้นช่วยเล็งปกติ `BoardPlan.estimate` รองรับแรงดึงที่ยังไม่สอบเทียบ `PoolForecast.make` ต้องมี MeasuredLaunch ส่วน `input.roll()` สร้าง PoolRoll สำหรับติดตามหลังแทง ใช้ Expert เฉพาะแกนและชนิดลูกที่มีข้อมูล
5. `input.optimizer` ส่งโมเดล ประวัติ และ Expert เดียวกันให้ PoolShotOptimizer ซึ่งเลือกความเร็วจาก PoolExperiment.curve ก่อน PullHistory เว้นแต่ใช้ PracticeTune ชิ่งหลุมลึกใช้ rail_tangent/rail_normal โต๊ะเรียบใช้ 1/cushion การประเมินและ freeze ใช้ PoolForecast.lab ส่วน refine และ preview ใช้ play โดยตรง PoolOpening, PoolAutoPlay, SoloPractice และ GridFit รับโมเดลทั้งชุดด้วย ไม่มีการส่งคำสั่งเล่นเพิ่ม
6. `PoolCourse.measure` ใช้โมเดลเดียวทั้งสองจังหวะ ส่วน PracticeTable สร้างผลอ้างอิงแยกที่ 900 Hz ด้วย 2.24/0.64/0.82/0.95/0.12 คงการเรียนรู้และเกณฑ์อนุมัติของ PoolLearning, PoolStore.installOfficial และ rollback ตามเดิม `PoolExpertEvidence` เก็บจาก observation ที่เข้าหลักเกณฑ์เท่านั้น
7. บันทึกโดยตรงด้วย `store.saveLiveExperiment(input.profile)` เฉพาะแถว `state/wp-live-experiment` ในฐานข้อมูลส่วนตัว WP ตรวจ active ใน transaction ซ้ำก่อนเขียน ไม่เขียน current, official, wp-original, pull-history, physics-expert-v1, grid, records หรือ outbox เปิด Lab ใหม่จะเริ่มที่ active เสมอ ต้องเรียก `resume()` เองเพื่อใช้สำเนาที่อ่านตอนเปิด ถ้าแถวเสียหรือเข้าไม่ได้จะได้ `rejectedSave=true` และไม่มี saved การ reset ไม่ลบสำเนา

### สัญญารุ่นและการเพิ่มกลุ่ม

- [PoolPhysicsProfile](../app/src/main/java/com/wutflow/app/pool/PoolPhysicsProfile.kt) ใช้ game=pool, schema=1, dynamics=wp-play-v1, appCode และ model.version ตรงกัน เก็บ units ตาม ID, origin, revision, base digest, edits เฉพาะส่วนต่าง และ digest ของผลลัพธ์ SHA-256 คำนวณจากข้อมูลเรียงตามทะเบียนและบิต Double รวม PracticeTune แยกจากข้อมูลวัด ใช้ตรวจข้อมูลเสียและความเข้ากันได้ การยืนยันรุ่นทางการยังต้องผ่านลายเซ็น PoolRelease
- การเพิ่มค่าที่อยู่นอกห้าช่องทำได้ในทุกกลุ่มผ่าน PoolParameter และ PoolDynamics ระบุชนิด หน่วย และแหล่งที่มาก่อน เปิดช่วงแก้ไขต่อเมื่อเชื่อมจุดอ่านทุกสาขาของสูตรและมี fixture แสดงผลที่เปลี่ยน ดึงค่าจาก input.dynamics ก่อนเข้า loop คง RO สำหรับค่าที่ยังไม่มีการเชื่อม ปรับ dynamics เมื่อความหมายของสูตรเปลี่ยน และเพิ่ม schema พร้อม migration เมื่อต้องเปลี่ยนรูปแบบข้อมูล ค่าที่ไม่เข้ากันจะไม่ถูกใช้เอง
- ตัวอย่างผลที่ต้องแยกในการทดสอบคือการเปลี่ยน drag ไม่มีผลเมื่อใช้ drag วัดที่ระบุชัด ส่วนการเปลี่ยน roll_drag เห็นผลเมื่อกลิ้งบนผ้าหลุมลึกและไม่มี Expert ด้านแรงหน่วงมาทับ ตรวจ [PoolPhysicsProfileTest](../app/src/test/java/com/wutflow/app/pool/PoolPhysicsProfileTest.kt) และ [PoolRemoteStoreTest](../app/src/androidTest/java/com/wutflow/app/pool/PoolRemoteStoreTest.kt) การเปิดหน้าปรับค่าและการสลับเส้นแบบสดอยู่ใน Phase 02

## เงื่อนไขชิ่งต่อเนื่องของลูกขาวเดี่ยวที่แรงราว 75%

เกณฑ์การผสมน้ำหนักอยู่ใน [คู่มือสูตรกลาง](WP_FORMULA_SYNC_TH.md) ค่าต่อไปนี้อธิบายกรณีที่มีน้ำหนักเต็ม

- ขณะไถลใช้ `centre_slide_drag` กับกฎ 2/7 เมื่อกลิ้งล้วนยังใช้ `roll_drag` หลังสัมผัสขอบ นำการหมุนเดิมมาคำนวณการไถลต่อพร้อมเพิ่มความเร็วผิวตามแนวตั้งฉาก 0.39 เท่าของความเร็วขาเข้าในแนวนี้
- ขอบตรงใช้ `impact_normal − 0.05` ในแนวตั้งฉาก ปลายขอบโค้งที่ตรวจเป็น jaw ใช้ `impact_normal − 0.15` แนวขนานหักความเร็วสัมพัทธ์คูณ `1 − impact_tangent` จำกัดขนาดที่ 0.15 เท่าของความเร็วตั้งฉากและลดลงครึ่งหนึ่งที่ jaw เก็บผลของแรงตามแนวขนานไว้เป็นความเร็วผิวจากการหมุนรอบแกนตั้ง คูณการเปลี่ยนความเร็วด้วย 2.5 แล้วลดตามเวลาที่อัตรา 1.25 ต่อวินาที จำกัดความเร็วออกตามเพดานของตัวคำนวณ
- หลังตรวจว่าลูกไม่ผ่านช่องกลาง หากวิถีเฉียงข้ามกึ่งกลางและไม่พ้นขอบไกล ให้สะท้อนกับผิวเอียงของปากหลุมด้วย `early_normal` การชิ่งขอบยาวแล้วผ่านปากหลุมมุมใกล้ขอบสั้นในเวลาติดกันลดองค์ประกอบที่ตีออกห่างมุมในการตรวจช่องผ่าน ผลเต็มถึง 100 ms และหมดที่ 160 ms คงการตรวจระยะห่างทั้งสองชั้นไว้
- ค่าคงที่ข้างต้นเป็นค่าฟิตกับคลิปเดียว การหมุนรอบแกนตั้งเป็นตัวแปรในแบบจำลอง ภาพลูกขาวไม่ให้ข้อมูลการหมุนโดยตรง การทดลองสูตรกลางต้องตรวจทั้งหลุมที่ทายผิดและจุดหยุดทุกครั้ง
