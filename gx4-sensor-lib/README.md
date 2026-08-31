# gx4-sensor-lib

Library ภาษา Java สำหรับอ่านข้อมูลจาก IMU รุ่น LORD MicroStrain 3DM-GX4-15
ผ่าน serial port (โปรโตคอล MIP) **ไม่ผูกกับ JavaFX/Swing หรือ UI framework
ใดๆ เลย** เอาไปใช้กับ CLI tool, โปรแกรมเก็บข้อมูลแบบไม่มีหน้าจอ (headless),
หรือ UI คนละแบบก็ได้ตามใจ

---

## เริ่มต้นแบบเร็วที่สุด (Quick Start)

วิธีที่ง่ายที่สุดคือใช้คลาส `Gx4Sensor` — เป็นหน้าตาการใช้งานระดับสูง
(high-level) ที่ซ่อนรายละเอียดของโปรโตคอล MIP, checksum, หรือการจัดการ
callback แบบดิบๆ ไว้ให้หมดแล้ว

```java
import com.fazecast.jSerialComm.SerialPort;
import com.imulogger.sdk.Gx4Sensor;

public class Demo {
    public static void main(String[] args) throws Exception {
        // 1) เลือก serial port
        SerialPort[] ports = Gx4Sensor.listPorts();
        SerialPort port = ports[0]; // หรือเลือกด้วย getSystemPortName() ถ้ามีหลาย port

        try (Gx4Sensor sensor = new Gx4Sensor()) {
            // 2) เชื่อมต่อ (เปิด port ที่ 115200 baud + เริ่ม thread อ่านข้อมูลเบื้องหลัง)
            sensor.connect(port);

            // 3) ตั้ง callback รับค่าทุกครั้งที่มีข้อมูลใหม่เข้ามา (แบบ push)
            //    หมายเหตุ: callback นี้ทำงานบน thread อ่าน serial ภายใน ไม่ใช่ main thread
            sensor.onSample(s -> System.out.printf(
                    "ax=%.4f ay=%.4f az=%.4f roll=%.2f pitch=%.2f yaw=%.2f%n",
                    s.ax(), s.ay(), s.az(), s.roll(), s.pitch(), s.yaw()));

            // (ถ้าอยากดู log การเชื่อมต่อ/โปรโตคอลด้วย ก็ใส่ได้ ไม่ใส่ก็ได้)
            sensor.onLog(System.out::println);

            // 4) สั่งให้อุปกรณ์เริ่มส่งข้อมูล (decimation = ตัวหารจาก base rate ~1kHz
            //    ของอุปกรณ์ เช่น 10 = ได้ข้อมูลประมาณ 100Hz)
            sensor.startStreaming(10);

            // 5) อ่านข้อมูลไปเรื่อยๆ เป็นเวลา 10 วินาที (ตัวอย่างเฉยๆ)
            Thread.sleep(10_000);

        } // ออกจาก try-with-resources แล้ว sensor.close() จะตัดการเชื่อมต่อให้อัตโนมัติ
    }
}
```

---

## แบบ Poll (ดึงค่าล่าสุดเอง แทนที่จะรอ callback)

ถ้าไม่อยากผูกกับ callback แบบ push ก็ดึงค่าล่าสุดมาดูตอนที่ต้องการได้เลย:

```java
sensor.connect(port);
sensor.startStreaming(10);

// ... ทำงานอย่างอื่นไปเรื่อยๆ ...

ImuSample s = sensor.latest(); // ค่าล่าสุดที่ decode ได้ ณ ขณะนี้
// ช่องที่ยังไม่เคยได้รับข้อมูลจะเป็น null (เช่น mx/my/mz เพราะรุ่นนี้ไม่มี magnetometer)
System.out.println(s.roll());
```

## แบบตั้งเวลาดึงค่าอัตโนมัติ (poll ทุก X ms โดยไม่ต้องเขียน Timer เอง)

```java
sensor.connect(port);
sensor.startStreaming(10);

sensor.pollEvery(100, s -> {
    System.out.println(s); // ทำงานทุก 100ms
});

// เมื่อไม่ต้องการแล้ว
sensor.stopPolling();
```

---

## ตัวอย่างขั้นสูง: เก็บค่าเป็นช่วงเวลาแล้ว export เป็นชุด (แบบเดียวกับที่แอป JavaFX ใช้)

ถ้าอยากได้พฤติกรรมแบบ "สุ่มค่าทุก X ms เก็บใส่ buffer แล้ว export/flush buffer
ทุก Y วินาที" เหมือนในแอป JavaFX แต่ไม่อยากพึ่ง JavaFX เลย ใช้
`LoggingSession` ได้ตรงๆ (`LoggingSession` ไม่มีอะไรเกี่ยวกับ Excel/POI เลย —
คุณจะเอา buffer ที่ได้ไปทำอะไรก็ได้ เช่น เขียนเป็น CSV เอง)

```java
import com.imulogger.model.LatestReading;
import com.imulogger.serial.LoggingSession;
import com.imulogger.serial.SerialManager;

LatestReading latest = new LatestReading();
SerialManager serialManager = new SerialManager(latest);
// ... เชื่อมต่อ serialManager ตามตัวอย่างถัดไปด้านล่าง (ระดับ low-level) ...

LoggingSession session = new LoggingSession(latest, new LoggingSession.Callback() {
    @Override
    public void onSample(com.imulogger.model.ImuSample sample, int bufferedCount) {
        System.out.println("เก็บค่าแล้ว: " + bufferedCount + " แถวใน buffer");
    }

    @Override
    public void onExportDue(java.util.List<com.imulogger.model.ImuSample> bufferSnapshot) {
        // buffer ถูกเคลียร์ให้แล้วอัตโนมัติ ตอนนี้แค่เอา snapshot ไปทำอะไรก็ได้
        System.out.println("ครบกำหนด export: " + bufferSnapshot.size() + " แถว");
        // เช่น เขียนลง CSV เอง, ส่งขึ้น API, ฯลฯ
    }

    @Override
    public void onCountdownTick(double secondsRemaining) {
        // เรียกทุก 250ms ให้ค่านับถอยหลังก่อนถึงรอบ export ถัดไป (เผื่ออยากทำ progress bar)
    }

    @Override
    public void onStopped(int leftoverCount) {
        System.out.println("หยุดเก็บข้อมูลแล้ว เหลือค้าง " + leftoverCount + " แถว");
    }
});

// เริ่มเก็บแบบต่อเนื่อง: สุ่มค่าทุก 100ms, export ทุก 30 วินาที
session.begin(LoggingSession.Mode.CONTINUOUS, 100, /*นาที*/ 0, /*วินาที*/ 30);

// หรือเก็บครั้งเดียว: สุ่มค่าทุก 100ms เป็นเวลา 30 วินาทีแล้ว export ครั้งเดียว หยุดเอง
// session.begin(LoggingSession.Mode.SINGLE, 100, 0, 30);

// สั่งหยุดเองก่อนกำหนดก็ได้ (true = ไม่ export buffer ที่เหลือ, false = export ก่อนหยุด)
session.stop(false);
```

---

## ตัวอย่างระดับ Low-level: ใช้ `SerialManager` ตรงๆ (ถ้า `Gx4Sensor` ไม่ตอบโจทย์)

`Gx4Sensor` ห่อคลาสนี้ไว้อีกที ถ้าต้องการ control ที่ละเอียดกว่านั้น (เช่น
เข้าถึง raw byte count, packet count, checksum error count) ใช้
`SerialManager` ตรงๆ ได้เลย:

```java
import com.imulogger.model.LatestReading;
import com.imulogger.mip.MipParser;
import com.imulogger.mip.MipCommandBuilder;
import com.imulogger.serial.SerialManager;

LatestReading latest = new LatestReading();
SerialManager serialManager = new SerialManager(latest);

serialManager.connect(port, new SerialManager.Callback() {
    @Override
    public void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                         boolean latestTouched, java.util.List<MipParser.LogLine> logs) {
        if (latestTouched) {
            System.out.println("ค่าล่าสุด: " + latest.snapshot());
        }
        for (MipParser.LogLine line : logs) {
            System.out.println("[log] " + line.message());
        }
    }

    @Override
    public void onDescriptorSet(int descSet) {
        // เรียกครั้งแรกที่เจอ descriptor set ใหม่ๆ จากอุปกรณ์ (เผื่ออยาก log ไว้ดู)
    }

    @Override
    public void onReadError(String message, boolean isOverrun) {
        System.err.println("อ่าน serial ผิดพลาด: " + message);
    }
});

// ต้องส่งคำสั่งลำดับนี้เพื่อให้อุปกรณ์เริ่มส่งข้อมูล (Gx4Sensor.startStreaming ทำให้อัตโนมัติ)
serialManager.sendCommand(MipCommandBuilder.resumeCommand());
Thread.sleep(150);
serialManager.sendCommand(MipCommandBuilder.setImuMessageFormatCommand(10)); // decimation = 10
Thread.sleep(150);
serialManager.sendCommand(MipCommandBuilder.enableImuStreamCommand());

// ตัดการเชื่อมต่อ
serialManager.disconnect();
```

---

## มีอะไรอยู่ใน library นี้บ้าง

| คลาส | หน้าที่ | เหมาะกับ |
|---|---|---|
| `sdk.Gx4Sensor` | หน้าตาใช้งานง่ายสุด (facade) | เริ่มต้นใช้งานทั่วไป — **ใช้ตัวนี้ก่อน** |
| `serial.SerialManager` | เปิด/ปิด port, รัน thread อ่านข้อมูลเบื้องหลัง, callback ระดับ raw chunk | ต้องการ control ละเอียดกว่า `Gx4Sensor` |
| `mip.MipParser` | decode ข้อมูล MIP packet ดิบๆ (checksum, field ต่างๆ) | ต้องแกะโปรโตคอลเองแบบ low-level |
| `mip.MipCommandBuilder` | สร้างคำสั่ง MIP ที่ส่งไปหาอุปกรณ์ (Resume, ตั้ง message format, เปิด stream) | ต้องส่งคำสั่งพิเศษที่ facade ยังไม่รองรับ |
| `serial.LoggingSession` | ตัวช่วย "สุ่มค่าทุก X ms → เก็บ buffer → flush ทุก Y วินาที" | ต้องการพฤติกรรม logging แบบเดียวกับแอป JavaFX แต่ไม่ใช้ JavaFX |
| `model.ImuSample` | ข้อมูล 1 แถว (immutable record) — ax, ay, az, gx, gy, gz, mx, my, mz, roll, pitch, yaw | ใช้เก็บ/ส่งต่อค่าที่อ่านได้ |
| `model.LatestReading` | ตัวเก็บค่าล่าสุดแบบ thread-safe (mutable) ที่ `SerialManager` เขียนใส่ | ปกติไม่ต้องยุ่งเอง เว้นแต่ทำ integration แบบ custom |

---

## ข้อควรรู้

- **3DM-GX4-15 ไม่มี magnetometer ในตัว** ดังนั้น `ImuSample.mx()` /
  `my()` / `mz()` จะเป็น `null` เสมอ — `MipCommandBuilder.setImuMessageFormatCommand`
  จึงตั้งใจไม่ขอ field แม่เหล็กจากอุปกรณ์ตั้งแต่แรกด้วยเหตุผลนี้
- **Callback ทั้งหมด (`onSample`, `onLog`, `SerialManager.Callback`) ทำงานบน
  thread อ่าน serial ภายในของ library เอง ไม่ใช่ main thread หรือ UI
  thread ของคุณ** ถ้าจะเอาไปอัปเดต UI ต้อง hop ไป UI thread เองก่อนเสมอ
  (เช่น `Platform.runLater(...)` สำหรับ JavaFX หรือ
  `SwingUtilities.invokeLater(...)` สำหรับ Swing)
- `connect()` แค่เปิด port เท่านั้น อุปกรณ์จะยังไม่ส่งข้อมูลจนกว่าจะเรียก
  `startStreaming(decimation)` (หรือส่งลำดับคำสั่ง Resume → Set Message
  Format → Enable Stream เองถ้าใช้ `SerialManager` ตรงๆ)
