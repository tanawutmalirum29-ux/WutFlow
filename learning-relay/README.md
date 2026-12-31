# WutFlow learning relay

This service is a deliberately anonymous write-only intake for individually confirmed game-object crops, not a login or a model-serving API. The app is usable offline without opting in. Sharing requires explicit consent; no identity, screenshot, account password, GitHub token, farm position or device identifier is submitted. Raw crop/label data is private to the owner. Never place the relay's admin token, GitHub credentials or raw learning samples into the public WutFlow repository.

- Public: `GET /health`, `POST /v1/submit` with confirmed schema 1 payload and `Idempotency-Key` equal to the exact SHA-256 of the JSON bytes. A success acknowledges durable queue receipt, not approval for training. Retries are idempotent. Invalid content and service failure leave the device's local data intact.
- Limits: 1.5 MB per JSON, 60 accepted examples per UTC day, 30 per network/day (rotating HMAC, no raw address stored), 120 undelivered at once. No public read endpoint or CORS allowance. Content is still untrusted; curator validates actual PNG decoding and recomputes the embedding.
- Owner-only: `GET /admin/v1/next` with a server-only bearer secret returns the oldest queued record and `X-WutFlow-SHA256`. Commit exact verified bytes to the private `WutFlow-Learning` repo as `review-inbox/<sha256>.json`; verify the committed bytes and private visibility before acknowledging via `POST /admin/v1/ack/<sha256>`. Ack removes the queued payload but retains its receipt. Never acknowledge failed, corrupted or unverified transfers. Test using synthetic data, never public/private user images in logs.
- The service cannot change the official AI. Review the private captures, then use `tools/import_review_inbox.py` to build a curated candidate, run regressions and sign the AI release as usual.

Test locally with Node 24: `node --test learning-relay/worker.test.mjs` from the repository root. Deploy to the dedicated account/Worker/D1 binding only; the admin secret is supplied through Wrangler secret administration outside git. Never change other Workers, billing, or database deployments.

## Explicit video review (separate queue)

After a real recorded session stops and Android publishes a playable clip, the app offers to send that one clip. For Hay Day there is no auto-upload, previous-file fallback, sign-in, account ID, farm coordinates or credentials. V2 stages 8 MiB parts in an isolated private Standard R2 bucket, without an application-imposed clip size, duration, daily count, network count, active queue count or staging-byte quota. Confirmed crop intake likewise has no submission-count quota. Existing legacy V1 protocol has its original 64 MiB D1 schema (current clients use V2); it no longer imposes count quotas. Abandoned uploads expire after one hour of inactivity, renewed by accepted chunks; they never become review records. Actual Cloudflare/GitHub service limits and usage charges still apply. Uploading uses random clip-scoped secret, chunk hashes and final byte-count validation. Private admin endpoints yield metadata and individual chunks. The reviewer reads the selected game directly from private R2/D1 through the game-scoped read-only endpoint and verifies the full hashes and playable MP4. No new clips are copied to GitHub. The owner acknowledges (and deletes chunks and trace) only after explicit authorized review/retention handling. Never copy videos into the public repository or use them as auto-training material. Apply the additive `video-large-schema.sql` migration through D1 administration, or the owner-authenticated fixed `POST /admin/v2/video/setup` after deploying this version. No arbitrary SQL endpoint. No new paid service or public video access.

## Retention after review
New confirmed crop JSON is an asset in the private monthly `learning-crops-YYYY-MM` release, not a Git commit. Historical videos and JSON that were previously exported to GitHub are in private `recordings-YYYY-MM` and `wp-recordings-YYYY-MM` releases. New video intake remains in private R2/D1. After the respective diagnosis and verified code fix, or confirmed curated training and signed official AI release, the owner records a non-media receipt with exact source hashes and the fix commit and deletes only the consumed assets. Never delete on intake or failed experiments. Previously committed crop files require separate history handling; do not rewrite repository history.

## WP physics traces

WP and WF use the existing V2 queue. New clips stay in private R2 and their exact trace in D1. `GET /review/v2/video/{hayday|pool}/list`, `/ID/trace` and `/ID/chunk/N` use separately provisioned `WF_REVIEW_TOKEN` or `WP_REVIEW_TOKEN` (owner admin works for owner only); no mutating action is exposed. The listing returns paginated metadata, newest first, and separates `source=screen` from simulator for WP. Unqueued, mismatched and synthetic integration fixtures are excluded. Existing historic GitHub assets remain private. Crop intake and signed releases are unchanged. See [owner/reviewer instructions](../docs/CLIP_REVIEW_TH.md).

WG (Gardenscapes) uses the shared video V2 inbox with game_id `gardenscapes`, mode `WG_SESSION`. For isolated review use the game-specific `WG_REVIEW_TOKEN` when the updated Worker is deployed, or the authorized Wrangler flow in `review_cloudflare_login.py --game gardenscapes`.

## WP rotation practice in video V2 (1.0.16)

The same review scope returns `aim_stage` for BALL or POCKET practice. Check `data.aim_drill.session_id` against the screen event. The `lab_control` log accepts only rotations in these clips. A held swipe has one `drag_no` and multiple `arc_part` values. Setup turns have `reset=true`. The `aim` totals cover the full recording even if the detailed tail is truncated. Practice targets, timing and controller calibration travel in the same verified trace. The POCKET check is a simulation at the observed final angle. It never records a pot as an actual outcome.

## WP TRAIN in video V2 (1.0.16)

Only a user-confirmed WP recording can attach `events[0].data.training`. The screen event and report share `session_id`, `game_id=pool` and TRAIN scope. The app sends the complete checkpoint as a UTF-8 JSON string, with byte length and SHA-256, inside the existing 220 KiB trace limit. It bounds samples and counts omissions. Video retries reuse the original session credentials locally. The app never includes those credentials in the report.

At finish, the Worker conditionally writes the same verified JSON to `VIDEO_BUCKET/staged/<video id>/trace.json` beside the MP4 parts, checks the checksum on retry, and publishes only complete uploads. D1 keeps the existing trace. WP review lists include `has_training`. Both review clients check the session and checkpoint digest on download and return a `training` summary beside the private file paths. Existing scoped review permissions apply. Cleanup of a reviewed session also removes its JSON mirror. No new binding, account, API key, or deployment is required to run the local tests.

## Legacy WP Self-Learning Lab API

การส่งคลิป TRAIN ใช้ V2 ตามหัวข้อข้างบน แอป 1.0.16 ยกเลิกการส่งตัวเลขอัตโนมัติหลังฝึก เส้นทางด้านล่างยังรองรับงานเก่าและการสำรอง ZIP ที่ผู้ใช้สั่งเอง

API แยกจากคลิปและระบบคิวเดิม ใช้ `/v1/wp-lab` ผ่าน HTTPS บัญชีเดียวต่อ capability ไม่มีสิทธิ์โดยปริยาย ระบบตอบ 503 หากยังไม่กำหนดค่าบริการ ไม่มีการสำรองหรือเผยแพร่เมื่อเปิดแอป

1. สร้าง R2 ส่วนตัวต่างหาก ผูกเป็น `WP_LAB_BUCKET` ปิดการเข้าถึงสาธารณะ กำหนดสิทธิ์และอายุข้อมูลกับเจ้าของก่อนเปิดใช้
2. ตั้ง secret `WP_LAB_KEYS` ให้เป็น JSON object ที่แมป SHA-256 แบบ hex พิมพ์เล็กของ bearer token สุ่มไปยัง object มีฟิลด์ `owner` เป็น UUID ตัวพิมพ์เล็กและ `scopes` เป็นอาร์เรย์ของสิทธิ์ ออกคนละ token สำหรับผู้ส่งและผู้ตรวจ ลบรายการเพื่อเพิกถอนสิทธิ์ ห้ามใส่ token จริงใน Git, APK, log หรือ ZIP
3. การเสนอรุ่นต้องตั้ง `WP_LAB_REPOSITORY` เป็น `เจ้าของ/WutFlow-Learning` แบบ private และ secret `WP_LAB_GITHUB` ที่มีสิทธิ์ Contents เฉพาะคลังดังกล่าว ระบบยืนยันสถานะ private ก่อนเขียนเฉพาะ schema, game_id, id และ sha256 ที่ `wp-lab-review/<id>.json` ไม่มีคำสั่งลงนาม
4. ทดสอบด้วยบัญชีทดสอบแยกก่อนเปิดจริง ใช้ `node --test learning-relay/*.test.mjs` สำหรับสัญญากับ R2 และ GitHub จำลอง การเพิ่มไฟล์นี้ไม่ได้ติดตั้ง Worker หรือจัดสรรสิทธิ์

| คำขอ | สิทธิ์และเนื้อหา |
|---|---|
| GET /session | ยืนยัน Authorization แบบ Bearer แล้วส่งกลับเจ้าของและรายการสิทธิ์ |
| PUT /numeric/{id} | numeric รับ JSON schema 1, game_id pool และ items 1–256 แถว แต่ละแถวเป็น fingerprint, UUID กลุ่ม, แรงที่วัดเป็นเปอร์เซ็นต์, ความเร็ว H/s, ระยะคลาด H |
| PUT /backup/{id} และ GET /backup/{id} | backup เก็บหรือดึง ZIP ของเจ้าของ |
| PUT /proposal/{id} | proposal เก็บ ZIP และยืนยันดัชนีส่วนตัว |
| GET /review/{id} | review อ่านข้อเสนอของเจ้าของรายเดียวกัน ผู้ตรวจต้องรับสิทธิ์แยก |

ทุก path ในตารางอยู่ต่อจาก `/v1/wp-lab` และใช้ Bearer โทเค็นผู้ตรวจแทนโทเค็นผู้ส่งไม่ได้ ขนาดไม่เกิน 8 MiB คำขอ PUT ต้องระบุ `X-WP-Owner` และ `X-WP-SHA256` ระบบเก็บตามเจ้าของ วัตถุประสงค์ และ UUID แบบสร้างครั้งเดียว การลองใหม่ต้องใช้ id กับไบต์เดิม 200 STORED ส่งคืน schema, owner, purpose, id, sha256 และ stored_ms ส่วน 202 QUEUED หมายถึงรอยืนยันดัชนีส่วนตัว การใช้ id เดิมกับข้อมูลต่างกันได้ 409 การอ่าน ZIP คืนส่วนหัว X-WP-SHA256 ตรวจอีกครั้งก่อนเปิด

ตัวรับตรวจขนาด แฮช ลักษณะ ZIP เบื้องต้น และรูปแบบตัวเลข การตรวจไฟล์ภายในเป็นหน้าที่ของแอปและ `tools/review_wp_lab.py` ตั้ง `WP_LAB_REVIEW_KEY` ผ่านตัวจัดการความลับของผู้ตรวจเมื่อต้องใช้ `--id` การอ่านในเครื่องไม่ต้องใช้สิทธิ์ Cloud ผลตรวจไม่เปลี่ยนช่องดาวน์โหลดทางการ
