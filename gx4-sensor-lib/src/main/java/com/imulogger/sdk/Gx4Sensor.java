package com.imulogger.sdk;

import com.fazecast.jSerialComm.SerialPort;
import com.imulogger.mip.MipCommandBuilder;
import com.imulogger.mip.MipParser;
import com.imulogger.model.ImuSample;
import com.imulogger.model.LatestReading;
import com.imulogger.serial.SerialManager;

import java.io.IOException;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * High-level, UI-framework-agnostic entry point for reading a LORD
 * MicroStrain 3DM-GX4-15 over serial. Wraps {@link SerialManager},
 * {@link MipParser} and {@link MipCommandBuilder} behind a small
 * connect / listen / read API so a caller doesn't need to know the MIP
 * protocol, checksum bytes, or the raw chunk-callback plumbing.
 *
 * <p>Push style:
 * <pre>{@code
 * Gx4Sensor sensor = new Gx4Sensor();
 * SerialPort port = Gx4Sensor.listPorts()[0];
 * sensor.connect(port);
 * sensor.onSample(sample -> System.out.printf("ax=%.4f roll=%.2f%n", sample.ax(), sample.roll()));
 * sensor.startStreaming(10); // decimation, ~100 Hz base rate / 10 = 10 Hz
 * ...
 * sensor.disconnect();
 * }</pre>
 *
 * <p>Poll style (e.g. for a quick script that just wants the current value):
 * <pre>{@code
 * ImuSample s = sensor.latest();
 * }</pre>
 *
 * <p>Callbacks registered via {@link #onSample} / {@link #onLog} fire on the
 * internal serial reader thread — hop to your own UI/event thread yourself
 * before touching any UI toolkit state from them, same as with the raw
 * {@link SerialManager} API.
 */
public final class Gx4Sensor implements AutoCloseable {

    private final LatestReading latestReading = new LatestReading();
    private final SerialManager serialManager = new SerialManager(latestReading);
    private final List<Consumer<ImuSample>> sampleListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> logListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> rawDataListeners = new CopyOnWriteArrayList<>();
    private volatile Timer pollTimer;

    // Raw link-level counters, useful for diagnosing "why is everything null":
    // 0 raw bytes ever received means the port/wiring/baud is wrong before
    // the MIP protocol is even in the picture; bytes-but-no-packets or a
    // climbing checksum-error count point at a baud mismatch or garbled line.
    private volatile long totalRawBytes = 0;
    private volatile long packetCount = 0;
    private volatile long checksumErrCount = 0;
    private volatile String latestRawHex = ""; // ค่า raw chunk (hex) ล่าสุดที่รับมา — ดึงแบบ poll ได้เหมือน latest()

    /** Lists available serial ports (system name + description). */
    public static SerialPort[] listPorts() {
        return SerialManager.listPorts();
    }

    public boolean isConnected() {
        return serialManager.isConnected();
    }

    /** Opens the port at 115200 baud and starts the background MIP reader thread. Device starts in Idle; call {@link #startStreaming} to get data flowing. */
    public void connect(SerialPort port) throws IOException {
        serialManager.connect(port, new SerialManager.Callback() {
            @Override
            public void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                                 boolean latestTouched, List<MipParser.LogLine> logs) {
                Gx4Sensor.this.totalRawBytes = totalRawBytes;
                Gx4Sensor.this.packetCount = packetCount;
                Gx4Sensor.this.checksumErrCount = checksumErrCount;
                for (MipParser.LogLine l : logs) {
                    if (!logListeners.isEmpty()) {
                        for (Consumer<String> ll : logListeners) ll.accept(l.message());
                    }
                }
                if (latestTouched && !sampleListeners.isEmpty()) {
                    ImuSample s = latestReading.snapshot();
                    for (Consumer<ImuSample> sl : sampleListeners) sl.accept(s);
                }
            }

            @Override
            public void onDescriptorSet(int descSet) {
                // no-op; expose via onLog if you need it
            }

            @Override
            public void onReadError(String message, boolean isOverrun) {
                for (Consumer<String> ll : logListeners) ll.accept("read error: " + message);
            }

            @Override
            public void onRawBytes(byte[] data, int len) {
                String hex = toHex(data, len);
                Gx4Sensor.this.latestRawHex = hex;
                if (!rawDataListeners.isEmpty()) {
                    for (Consumer<String> rl : rawDataListeners) rl.accept(hex);
                }
            }
        });
    }

    /**
     * Sends the Resume -> Set IMU Message Format -> Enable Stream sequence
     * needed to start data flowing (mirrors what the UI's "resume" button does).
     *
     * @param decimation output rate divisor against the device's ~1kHz base rate (e.g. 10 = 100Hz)
     */
    public void startStreaming(int decimation) throws IOException {
        try {
            serialManager.sendCommand(MipCommandBuilder.resumeCommand());
            Thread.sleep(150);
            serialManager.sendCommand(MipCommandBuilder.setImuMessageFormatCommand(decimation));
            Thread.sleep(150);
            serialManager.sendCommand(MipCommandBuilder.enableImuStreamCommand());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while starting stream", e);
        }
    }

    /** Registers a callback fired (on the reader thread) every time a new sample arrives. */
    public void onSample(Consumer<ImuSample> listener) {
        sampleListeners.add(listener);
    }

    /** Registers a callback fired with human-readable log lines (protocol/connection events). */
    public void onLog(Consumer<String> listener) {
        logListeners.add(listener);
    }

    /**
     * Registers a callback fired with the raw bytes the sensor actually sent
     * over serial, as a hex string, before any MIP parsing happens — for
     * when you want to see exactly what's arriving on the wire (e.g. to
     * confirm the sensor is transmitting at all, independent of whether the
     * MIP parser can make sense of it).
     */
    public void onRawData(Consumer<String> listener) {
        rawDataListeners.add(listener);
    }

    private static String toHex(byte[] data, int len) {
        StringBuilder sb = new StringBuilder(len * 3);
        for (int i = 0; i < len; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02x", data[i]));
        }
        return sb.toString();
    }

    /** Snapshot of the most recently decoded values — poll-based alternative to {@link #onSample}. */
    public ImuSample latest() {
        return latestReading.snapshot();
    }

    /**
     * Raw chunk (as a hex string) most recently read straight off the wire,
     * before any MIP parsing — poll-based alternative to {@link #onRawData},
     * for pulling it in the same loop as {@link #latest()} instead of
     * reacting to a separate async callback. Empty string until the first
     * chunk arrives.
     */
    public String latestRawData() {
        return latestRawHex;
    }

    /** Total bytes received on the wire so far, decoded or not. 0 forever means no bytes are arriving at all — wrong port, wrong baud, or the device isn't powered/wired. */
    public long totalRawBytes() {
        return totalRawBytes;
    }

    /** Total MIP packets that passed checksum so far, of any descriptor set (not just IMU data). */
    public long packetCount() {
        return packetCount;
    }

    /** Total packets whose checksum failed. A climbing count alongside nonzero totalRawBytes usually means a baud-rate mismatch or a noisy/garbled line. */
    public long checksumErrCount() {
        return checksumErrCount;
    }

    /** Starts a background timer that calls the listener with the latest snapshot at a fixed interval, for callers who'd rather poll than react to push events. */
    public void pollEvery(int intervalMs, Consumer<ImuSample> listener) {
        stopPolling();
        Timer t = new Timer("gx4-poll", true);
        t.scheduleAtFixedRate(new TimerTask() {
            @Override public void run() { listener.accept(latest()); }
        }, 0, Math.max(10, intervalMs));
        pollTimer = t;
    }

    public void stopPolling() {
        Timer t = pollTimer;
        if (t != null) {
            t.cancel();
            pollTimer = null;
        }
    }

    /** Sends a raw, already-checksummed MIP packet, for commands not covered by this facade yet. */
    public void sendRawCommand(byte[] packet) throws IOException {
        serialManager.sendCommand(packet);
    }

    public void disconnect() {
        stopPolling();
        serialManager.disconnect();
    }

    @Override
    public void close() {
        disconnect();
    }
}
