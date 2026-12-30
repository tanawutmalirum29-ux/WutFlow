# WG — Offline acceptance and device gate

## ขอบเขตของหลักฐาน

รายงานนี้ทดสอบโค้ด WG ของ WutFlow จริงจาก `WgEngine`, `WgKnowledge` และ
`WgDispatchPolicy` ด้วยชุดข้อมูลสังเคราะห์ (pure Kotlin/JVM) โดย **ไม่ได้เปิด
Gardenscapes, Redfinger, แตะเกมจริง หรือซื้ออะไรจริง**. ผล 120 ด่านด้านล่างคือ
เหตุการณ์จบรอบที่ตัวจำลองส่งมา ไม่ใช่อัตราชนะในเกมจริง และไม่รับประกันว่า
ผู้ใช้จะไม่แพ้ในเกมจริง.

## Replay harness

`app/src/test/java/com/wutflow/app/gardens/WgReplayAcceptanceTest.kt`

- Controller ใช้ implementation จริง ไม่เขียน state machine ซ้ำใน Python.
- แหล่ง observation จำลอง deterministic: package, scene, ความมั่นใจ,
  control จุด normalized, เป้าหมายและจำนวนที่เหลือ, moves, darts, เหรียญ,
  ราคา, หัวข้อ booster, สถานะ dart armed และใบเสร็จยืนยัน.
- ทุก action ที่ออกจาก engine ต้องผ่าน `WgDispatchPolicy.points` ที่เป็น
  last-mile gate จริงของ runtime ด้วย `requireBounds=true` และกรอบ control/cell ที่ระบุชัด;
  แผงทดสอบไม่มี Android gesture transport.
- ทุก action ถูกป้อน observation ID ซ้ำเพื่อยืนยันว่าไม่ออกคำสั่งซ้ำ.
- กำหนด frame ID เป็น timestamp สังเคราะห์จากต้นวันถึง 86,400,001 ms
  (120 ช่องเวลา ช่องละ 12 นาที). Engine ใช้ ID เพื่อจัดลำดับภาพ ไม่ใช่
  timer; เพิ่มกรณี PAUSED/LOADING 86,400 observation ที่ห่างกันหนึ่งวินาที
  จำลองระหว่างรอ receipt โดยไม่ส่งคำสั่งซ้ำ. ทั้งสองกรณี **ไม่ใช่** การรันค้าง
  24 ชั่วโมงหรือการวัดแบตเตอรี่.

### Happy-path deterministic replay

| ตัววัดจาก fixture | ผล |
|---|---:|
| ด่านที่จำลองต่อเนื่องใน runtime logic เดียว | 120 |
| เหตุการณ์เริ่มด่านที่ engine นับ | 120 |
| เหตุการณ์ victory สังเคราะห์ที่ engine ยืนยัน | 120 |
| เหตุการณ์ defeat ที่ fixture นี้ส่ง | 0 |
| การตัดสินใจ action ที่ผ่าน last-mile policy | 1,840 |
| การซื้อด้วยเหรียญเกมจำลองที่ได้รับ receipt ตรงยอด | 280 |
| เหรียญจำลองที่ใช้ | 16,600 |
| การใช้ dart ที่ receipt ยืนยัน | 240 |
| Gesture ที่ส่งไปยังเกมจริง | 0 |
| การซื้อเงินจริงหรือเหรียญจริง | 0 |

แต่ละด่านเลือก booster ทั้งสามอันก่อน Play, ทุกด่านทดสอบเติม moves และ darts
อย่างละหนึ่งครั้ง, 40 ด่านทดสอบ booster แบบราคาเหรียญที่ยืนยันได้.
มีทั้งใบเสร็จแบบซื้อจบในหน้าจอเดียวและแบบยืนยันซ้ำ, ไม่นับการซื้อจนกว่ายอดเหรียญ
ลดเท่าราคาและ resource/สถานะ booster เปลี่ยนตามที่คาด. หลังเล็ง dart
fixture เปลี่ยนตำแหน่งเป้าหมายเพื่อยืนยันว่าเลือกจากกระดานล่าสุด ไม่กดพิกัดเก่า.
การเปลี่ยน counts เป็นศูนย์ **ไม่ใช่** victory; ต้องพบฉาก victory แยกก่อนจึงไป
reward/เริ่มด่านถัดไปได้. ไม่มี retry/close ใน decision ของ fixture.

### Negative / recovery scenarios

| กรณี | ข้อกำหนดที่ assertion ตรวจ |
|---|---|
| ราคา/สกุลเงิน/ยอดคงเหลือไม่ทราบ, เงินจริง, เหรียญไม่พอหรือไม่เหลือ reserve | ไม่อนุญาตแตะซื้อ |
| booster ราคาไม่ทราบ หรือราคาเหรียญแต่สกุลเงินไม่ยืนยัน | ไม่กดเลือกเพื่อซื้อแบบเดา |
| ราคา/ยอดยืนยันไม่ตรงกับ quote | ไม่ส่งปุ่ม Confirm |
| receipt ไม่ตรงยอดหรือผลเพิ่ม resource ไม่ยืนยัน | ไม่ซื้อซ้ำ, ไม่บันทึกการใช้เหรียญ, BLOCKED |
| PAUSED / LOADING ระหว่างรอ receipt | ไม่ทำ action และไม่ยกเลิก pending เพื่อซื้อซ้ำ |
| defeat, HOME หรือหน้าเตรียมที่โผล่ก่อน victory | หยุด ไม่ retry/close/restart |
| package อื่น, ภาพไม่ stable, confidence ต่ำ/NaN, frame ซ้ำหรือล้าหลัง | ไม่แตะ |
| ข้อมูลเรียนรู้เคยสำเร็จ แต่ภาพ/ราคาไม่ยืนยัน | คะแนนเรียนรู้ไม่ปลด guard |
| ด่านเปลี่ยนหรือกลับ HOME ก่อน Play receipt | ไม่เริ่มรอบใหม่ |
| ภาพว่าง, malformed, external payment และ modal สีเลียนแบบ | ไม่มี action ที่อนุญาตจาก vision+engine |
| เป้าหมายขาด, count ติดลบ, พิกัดเก่า, cell ซ้ำ/ความมั่นใจต่ำ/NaN | ไม่ใช้ตำแหน่งที่ไม่ยืนยัน; รอหรือหยุด |
| fallback match-3 | เลือกเฉพาะคู่ติดกันที่สร้าง match จริงจากข้อมูล; ต้องมี move receipt |
| last-mile gate | ปฏิเสธ scene/control/point ไม่ตรง, ทับ bubble หรือสไลด์ผ่าน bubble, เงินจริง, ราคาไม่ยืนยัน, dart ไม่ armed หรือ target ไม่ตรง, swipe ไม่ถูกต้อง |
| geometry | ทดสอบ normalized point -> pixel บน 720×1280, 1080×1920, 1920×1080, 1536×2048 แบบจำลอง |

### วิธีรันซ้ำ

เมื่อ Android Gradle plugin และ SDK ครบ ให้ใช้คำสั่ง CI ของโปรเจกต์:

```bash
./gradlew --no-daemon --console=plain :app:testDebugUnitTest --tests 'com.wutflow.app.gardens.WgReplayAcceptanceTest'
./gradlew --no-daemon --console=plain --build-cache --continue :app:testDebugUnitTest --rerun :app:compileDebugAndroidTestKotlin
./gradlew --no-daemon --console=plain :app:lintDebug
```

ทดแทนเพื่อวัดเฉพาะ pure Kotlin เมื่อ Android Gradle ติดขัดได้ด้วย
Kotlin/JVM compiler 2.2.21 + JUnit 4.13.2 (ไม่รวม Android runtime):
compile `WgModels.kt`, `WgEngine.kt`, `WgKnowledge.kt`,
`WgDispatchPolicy.kt`, `WgVision.kt` และ test ข้างต้นใน module เดียวกัน, แล้วรัน
`org.junit.runner.JUnitCore com.wutflow.app.gardens.WgReplayAcceptanceTest`.

ผลรอบ JVM รวม: **37 tests ผ่าน** ด้วย Java 21 และ compiler 2.2.21
(16 replay/dispatch strict bounds + synthetic vision guard, 9 engine, 2 knowledge, 1 private replay 7 ภาพ, 9 capture lease รวม regression
WF/WP และแยก WG), ผล replay ตามตาราง. JUnit execution 8.775 วินาทีในรอบรวม.
ทดสอบ `WgVision` ด้วย blank/malformed/external-payment/color-decoy frames ในรอบนี้
ด้วย และมี private screenshot replay แยกตามหัวข้อถัดไป. ตรวจ SHA-256 ของ
ไฟล์ pure source/test ก่อน compile และหลัง JUnit ตรงกันทุกไฟล์.
ไม่ใช้ fixture นี้แทน Android lint, instrumentation, การทดสอบ vision
หรือการตรวจ APK ที่ลงนาม. รายงาน Android Gradle และ release แยกต่างหาก.

## Supplied screenshot replay (private)

`WgVisionReplayTest` อ่านภาพอ้างอิงที่ผู้ใช้อัปโหลดในพื้นที่ชั่วคราวเมื่อกำหนด
`WG_REPLAY_DIR` (ไม่เก็บไฟล์ภาพจริงใน Git). ตรวจ 7 ฉาก: เตรียมด่าน, กระดาน,
เล็ง dart, Rainbow coin confirmation, Darts coin offer, เติม moves, Victory.
ตรวจภาพซ้ำสองครั้ง ความ stable และ detected bounds ของ control.
รายละเอียดและข้อจำกัดของ detector ดู [WG-VISION.md](WG-VISION.md).

บนภาพตัวอย่างกระดานที่อ่านได้: 21 moves, 2 darts, 19 cells ที่ตรวจตำแหน่งได้.
ตัวอย่าง Rainbow/Continue ราคา 900 เหรียญ และ Darts 3900 เหรียญ.
อย่างไรก็ตาม **ยังไม่มีหลักฐานอ่านเป้าหมายครบ, สถานะเลือก booster ทุกอัน,
ยอดคงเหลือของ Darts ทุกฉาก หรือ receipt หลังการซื้อจริงทุกแบบ**;
ระบบต้อง WAIT/BLOCKED เมื่อข้อมูลขาด ไม่อนุญาตเดาปุ่มหรือซื้อ.

## Release/device acceptance gate (ยังไม่ผ่านจากการทดสอบสังเคราะห์)

ตรวจบนเครื่องจริงหรือ Redfinger ที่ผู้ใช้ยืนยันอนุญาตแยกต่างหาก โดยเริ่มแบบไม่
ส่ง gesture และไม่ใช้เงินจริง:

1. ตรวจ package foreground, Capture/Accessibility consent, การแยก WG จาก WF/WP,
   overlay เคลื่อนออกจากเป้าหมาย และหยุด capture ได้จริง.
2. ดูภาพจริงหลายความละเอียด/หลายภาษา: ยืนยันรูปเป้าหมายและ counters, price,
   สกุลเงิน, ด่าน, ปุ่ม booster/Play, modal เติม moves/darts, victory/reward.
   ถ้าราคาไม่อ่านได้หรือ modal ไม่แน่ใจต้อง WAIT/BLOCKED.
3. ตรวจจับภาพหลัง pause/network lag/การกลับ foreground/หมุนหน้าจอว่าห้ามใช้
   frame เก่าหรือคำสั่งสะสม, ไม่มี duplicate gesture, ไม่ซื้อซ้ำหลัง receipt ไม่ชัด.
4. ทำ dry run จากภาพที่แยกได้ครบก่อนอนุญาตใช้เหรียญเกมจริง. หากผู้ใช้อนุญาต
   จึงค่อยทดสอบการใช้เหรียญในขอบเขตที่กำหนด; ไม่อนุญาตเงินจริง.
5. เก็บผลจำนวนรอบจริง, อัตราชนะจริง, การใช้เหรียญจริง, CPU/RAM/อุณหภูมิ,
   เวลา และ interrupt/reconnect จากเครื่องจริง. ห้ามใช้ 120 synthetic victory
   หรือ 24h virtual frame IDs แทนผลนี้.

สภาพแวดล้อมที่ตรวจ: Java 21 ใช้งานได้; มี Android platform-tools adb
37.0.3 จาก SDK ที่ติดตั้งเพื่อการ build. คำสั่ง `adb devices -l`
เมื่อกำหนด Home ไปพื้นที่เขียนได้ แสดงรายการว่าง (ไม่มี device เชื่อมต่อ).
ไม่พบ Android Emulator executable และ `/dev/kvm` ไม่มี.
ยังไม่ได้ต่อโทรศัพท์/Redfinger; ไม่มีหลักฐาน real gesture, physical
screen capture, Android audio/network lifecycle หรือ 24-hour soak.

## Follow-up: selected boosters and level button (19:31 Bangkok)

Replayed the new actual before/after setup references and HOME frame (10 distinct real supplied positive screenshots total). Paired state recognized selected={2} then selected={1,2,3}; planner replays 1→3→Play without toggling timed unlimited Rainbow Blast. Synthetic variants remove check/∞ or level-number evidence (no tap), change garden background (same detected button bounds), and replace a captured digit (19002→19000). Combined final pure JVM checks **43/43** passed; 120 synthetic rounds remain unchanged (not actual play). Prior draft Android APK and independent device CI passed on head `6936351`; this follow-up has to be checked on its own SHA. No APK released, no real actions. See [visual report](WG-VISION.md).

## Follow-up: goal HUD and fish stages (19:43 Bangkok)

User clarified that the post-action progress authority is the left HUD target count/checkmark, not the animation or individual pieces disappearing. Current engine accepts verified stable unarmed target reduction, refuses hidden/missing goal evidence as a zero, and keeps exact coin/receipt guard. Fish ordinal tie-break favors closer-to-collection stage, never claims a known number of hits.

Actual reference readouts: (moves/darts) 26/0, 25/0, 24/3; box 10/10/10, owl 60/54/47, bone 10/0/0, fish 12/12/12. Four actual cropped fish stages classified correctly, full board/armed pair re-localized 81 detected row/cell patches. See [vision report](WG-VISION.md). Combined standalone JVM **49/49 passed** (15 engine, 2 knowledge, 16 replay/fault, 7 private vision, 9 capture lease); 6.32s JUnit time. No actual action or spend. Unknown target designs, independent accuracy and real Redfinger are still unverified. Earlier home/booster SHA `a46758c` passed Android APK CI and independent device checks; this update requires exact new CI.

## Follow-up: six fish stages and generic obstacle strategy (19:52 Bangkok)

The owner clarified six visually distinct stages and requested fewer manually labelled training examples. The planner still prefers observed target-associated rows; only if none are visible can it select a positively distinguished nonordinary object with verified board bounds. Unclassified appearances are passive fingerprints, not tap authority; ordinary fruit, unrelated HUD regions, unverified geometry, and missing goal numbers do not authorize an action. A generic appearance is suppressed after three complete HUD receipts with no goal reduction; any confirmed goal progress clears these per-level misses. The last-mile dispatcher independently enforces the board/armed/target-or-obstacle conditions. Row-level correlations are weak ranking evidence, not proof of causality.

Combined standalone JVM **53/53 passed** (17 engine, 2 knowledge, 16 replay/fault, 9 private vision, 9 capture lease), 7.424s JUnit. Actual full boards at 23/22 moves distinguish opened fish packets from two separate fish; their goal count remains 12. Synthetic structural positive/negative fixtures distinguish a bounded rectangular obstacle from an ambiguous round object. Unknown goal icon OCR, independent real-world accuracy, full gameplay and actual Redfinger endurance remain unverified. No live actions or purchases were executed.
