# การออกรุ่นจริงและลงนาม WutFlow

ทุกครั้งที่พัฒนาแอปเสร็จให้ออกรุ่นจริงที่ลงนามครบ มี APK เดียวสำหรับผู้ใช้ทุกเครื่อง ชื่อแพ็กเกจ `com.wutflow.app` ดู [กฎของโครงการ](../AGENTS.md)

## ขั้นตอนเผยแพร่

1. ดู [รุ่นล่าสุด](https://github.com/tanawutmalirum29-ux/WutFlow/releases/latest) แล้วเพิ่มทั้ง `versionName` และ `versionCode` ใน `app/build.gradle.kts` เมื่อแก้ตัวแอป บันทึกสิ่งที่เปลี่ยนใน `docs/releases/<version>.md` ห้ามเขียนทับรุ่นหรือแท็กเดิม
2. ตรวจด้วย `./gradlew :app:testDebugUnitTest :app:lintDebug :app:compileDebugAndroidTestKotlin` และ `python3 -m unittest discover -s tools` ใน PR อุปกรณ์จำลองสร้างไฟล์สำหรับตรวจภายใน runner และส่งออกเฉพาะหลักฐานการตรวจ ห้ามแจกไฟล์ติดตั้งสำหรับทดสอบ
3. นำโค้ดเข้า `main` แล้วติดตาม [WutFlow Android APK](../.github/workflows/android.yml) งาน checks รันการตรวจ งาน release ลงนามและตรวจ APK บน main เท่านั้น งาน publish รอทั้งสองงานผ่านก่อนเผยแพร่เป็น Latest บน GitHub Releases โดยไม่มี Draft หรือ Pre-release รวมถึงเวอร์ชัน 0.x
4. ตรวจว่าเวอร์ชันและแพ็กเกจใน APK ตรงกับที่ต้องการ ค่า SHA-256 ของใบรับรองต้องตรงกับ [ค่าประจำโครงการ](../signing/sha256.txt) ตรวจแยกจาก SHA-256 ของไฟล์ APK ใน `SHA256SUMS-release.txt` ซึ่งเปลี่ยนตามรุ่น
5. ดาวน์โหลดกลับจากหน้า Release แบบไม่ลงชื่อเข้าใช้ ตรวจว่าเนื้อหาและลายเซ็นตรงกับไฟล์ที่ผ่านการตรวจแล้ว ส่ง URL ของไฟล์ APK จริงและหน้า Release เพื่อให้ผู้ใช้เปิดจากโทรศัพท์ได้แม้อยู่คนละบัญชี
6. งานแก้เอกสารอย่างเดียวใช้รุ่นจริงที่มีอยู่ได้ หากการตรวจหรือการลงนามล้มเหลวให้แก้ไขก่อนส่งมอบ ห้ามส่ง APK แบบ Debug หรือ APK ที่เซ็นด้วยกุญแจอื่นทดแทน

## กุญแจลงนามใน GitHub Actions

ตั้งค่าใน Settings → Secrets and variables → Actions ของ repository

| ชื่อ | เนื้อหา |
| --- | --- |
| `WUTFLOW_KEYSTORE_BASE64` | ไฟล์ keystore PKCS12 ที่ encode base64 |
| `WUTFLOW_KEYSTORE_PASSWORD` | รหัสผ่าน keystore |
| `WUTFLOW_KEY_ALIAS` | alias ของ key |
| `WUTFLOW_KEY_PASSWORD` | รหัสผ่าน key |

เฉพาะ job release จาก `main` ที่อ่าน secrets กุญแจถูกถอดลง runner temp ด้วยสิทธิ์เจ้าของเท่านั้น และลบทันทีหลัง build รวมถึงกรณีล้มเหลว ไม่ส่ง key เป็น artifact ไม่ commit keystore, password, token หรือไฟล์ .env ห้ามสร้าง key ใหม่ทุกครั้ง ห้ามใช้ debug key สำหรับ release

เก็บสำรอง keystore และรหัสผ่านแยกในที่จัดเก็บส่วนตัวที่ปลอดภัย เพราะ GitHub Secrets ไม่สามารถอ่านค่ากลับเพื่อกู้คืนได้

## ตรวจด้วยเครื่องมือ Android

```sh
sha256sum -c SHA256SUMS-release.txt
apksigner verify --verbose --print-certs WutFlow-<version>.apk
aapt2 dump badging WutFlow-<version>.apk
zipalign -c -P 16 4 WutFlow-<version>.apk
```

แทน `<version>` ด้วยเลขรุ่นจริงในชื่อไฟล์ ตรวจว่ามีผู้ลงนามตามที่กำหนดไว้เพียงรายเดียวและไม่มี `application-debuggable` หากต้องการตรวจซ้ำจากโค้ด ให้ใช้ JDK 21 และ Android SDK ตาม workflow พร้อมตัวแปรลงนามจากระบบจัดการความลับ แล้วรัน `./gradlew :app:assembleRelease` ห้ามพิมพ์รหัสผ่านในคำสั่งหรือใส่ไว้ใน repository
