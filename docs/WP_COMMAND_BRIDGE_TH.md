# WP Live Physics Lab — Phase 04: Command Bridge v1

ฐาน PR #224 `0d535f325fb2def8559e527c438949247c29f9d1` (Phase 01) จากแผน #223; branch `feat/wp-live-lab-p04` เปรียบเทียบ main. ไม่มีการแก้หน้าจอ Phase 02/03 หรือสร้าง replay อีกชุด. ยังไม่ใช่ release/APK.

## IPC และสิทธิ์

- Android explicit bound service: package `com.wutflow.app`, class `com.wutflow.app.pool.bridge.WpCommandService`, descriptor `com.wutflow.app.WP_COMMAND_V1`. ไม่มี public port, URL endpoint, file path, shell, script, input injection หรือคำสั่งยิง.
- ทุก transaction ตรวจ Binder UID, package เดียว `dev.wut.browser`, current APK signer SHA-256 ตรงกับ cert ทางการจาก Wut-Browser main `afcc8207349ec879164054e5b60f4bda883c68d3` ใน docs/UPDATES.md (ไม่อนุญาต debug key, shared UID หรือ signer อื่น). หาก rotate cert ต้องแก้ allowlist ผ่าน review/release ตามปกติ.
- Phase 05 เริ่ม Activity `com.wutflow.app.pool.bridge.WpRemoteConsentActivity` ด้วย explicit Intent และ startActivityForResult, extras `sessionId`, `deviceId` ของ peer ที่จับคู่จริง; WutFlow ตรวจ callingPackage/cert และให้เจ้าของเลือก READ หรือ EXPERIMENT สูงสุด 30 นาที โดยไม่ล็อกอินเพิ่ม. ต้องแสดง notification หยุดได้; ถ้าปิดสิทธิ์แจ้งเตือนจะปฏิเสธ/ถอนสิทธิ์. ไม่มี grant ค้างข้าม process death.
- Phase 05 ต้องส่ง Binder lease จาก Host ที่เซ็นถูกต้องทุกคำสั่ง. สัญญา callback ด้านล่าง; ตรวจ `PrivateHost.kt` / `PeerGrants` ของ WutBrowser: ใช้ grant ปัจจุบันที่ยังไม่ pause/revoke และผูก peer/session/scope ที่ได้รับ consent จริง. ห้ามรับค่า authorization ที่ browser ส่งมาเอง. Host เดิมยังไม่มี callback นี้ ดังนั้น Phase 04 **ไม่เปิด remote ให้ Host เดิม**.
- เมื่อหลุด/lease ตาย ยกเลิกงานต่อเนื่องของ session, คง owner consent และ request history จนหมดอายุหรือ owner stop. ส่ง lease ใหม่หลัง reconnect ได้เมื่อ scope/session/device ยังตรงและ grant เดิมยังใช้ได้. Explicit disconnect ต้องใช้ lease เดิม. Owner stop เพิกถอนทันทีและต้องขอ grant ใหม่. ห้ามใช้คำสั่งเก่าซ้ำเพื่อ resync.
- การเรียก callback จำกัด 2 วินาที, pool สูงสุด 2 งาน; timeout/exception/dead binder ปฏิเสธ ไม่ fallback ไปใช้ภาพ. Extension ต้องไม่ block และต้องตรวจ expiry/cancellation ที่จุด commit ของ worker; stopRemote ต้องยกเลิก/ไม่ commit งานที่ค้างจริง.

## Wire contract

Parcel command (transaction `FIRST_CALL_TRANSACTION=1`): writeInterfaceToken, writeString(JSON), writeStrongBinder(lease). Synchronous reply: readException(), readString() เป็น ACK JSON. ห้ามส่ง oneway. Transaction 2: interface token + lease Binder → disconnect ACK. Callback lease descriptor `dev.wut.browser.WP_PAIRING_LEASE_V1`, tx 1: interface token, sessionId (String), deviceId (String), scope.name (String), expiryMs (Long); reply writeNoException และ writeInt(1 เฉพาะเมื่อ live pairing & scope ยังได้รับอนุญาต; 0 ไม่อนุญาต). Callback ไม่ต้องเข้าถึง UI ไม่ต้องส่งภาพ และต้องตอบจากสถานะ host ฝั่งเดียวกัน.

ตัวอย่างคำสั่ง (expiryMs ต้องสร้างจากเวลาจริงตอนส่ง ไม่ใช่คัดลอกเลขนี้):
```json
{"version":1,"gameId":"pool","sessionId":"session-1","deviceId":"device-1","requestId":"req-001","command":"setParameters","expectedRevision":0,"expiryMs":1790000000000,"args":{"parameters":{"drag":0.62}}}
```
JSON strict ≤32 KiB; depth ≤16; ไม่รับ duplicate key, trailing bytes, คำสั่งนอก allowlist; ID เป็น ASCII 1–128 ตัว. Expiry epoch milliseconds ในอนาคตไม่เกิน 30s. Revision เป็นจำนวนเต็ม nonnegative; -1 ใช้ได้เฉพาะ read/stop. request ID ใช้ครั้งเดียวต่อ consent แม้คำสั่งผิดหรือ ACK หาย; cache 16,384 ID จากนั้น BUSY ให้หยุด/ขอ session ใหม่. เมื่อ ACK หายให้อ่าน getProfile ด้วย ID ใหม่ และห้ามส่ง mutation ซ้ำอัตโนมัติ.

ACK มี version/gameId/requestId/ok/status/appliedRevision/snapshotId/frameId/result. Error เช่น NOT_AUTHORIZED, READ_ONLY, EXPIRED, DUPLICATE_REQUEST, STALE_REVISION, WRONG_GAME, MALFORMED_JSON, UNSUPPORTED_VERSION, INVALID_PARAMETERS, UNSUPPORTED, NOT_READY, CONTROLLER_ERROR, BUSY. requestId อาจ null เมื่อ parse ไม่สำเร็จ. appliedRevision null ถ้าไม่มี controller/ไม่ได้รับสิทธิ์. snapshot/frame ID ต้องมาจากงานจริงหรือ null เท่านั้น.

| คำสั่ง | Scope | args / ผล |
|---|---|---|
| getStatus | READ | {} → readiness, capabilities, scope, session/device, revision |
| getSchema | READ | {} → registry จริง 31 IDs, editable 10 |
| getProfile | READ | {} → โปรไฟล์จริง, digest/baseDigest, ค่า parameter ทุก ID |
| setParameters | EXPERIMENT | {parameters:{id:number,...}} → validate ทั้งชุดก่อน edit atomic |
| resetExperiment | EXPERIMENT | {} → reset เป็น active profile |
| saveExperiment | EXPERIMENT | {} → เรียก persistence ของ Phase 02; ไม่มี promotion |
| preview / freezeSnapshot / replayShot | EXPERIMENT | extension Phase 02/03; NOT_READY หากภาพหรือ replay ยังไม่พร้อม |
| getComparison | READ | extension Phase 03; คืน index หรือผลจริงที่พร้อม |
| stop | READ/EXPERIMENT | {} → revoke + cancel; ไม่ re-enable เอง |

## Integration ของผู้รวมงาน

1. Phase 02 เป็นเจ้าของ `PoolLiveLab` instance เดียว ใช้ `WpBridgeRuntime.install(PoolLabCommandController(lab, save = { store.saveLiveExperiment(it) }, extension = ...))` เมื่อ editor/controller พร้อม (ปรับ callback ตาม signature จริงของ PoolStore). uninstall instance เดิมเมื่อปิด Lab; install/reinstall ถอน grant เก่า. ไม่สร้าง Lab ใหม่จาก Service. ไม่มี service/controller → NOT_READY, getStatus.ready=false.
2. Controller adapter lock ที่ monitor เดียวกับ lab.edit/reset/resume; local edits ต้องใช้เมธอดเหล่านี้. `commandRevision()` คือ monotonic mutation token ซึ่งเพิ่มทั้ง edit/reset/resume; `profileRevision` ใน payload เป็น revision ของ snapshot ที่เลือก (อาจต่างกันหลัง reset/resume). expectedRevision ใช้ appliedRevision/commandRevision เท่านั้น. Phase02 ต้อง refresh UI/cache จาก snapshot/revision เดียวกันและให้ worker ตรวจ revision ตอน publish; ไม่ใช้ model.k อย่างเดียว.
3. Phase 03 implement `WpLabExtension` บน controller เดิม, ประกาศเฉพาะ capability ที่พร้อม. คืน WpReply จากผลจริง; snapshotId/frameId ให้ตรงกับ observation/prediction จริง ถ้าไม่มี frame/งานจริง NOT_READY. กำหนด validation args/size ต่อคำสั่ง, จำกัดเวลา, ไม่สร้าง shot หรือผล replay ปลอม. Worker ที่ asynchronous ต้องผูก session/request/revision/expiry และ stopRemote ยกเลิกก่อน commit; no automatic gameplay.
4. Phase 05 ใน repo WutBrowser จัด explicit bind, lease และ existing encrypted/pairing channel, ไม่ส่ง token ลง DOM, capability negotiation และ reconnect resync; ส่งเฉพาะผลที่ได้รับจริง. ยังต้องทดสอบ Android/Redfinger สองแอปที่เซ็นจริง.
5. Signed model/ค่าปกติไม่เปลี่ยน; edit immutable experiment, save ผ่าน callback ลงช่องแยกเดิม. Rollback คือ reset/ปิด Lab; ไม่มี schema migration เพิ่ม. ใช้เลขเวอร์ชันจาก Phase01 ฐาน ไม่เพิ่มเลขซ้ำกับ Phase02/03; ผู้รวมงานเลือกเลข consolidated release.

## Phase 01–04 consolidated integration (PR #225)

- เปิด Local Live Physics Lab ใน WutFlow หนึ่งครั้งเพื่อ install controller จริง; ปิด Lab จะ uninstall และถอน grant; ย่อหน้าต่างได้โดยไม่ต้องปิด Lab. เจ้าของยังยืนยันการจับคู่ใน WutBrowser/consent แยก. Phase 05 ไม่ต้องกดหน้า UI ผ่านภาพ: setParameters → ACK ตัวเลข/revision จาก lab เดียวกับ local UI; คิวทำนายใหม่ไม่ต้องรอ stream เฟรมใหม่เมื่อใช้ snapshot ที่พักแล้ว
- preview args {}: คืนเส้น A/B ที่คำนวณเสร็จของ command revision เดียวกับ table actual snapshot; NOT_READY ระหว่างรอ, ใช้ requestId ใหม่เมื่อ poll. result มี frameId/snapshotId, frozen, powerPct, units H (แกน x 0..2 y 0..1), tablePx, complete, profileDigest, original/experimental.lines (index, cue, potted, points). ไม่ส่ง media ผ่าน RPC
- freezeSnapshot args {"frozen":true} (default true) หรือ false: พักภาพที่ยืนยันได้ หรือคืนภาพสดล้าง snapshot เก่า; ACK มี frozen และ IDs จริง, ไม่มีภาพเมื่อสั่งพักให้ NOT_READY. ช่วงลูกเคลื่อนหรือภาพไม่ชัด active live snapshot ถูก invalidated
- getComparison args {}: index ช็อตภาพจริงใน SQLite ส่วนตัวล่าสุด; args {"shotId":"..."} อ่านผล A/B ที่เสร็จแล้วของ session/revision นี้. replayShot args {"shotId":"..."}: คิว worker หนึ่งงาน, คืน NOT_READY + queued=true ขณะรอ, poll getComparison ด้วย requestId ใหม่. ผลออกจาก replay จริงเท่านั้นและระบุสถานะการวัดที่ Phase 03 รับรอง. หากขนาด reply มากกว่า 192 KiB จะส่ง metrics พร้อม traceOmitted=true (หรือ NOT_READY/reason REPLY_TOO_LARGE หากยังใหญ่เกิน), ไม่แอบลดตัวอย่างแล้วอ้างว่า trace ครบ. Stop/revoke/disconnect ทำให้ผลค้างไม่ถูก publish; การเปลี่ยน revision ทำให้ผลเก่าไม่ผ่าน
- Local/remote แก้ immutable profile เดียวกันและ undo/redo ประวัติเดียวกัน; commandRevision ใช้ token Monotonic จาก lab. การ save ไม่ promote ไปยัง signed official.
- ยังต้อง Phase 05 ให้ WutBrowser implement signed Host lease + external UI + tests บนเครื่องจริง. การอนุญาต remote 30 นาทีเป็นขอบเขต consent ไม่ใช่การจำกัดจำนวน/เวลาฝึกฟิสิกส์ทั่วไป.

## การตรวจรับ
ดูผลและข้อจำกัดในบันทึกส่งต่องาน Phase 04. ไม่มีการรอ CI, merge main หรือสร้าง APK.
