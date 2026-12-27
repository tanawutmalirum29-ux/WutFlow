# ระบบสร้าง APK และลงลายเซ็น WutFlow

รหัสแพ็กเกจ Android: `com.wutflow.app` · กุญแจ release แยกจาก Wut-Browser โดยใช้รูปแบบการจัดการลายเซ็นเดียวกัน

## การสร้างแอป
- เมื่อเปิด PR ไปยัง `main`: CI รัน unit tests, lint และสร้าง APK **debug** โดยไม่เข้าถึงกุญแจ release
- เมื่อ push เข้า `main` หรือกด **Run workflow** บน `main` ใน Actions: สร้าง APK **release** ที่เซ็นด้วยกุญแจเดิมโดยอัตโนมัติ ควบคู่กับ debug checks; ต้องผ่านทั้งสอง job ก่อนเผยแพร่
- ดาวน์โหลด `WutFlow.apk` จาก artifact `WutFlow-signed-<commit>` ของ workflow ที่สำเร็จ พร้อม `SHA256SUMS.txt`, `signer.txt`, และ `source-commit.txt`
- `signing/sha256.txt` คือ fingerprint SHA-256 ของ **ใบรับรองสาธารณะ** ที่อนุญาต ไม่ใช่กุญแจลับ การเปลี่ยนลายเซ็นทำให้ติดตั้งทับไม่ได้ จึงให้ build ล้มเหลวเมื่อไม่ตรงกัน ห้ามเปลี่ยนไฟล์นี้เพื่อกลบปัญหาลายเซ็น

## เผยแพร่ Releases อัตโนมัติ
หลัง main Build/Unit/Lint และตรวจ APK ลายเซ็น/แฮชผ่าน ระบบจะเผยแพร่ `WutFlow-<version>.apk` ลง [GitHub Releases](https://github.com/tanawutmalirum29-ux/WutFlow/releases) โดยอัตโนมัติสำหรับเลขรุ่นใหม่ ตรวจเลขรุ่นและ package จาก APK จริง พร้อมดาวน์โหลดกลับมาเทียบไบต์. เพิ่ม `versionName` และ `versionCode` ใน app/build.gradle.kts เมื่อแก้แอป; ไม่เขียนทับ APK เดิมหรือ tag เก่า. รุ่น 0.x เป็น pre-release สำหรับทดลอง.

## GitHub Actions Secrets
ตั้ง Repository secrets ครั้งเดียวใน Settings → Secrets and variables → Actions:
| ชื่อ | เนื้อหา |
| --- | --- |
| `WUTFLOW_KEYSTORE_BASE64` | ไฟล์ keystore PKCS12 ที่ encode base64 |
| `WUTFLOW_KEYSTORE_PASSWORD` | รหัสผ่าน keystore |
| `WUTFLOW_KEY_ALIAS` | alias ของ key |
| `WUTFLOW_KEY_PASSWORD` | รหัสผ่าน key |

เฉพาะ job release จาก `main` ที่อ่าน secrets กุญแจถูกถอดลง runner temp ด้วยสิทธิ์เจ้าของเท่านั้น และลบทันทีหลัง build รวมถึงกรณีล้มเหลว ไม่ส่ง key เป็น artifact ไม่ commit keystore, password, token หรือไฟล์ .env ห้ามสร้าง key ใหม่ทุกครั้ง ห้ามใช้ debug key สำหรับ release

เก็บสำรอง keystore และรหัสผ่านแยกในที่จัดเก็บส่วนตัวที่ปลอดภัย เพราะ GitHub Secrets ไม่สามารถอ่านค่ากลับเพื่อกู้คืนได้

## สร้างเองในเครื่อง
ติดตั้ง JDK 21 และ Android SDK ที่ตรงกับ Gradle project; รัน `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` สำหรับ debug
สำหรับ release กำหนดตัวแปร `WUTFLOW_KEYSTORE_PATH`, `WUTFLOW_KEYSTORE_PASSWORD`, `WUTFLOW_KEY_ALIAS`, `WUTFLOW_KEY_PASSWORD` ผ่าน secret manager ของเครื่องแล้วรัน `./gradlew :app:assembleRelease` (ไม่พิมพ์รหัสลง shell history หรือ commit)

ตรวจลายเซ็นด้วย `apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk` และเทียบ fingerprint กับไฟล์สาธารณะก่อนติดตั้งหรือเผยแพร่

## ขอบเขต
APK ต้นแบบยังไม่ใช่แอปที่ผ่านการทดสอบโทรศัพท์จริง; APK debug และ release เซ็นคนละ key จึงไม่สามารถติดตั้งทับกันได้โดยตรง ให้ใช้ release เดิมสำหรับการอัปเดตจากรุ่นหนึ่งไปอีกรุ่นหนึ่ง
