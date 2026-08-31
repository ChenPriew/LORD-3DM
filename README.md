# IMU Logger — โปรเจกต์แบบ Multi-module

โปรเจกต์นี้แบ่งออกเป็น 2 module ครับ:

| Module | คืออะไร | ต้องใช้อะไรบ้าง |
|---|---|---|
| [`gx4-sensor-lib`](gx4-sensor-lib) | **Library** อ่านข้อมูลจาก IMU LORD MicroStrain 3DM-GX4-15 ผ่าน serial port ล้วนๆ (โปรโตคอล MIP, การอ่าน serial แบบ background, ตัวช่วยสุ่มค่า/export เป็นช่วงเวลา) **ไม่ผูกกับ UI framework ใดๆ** เอาไปใช้กับโปรเจกต์อื่นได้เลย | jSerialComm เท่านั้น |
| [`imu-logger-app`](imu-logger-app) | แอป JavaFX แบบเต็มรูปแบบสำหรับเก็บ log + export Excel (พฤติกรรมเหมือนเดิมทุกอย่าง) | `gx4-sensor-lib`, JavaFX, Apache POI |

## อยากได้แค่ตัวแอป JavaFX?

Build ทั้ง project เหมือนเดิมได้เลย:

```bash
mvn clean package
java -jar imu-logger-app/target/imu-logger-app-1.0.0.jar
```

## รันแบบ Dev (ไม่ต้อง build .jar)

```bash
mvn -pl imu-logger-app -am javafx:run
```

**อธิบายคำสั่ง:**
- `-pl imu-logger-app` — บอกให้ build/run เฉพาะ module `imu-logger-app`
  (ตัวแอป JavaFX)
- `-am` — ย่อจาก "also make" แปลว่าให้ build module ที่ `imu-logger-app`
  ต้องพึ่งพาด้วย (คือ `gx4-sensor-lib`) ก่อนโดยอัตโนมัติ — **จำเป็นต้องมี
  flag นี้เสมอ** เพราะเป็น multi-module ไม่เหมือนโปรเจกต์เดี่ยวที่รัน
  `mvn javafx:run` เฉยๆ ได้เลย ถ้าลืมใส่ `-am` จะ error หา
  `gx4-sensor-lib` ไม่เจอ
- **สำคัญ ถ้ารัน `mvn install` แล้ว ไม่ต้องใส่ `-am`**

ถ้าอยาก build ทั้งสอง module ทีเดียวก่อนแล้วค่อยรัน แยกเป็น 2 คำสั่งก็ได้:

```bash
mvn install
mvn -pl imu-logger-app javafx:run
```
- build gx4-sensor-lib แล้ว install ลง local repo
- รันแอปตรงๆ (ไม่ต้อง -am แล้วเพราะ install ไว้แล้ว)

## อยากเอา library ไปอ่านค่า IMU ในโปรเจกต์ของตัวเอง?

ใช้แค่ `gx4-sensor-lib` โมดูลเดียวพอ ไม่ต้องพึ่ง JavaFX เลย เหมาะกับสคริปต์,
เขียน UI เอง, หรือทำเป็น service ที่รันแบบไม่มีหน้าจอ (headless) — ดูตัวอย่าง
การใช้งานแบบละเอียดที่ [README ของ gx4-sensor-lib](gx4-sensor-lib/README.md)

## อยากลอง library แบบเร็วๆ ก่อน (ไม่ต้องเปิด UI)?

มี module `demo` ให้ทดสอบ `gx4-sensor-lib` แบบ console เฉยๆ (ไฟล์
`demo/src/main/java/com/imulogger/demo/Demo.java`) — เขียนเป็นลูป
สุ่มค่าทุกๆ ช่วงเวลาแบบง่ายๆ ไม่มี UI อะไรมาเกี่ยวข้อง เหมาะกับตอนทดสอบว่า
ต่อ sensor ติดไหมก่อนไปเขียนโปรแกรมจริง

```bash
mvn -pl demo -am exec:java
```

**อธิบายคำสั่ง:** เหมือนกับตอนรัน `imu-logger-app` แบบ dev เลยครับ
- `-pl demo` บอกให้รันเฉพาะ module `demo`, `-am` ให้ build `gx4-sensor-lib`
ที่ `demo` ต้องพึ่งพาให้ก่อนอัตโนมัติ
- **สำคัญ ถ้ารัน `mvn install` แล้ว ไม่ต้องใส่ `-am`**

ถ้าอยากแก้ระยะเวลาเก็บข้อมูลหรือความถี่ในการสุ่มค่า แก้ได้ตรงๆ ในไฟล์
`Demo.java` (ตัวแปร `duration` กับ `sleepTime` ในเมธอด `main`)

### ตัวอักษรไทยขึ้นเป็น "?" ตอนรันบน Windows

เกิดจาก default codepage ของ Windows console (cmd/PowerShell) ไม่รองรับ
UTF-8 — ต้องสั่ง **ก่อนรันทุกครั้งที่เปิด terminal ใหม่**:

```powershell
chcp 65001
```

จากนั้นค่อยรัน `mvn -pl demo -am exec:java` ตามปกติ (โค้ดฝั่ง Java เองก็ตั้ง
`System.out` ให้เขียนเป็น UTF-8 ไว้แล้วในไฟล์ `Demo.java` — แต่ถ้า terminal
ยังไม่ได้เปลี่ยน codepage เป็น 65001 มันจะยังตีความ byte ที่ได้รับผิดอยู่ดี
ต้องทำทั้งสองฝั่งพร้อมกัน)

ถ้าเปลี่ยน codepage แล้วตัวอักษรไทยยังดูแตกๆ (สระ/วรรณยุกต์เพี้ยน) มักเป็น
เรื่อง **font** ของ terminal ที่ไม่รองรับไทย — แนะนำใช้ **Windows Terminal**
แทน cmd.exe/PowerShell แบบเดิม แล้วเลือกฟอนต์ที่รองรับไทยเช่น "Cascadia Mono"
(รุ่นใหม่รองรับไทยแล้ว) หรือ "Leelawadee UI"

## ถ้าอยากแชร์ library นี้ให้โปรเจกต์อื่นในเครื่องเดียวกันใช้

```bash
cd gx4-sensor-lib
mvn install
```

แล้วในโปรเจกต์อื่นก็ประกาศ dependency แบบนี้:

```xml
<dependency>
  <groupId>com.imulogger</groupId>
  <artifactId>gx4-sensor-lib</artifactId>
  <version>1.0.0</version>
</dependency>
```

(ถ้าอยากแชร์ให้คนอื่นนอกเครื่องตัวเองใช้ด้วย ต้อง publish ขึ้น private Maven
repo, GitHub Packages, หรือ JitPack เอง — โปรเจกต์นี้ยังไม่ได้ตั้งค่าส่วนนั้น
ไว้ ขึ้นอยู่กับว่าคุณอยากโฮสต์ไว้ที่ไหน)

## ทำไมแยก module แบบนี้ถึงไม่กระทบโค้ดเดิม

แพ็กเกจ `mip/`, `serial/`, `model/` ไม่เคย import อะไรจาก `javafx.*` อยู่แล้ว
ตั้งแต่ตอนเป็นโปรเจกต์เดี่ยว (single-module) — โค้ดส่วน protocol/serial กับ
ส่วน UI แยกกันเป็นอิสระต่อกันอยู่แล้วตั้งแต่แรก การแยก module ครั้งนี้แค่ย้าย
แพ็กเกจเหล่านั้นไปอยู่ใน module ของตัวเอง แล้วเพิ่มคลาสใหม่ 1 ตัวคือ
`Gx4Sensor` (หน้าตาที่ใช้งานง่ายกว่าเดิม ห่อ `SerialManager` +
`MipParser` + `MipCommandBuilder` ไว้ให้) ส่วน `ui/` กับ `export/` โค้ดไม่มี
อะไรเปลี่ยน แค่ย้ายไปอยู่คนละ module เท่านั้น
"# LORD-3DM" 
