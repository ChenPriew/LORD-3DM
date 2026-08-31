package com.imulogger.demo;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

import com.fazecast.jSerialComm.SerialPort;
import com.imulogger.model.ImuSample;
import com.imulogger.sdk.Gx4Sensor;

/**
 * Demo ทดสอบ gx4-sensor-lib — เขียนตามโครง pseudocode ที่ให้มา:
 *
 * while currentTime < endTime:
 * XYZ = getXYZ() // raw data จาก sensor ที่เป็น hex
 * dataXYZ = add(XYZ) // ข้อมูลที่แปลงแล้ว
 * display(XYZ, dataXYZ)
 * currentTime = System.currentTime
 * Thread.sleep(sleepTime)
 *
 * เทียบกับ pseudocode:
 * - getXYZ() -> sensor.latestRawData() (byte ดิบล่าสุดที่รับมา แปลงเป็น hex
 * string)
 * - add(XYZ) -> formatSample(sensor.latest()) (ค่าที่ decode แล้ว แปลงเป็น
 * string อ่านง่าย)
 * - display() -> ปริ้น XYZ ขึ้นบรรทัดใหม่ ตามด้วย dataXYZ
 */
public class Demo {

    public static void main(String[] args) throws Exception {
        // เลือก serial port
        SerialPort port = choosePort();
        if (port == null) {
            return; // ไม่มี port ให้เลือก หรือกรอกเลขไม่ถูกต้อง — เมธอดแจ้งเหตุผลไว้ให้แล้ว
        }
        System.out.println("ใช้ port: " + port.getSystemPortName() + " — " + port.getPortDescription());

        try (Gx4Sensor sensor = new Gx4Sensor()) {
            // เชื่อมต่อ + สั่งให้อุปกรณ์เริ่มส่งข้อมูล (decimation=10 ~ ได้ราว 100Hz)
            sensor.connect(port);
            sensor.startStreaming(10);
            System.out.println("เชื่อมต่อสำเร็จ รอ packet แรก...");

            // รอจนกว่าจะมีค่า decode สำเร็จจริงๆ ก่อนเริ่มนับเวลา/เก็บ history —
            // ป้องกัน null โผล่ในช่วงสั้นๆ ก่อน packet แรกจะมาถึง (thread อ่าน
            // serial ทำงานแยกอยู่เบื้องหลัง กว่าจะมีข้อมูลจริงเข้ามาอาจช้ากว่า
            // ตอนที่ startStreaming() return ไปนิดหน่อย) มี timeout กันรอค้าง
            // ถ้าสายหลุดหรือสายไม่ส่งข้อมูลจริงๆ
            long warmupTimeoutMs = 3000;
            long warmupStart = System.currentTimeMillis();
            while (sensor.latest().ax() == null) {
                if (System.currentTimeMillis() - warmupStart > warmupTimeoutMs) {
                    System.out.println(
                            "รอ packet แรกนานเกิน " + warmupTimeoutMs + "ms — เช็คการเชื่อมต่อ/สาย AC ของ sensor");
                    return;
                }
                Thread.sleep(5);
            }
            System.out.println("ได้ packet แรกแล้ว เริ่มเก็บข้อมูล...\n");

            // ==== ตรงตาม pseudocode ที่ให้มา ====
            long sleepTime = 100; // millisecond, เก็บค่าทุกๆ sleepTime
            long duration = 60_000; // millisecond, ระยะเวลาทั้งหมดที่จะเก็บข้อมูล (ms) — ในตัวอย่างนี้ fix ไว้ 10
                                    // วินาที ปรับเองได้
            long startTime = System.currentTimeMillis(); // millisecond
            long endTime = startTime + duration; // millisecond
            long currentTime = System.currentTimeMillis(); // millisecond

            // เก็บค่าทุกรอบไว้ในนี้ เพื่อเอาไปใช้ต่อหลัง loop จบ (export, วิเคราะห์, ฯลฯ)
            List<String> xyzHistory = new ArrayList<>();
            List<String> dataXYZHistory = new ArrayList<>();

            while (currentTime < endTime) {
                String xyz = sensor.latestRawData(); // raw data จาก sensor ที่เป็น hex
                String dataXYZ = formatSample(sensor.latest()); // ข้อมูลที่แปลงแล้ว
                display(xyz, dataXYZ); // XYZ ขึ้นบรรทัดใหม่ ตามด้วย dataXYZ

                xyzHistory.add(xyz); // เก็บ XYZ ของรอบนี้ไว้
                dataXYZHistory.add(dataXYZ); // เก็บ dataXYZ ของรอบนี้ไว้

                currentTime = System.currentTimeMillis();
                Thread.sleep(sleepTime); // เก็บค่าทุกๆ sleepTime
            }

            System.out.println("\nครบเวลาที่กำหนดแล้ว หยุดเก็บข้อมูล");
            System.out.println("เก็บได้ทั้งหมด " + "RawData " + xyzHistory.size() + " รอบ และ ParsedData "
                    + dataXYZHistory.size() + " รอบ");

            // ตัวอย่างการเอา xyzHistory / dataXYZHistory ไปใช้ต่อ:
            // - เขียนลงไฟล์ CSV/JSON เอง
            // - ส่งขึ้น API หรือฐานข้อมูล
            // - วนดูค่าทั้งหมดอีกที เช่น:
            // for (String d : dataXYZHistory) { ... }
            // - หรือเอา index เดียวกันของสอง list มาจับคู่กัน เช่น:
            // for (int i = 0; i < dataXYZHistory.size(); i++) {
            // String raw = xyzHistory.get(i);
            // String parsed = dataXYZHistory.get(i);
            // }

            sensor.disconnect();
        }
    }

    /**
     * แสดงรายการ serial port ที่เจอทั้งหมด พร้อมเลข index ให้เลือก แล้วรอรับ
     * input จากคีย์บอร์ด — คืนค่า null ถ้าไม่มี port เลย หรือกรอกเลขผิด
     * (เช่น พิมพ์ตัวอักษร หรือเลขที่ไม่อยู่ในรายการ)
     */
    private static SerialPort choosePort() {
        SerialPort[] ports = Gx4Sensor.listPorts();
        if (ports.length == 0) {
            System.out.println("ไม่พบ serial port — เสียบ IMU แล้วลองใหม่");
            return null;
        }

        System.out.println("พบ serial port ทั้งหมด " + ports.length + " พอร์ต:");
        for (int i = 0; i < ports.length; i++) {
            System.out.printf("  [%d] %s — %s%n",
                    i, ports[i].getSystemPortName(), ports[i].getPortDescription());
        }

        // ถ้ามีพอร์ตเดียว เลือกให้อัตโนมัติเลย ไม่ต้องถาม
        if (ports.length == 1) {
            System.out.println("มีพอร์ตเดียว เลือกให้อัตโนมัติ");
            return ports[0];
        }

        System.out.print("เลือกพอร์ต (พิมพ์เลขแล้วกด Enter): ");
        Scanner scanner = new Scanner(System.in, StandardCharsets.UTF_8);
        String input = scanner.nextLine().trim();
        int choice;
        try {
            choice = Integer.parseInt(input);
        } catch (NumberFormatException e) {
            System.out.println("กรอกไม่ถูกต้อง: \"" + input + "\" ไม่ใช่ตัวเลข");
            return null;
        }
        if (choice < 0 || choice >= ports.length) {
            System.out.println("เลข " + choice + " ไม่อยู่ในรายการ (ต้องเป็น 0-" + (ports.length - 1) + ")");
            return null;
        }
        return ports[choice];
    }

    /**
     * แปลง ImuSample เป็น string เดียวสำหรับแสดงผล (เทียบเท่า add(XYZ) ใน
     * pseudocode)
     */
    private static String formatSample(ImuSample s) {
        return String.format(
                "time_stamp=%d | ax=%s ay=%s az=%s | gx=%s gy=%s gz=%s | roll=%s pitch=%s yaw=%s",
                s.timestampMs(),
                fmt(s.ax()), fmt(s.ay()), fmt(s.az()),
                fmt(s.gx()), fmt(s.gy()), fmt(s.gz()),
                fmt(s.roll()), fmt(s.pitch()), fmt(s.yaw()));
    }

    private static String fmt(Double v) {
        return v == null ? "-" : String.format("%.6f", v);
    }

    /**
     * display(XYZ, dataXYZ) ตาม pseudocode — XYZ (raw hex) ขึ้นบรรทัดใหม่ ตามด้วย
     * dataXYZ
     */
    private static void display(String xyz, String dataXYZ) {
        // System.out.println(xyz.isEmpty() ? "(ยังไม่มี raw data เข้ามา)" : xyz);
        System.out.println(dataXYZ);
    }
}
