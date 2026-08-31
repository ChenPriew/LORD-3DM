# imu-logger-app

แอป JavaFX สำหรับเก็บ log ข้อมูลจาก IMU และ export เป็นไฟล์ Excel (.xlsx)
พฤติกรรมเหมือนกับตอนที่ยังเป็นโปรเจกต์เดี่ยว (single-module) ทุกอย่าง —
แค่ตอนนี้ดึงโค้ดส่วนอ่าน sensor (แพ็กเกจ `mip`/`serial`/`model`) มาจาก module
[`gx4-sensor-lib`](../gx4-sensor-lib) แทนที่จะมีสำเนาของตัวเองแล้ว

## วิธีรัน

**โหมดพัฒนา** (รันตรงๆ ไม่ต้องสร้าง jar):

```bash
mvn -pl imu-logger-app -am javafx:run
```

**สร้างไฟล์ .jar แบบรันได้ในตัว** (fat jar):

```bash
mvn clean package
java -jar imu-logger-app/target/imu-logger-app-1.0.0.jar
```

## ไฟล์ export

ไฟล์ `.xlsx` ที่ export จะไปอยู่ที่ `~/imu_logger_exports/` โดยอัตโนมัติ
กดปุ่ม "เปิดโฟลเดอร์ Export" ในแอป หรือเปิดโฟลเดอร์นี้เองก็ได้

## เกี่ยวกับ Launcher.java

ในโฟลเดอร์ `src/main/java/com/imulogger/ui/` จะมีไฟล์ `Launcher.java`
แยกจาก `MainApp.java` — จำเป็นต้องมีไฟล์นี้เพื่อให้ `java -jar` รันได้ปกติ
(ถ้าไม่มี จะเจอ error "JavaFX runtime components are missing") อย่าลบทิ้ง
และห้ามทำให้คลาสนี้ extends `Application` เด็ดขาด
