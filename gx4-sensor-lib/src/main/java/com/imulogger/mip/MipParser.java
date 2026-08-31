package com.imulogger.mip;

import com.imulogger.model.LatestReading;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ports the MIP (MicroStrain Inertial Protocol) parsing logic from the
 * SERIAL_WORKER_SRC blob in the original main.js, 1:1:
 *
 *   Packet:  [0x75][0x65][descSet][payloadLen][payload...][ck1][ck2]
 *   Checksum: Fletcher-16 (mod 256) over everything except ck1/ck2.
 *   Payload:  sequence of fields [fieldLen][fieldDesc][fieldData...]
 *
 * Descriptor set 0x80 = IMU data. Field descriptors within it:
 *   0x04 accel (x,y,z float32 BE)
 *   0x05 gyro  (x,y,z float32 BE)
 *   0x06 mag   (x,y,z float32 BE)  -- NOT present on the 3DM-GX4-15
 *   0x0C Euler (roll,pitch,yaw float32 BE, radians -> converted to degrees)
 *
 * Not thread-confined by itself; intended to be driven by a single serial
 * reader thread (see serial.SerialManager), with results only ever mutating
 * the shared LatestReading via its volatile fields.
 */
public final class MipParser {

    /** Fired once per received chunk with parse-time bookkeeping + any log lines. */
    public interface Listener {
        void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                     boolean latestTouched, List<LogLine> logs);
        void onDescriptorSet(int descSet);
    }

    public record LogLine(String message, String cls) {
        public static LogLine info(String msg) { return new LogLine(msg, null); }
        public static LogLine ok(String msg) { return new LogLine(msg, "ok"); }
        public static LogLine err(String msg) { return new LogLine(msg, "err"); }
    }

    private final LatestReading latest;
    private final Listener listener;

    private byte[] rxBuffer = new byte[0];
    private long packetCount = 0;
    private long checksumErrCount = 0;
    private long totalRawBytes = 0;
    private boolean firstChunkSeen = false;

    private final Set<Integer> seenDescSets = new HashSet<>();
    private final Set<Integer> seenFieldDescs = new HashSet<>();

    public MipParser(LatestReading latest, Listener listener) {
        this.latest = latest;
        this.listener = listener;
    }

    public long packetCount() { return packetCount; }
    public long checksumErrCount() { return checksumErrCount; }
    public long totalRawBytes() { return totalRawBytes; }

    /** Reset all counters/buffers (call on (re)connect). */
    public void reset() {
        rxBuffer = new byte[0];
        packetCount = 0;
        checksumErrCount = 0;
        totalRawBytes = 0;
        firstChunkSeen = false;
        seenDescSets.clear();
        seenFieldDescs.clear();
    }

    /** Feed a chunk of freshly-read bytes from the serial port. */
    public void onBytesReceived(byte[] chunk, int len) {
        if (len <= 0) return;
        totalRawBytes += len;
        List<LogLine> logs = new ArrayList<>();

        if (!firstChunkSeen) {
            firstChunkSeen = true;
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < len; i++) {
                if (i > 0) hex.append(' ');
                hex.append(String.format("%02x", chunk[i]));
            }
            logs.add(LogLine.info("\u0e44\u0e1a\u0e15\u0e4c\u0e14\u0e34\u0e1a\u0e0a\u0e38\u0e14\u0e41\u0e23\u0e01\u0e17\u0e35\u0e48\u0e44\u0e14\u0e49\u0e23\u0e31\u0e1a: " + hex));
        }

        byte[] combined = new byte[rxBuffer.length + len];
        System.arraycopy(rxBuffer, 0, combined, 0, rxBuffer.length);
        System.arraycopy(chunk, 0, combined, rxBuffer.length, len);
        rxBuffer = combined;

        boolean touched = parseMipBuffer(logs);

        if (listener != null) {
            listener.onChunk(totalRawBytes, packetCount, checksumErrCount, touched, logs);
        }
    }

    // ---- internal parsing, ported field-for-field from parseMipBuffer() ----

    private boolean parseMipBuffer(List<LogLine> logs) {
        int i = 0;
        byte[] buf = rxBuffer;
        boolean touched = false;

        while (i < buf.length - 1) {
            if ((buf[i] & 0xFF) != 0x75 || (buf[i + 1] & 0xFF) != 0x65) { i++; continue; }
            if (i + 4 > buf.length) break;

            int descSet = buf[i + 2] & 0xFF;
            int payloadLen = buf[i + 3] & 0xFF;
            int totalLen = 4 + payloadLen + 2;
            if (i + totalLen > buf.length) break;

            byte[] packet = new byte[totalLen];
            System.arraycopy(buf, i, packet, 0, totalLen);
            byte[] payload = new byte[payloadLen];
            System.arraycopy(packet, 4, payload, 0, payloadLen);

            byte[] toChecksum = new byte[4 + payloadLen];
            System.arraycopy(packet, 0, toChecksum, 0, 4 + payloadLen);
            int[] ck = fletcherChecksum(toChecksum);

            int expectedCk1 = packet[4 + payloadLen] & 0xFF;
            int expectedCk2 = packet[4 + payloadLen + 1] & 0xFF;

            if (ck[0] == expectedCk1 && ck[1] == expectedCk2) {
                packetCount++;
                if (!seenDescSets.contains(descSet)) {
                    seenDescSets.add(descSet);
                    boolean isImu = descSet == 0x80;
                    logs.add(new LogLine(
                            "\u0e1e\u0e1a descriptor set \u0e43\u0e2b\u0e21\u0e48: 0x" + String.format("%02x", descSet)
                                    + (isImu ? " (IMU data \u2014 \u0e42\u0e04\u0e49\u0e14 parse \u0e0a\u0e38\u0e14\u0e19\u0e35\u0e49)"
                                             : " (\u0e22\u0e31\u0e07\u0e44\u0e21\u0e48\u0e44\u0e14\u0e49 parse \u0e0a\u0e38\u0e14\u0e19\u0e35\u0e49)"),
                            isImu ? "ok" : "err"));
                    if (listener != null) listener.onDescriptorSet(descSet);
                }
                if (handleMipPacket(descSet, payload, logs)) touched = true;
            } else {
                checksumErrCount++;
            }
            i += totalLen;
        }

        rxBuffer = java.util.Arrays.copyOfRange(buf, i, buf.length);
        return touched;
    }

    private boolean handleMipPacket(int descSet, byte[] payload, List<LogLine> logs) {
        if (descSet != 0x80) {
            handleAckNack(payload, logs);
            return false;
        }
        int i = 0;
        boolean touched = false;
        while (i < payload.length) {
            int fieldLen = payload[i] & 0xFF;
            if (fieldLen < 2 || i + fieldLen > payload.length) break;
            int fieldDesc = payload[i + 1] & 0xFF;
            int dataStart = i + 2;

            if (!seenFieldDescs.contains(fieldDesc)) {
                seenFieldDescs.add(fieldDesc);
                boolean known = fieldDesc == 0x04 || fieldDesc == 0x05 || fieldDesc == 0x06 || fieldDesc == 0x0C;
                logs.add(new LogLine(
                        "\u0e1e\u0e1a field descriptor \u0e43\u0e2b\u0e21\u0e48\u0e43\u0e19 0x80: 0x" + String.format("%02x", fieldDesc)
                                + (known ? "" : " (\u0e22\u0e31\u0e07\u0e44\u0e21\u0e48\u0e23\u0e39\u0e49\u0e08\u0e31\u0e01 \u2014 \u0e02\u0e49\u0e32\u0e21\u0e44\u0e1b)"),
                        known ? "ok" : "err"));
            }

            switch (fieldDesc) {
                case 0x04:
                    latest.ax = readFloat32BE(payload, dataStart);
                    latest.ay = readFloat32BE(payload, dataStart + 4);
                    latest.az = readFloat32BE(payload, dataStart + 8);
                    touched = true;
                    break;
                case 0x05:
                    latest.gx = readFloat32BE(payload, dataStart);
                    latest.gy = readFloat32BE(payload, dataStart + 4);
                    latest.gz = readFloat32BE(payload, dataStart + 8);
                    touched = true;
                    break;
                case 0x06:
                    latest.mx = readFloat32BE(payload, dataStart);
                    latest.my = readFloat32BE(payload, dataStart + 4);
                    latest.mz = readFloat32BE(payload, dataStart + 8);
                    touched = true;
                    break;
                case 0x0C: {
                    double r = readFloat32BE(payload, dataStart);
                    double p = readFloat32BE(payload, dataStart + 4);
                    double y = readFloat32BE(payload, dataStart + 8);
                    latest.roll = r * 180.0 / Math.PI;
                    latest.pitch = p * 180.0 / Math.PI;
                    latest.yaw = y * 180.0 / Math.PI;
                    touched = true;
                    break;
                }
                default:
                    break;
            }
            i += fieldLen;
        }
        return touched;
    }

    private static final java.util.Map<Integer, String> ACK_ERROR_NAMES = java.util.Map.of(
            0, "OK", 1, "Unknown Command", 2, "Invalid Checksum",
            3, "Invalid Parameter", 4, "Command Failed", 5, "Command Timeout"
    );

    private void handleAckNack(byte[] payload, List<LogLine> logs) {
        int i = 0;
        while (i < payload.length) {
            int fieldLen = payload[i] & 0xFF;
            if (fieldLen < 2 || i + fieldLen > payload.length) break;
            int fieldDesc = payload[i + 1] & 0xFF;
            if (fieldDesc == 0xF1 && fieldLen >= 4) {
                int repliedFieldDesc = payload[i + 2] & 0xFF;
                int errorCode = payload[i + 3] & 0xFF;
                String tag = "field=0x" + String.format("%02x", repliedFieldDesc);
                if (errorCode == 0) {
                    logs.add(LogLine.ok("ACK: \u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07 " + tag + " \u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08"));
                } else {
                    String name = ACK_ERROR_NAMES.getOrDefault(errorCode, "unknown");
                    logs.add(LogLine.err("NACK: \u0e04\u0e33\u0e2a\u0e31\u0e48\u0e07 " + tag + " \u0e25\u0e49\u0e21\u0e40\u0e2b\u0e25\u0e27 \u2014 error " + errorCode + " (" + name + ")"));
                }
            }
            i += fieldLen;
        }
    }

    /** Fletcher-16 (mod 256) checksum, matches fletcherChecksum() in the JS worker. */
    public static int[] fletcherChecksum(byte[] bytes) {
        int a = 0, b = 0;
        for (byte value : bytes) {
            a = (a + (value & 0xFF)) & 0xFF;
            b = (b + a) & 0xFF;
        }
        return new int[]{a, b};
    }

    private static double readFloat32BE(byte[] bytes, int offset) {
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.BIG_ENDIAN).getFloat();
    }
}
