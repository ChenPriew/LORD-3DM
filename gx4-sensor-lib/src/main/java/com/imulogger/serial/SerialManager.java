package com.imulogger.serial;

import com.fazecast.jSerialComm.SerialPort;
import com.imulogger.mip.MipParser;
import com.imulogger.model.LatestReading;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages the serial connection and a dedicated background reader thread.
 *
 * This replaces two things from the web version at once:
 *  - navigator.serial (Web Serial API)      -> jSerialComm's SerialPort
 *  - the dedicated Worker thread that read + parsed off the main thread
 *    (so a native "Save As" dialog on the UI thread could never overflow
 *    the OS serial buffer)                  -> a plain background Thread
 *    here, since JavaFX has the same constraint: blocking the UI thread
 *    would otherwise stall reads.
 */
public final class SerialManager {

    public static final int BAUD_RATE = 115200;

    /** Callbacks delivered off the reader thread — hop to the UI thread before touching JavaFX nodes. */
    public interface Callback {
        void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                     boolean latestTouched, List<MipParser.LogLine> logs);
        void onDescriptorSet(int descSet);
        void onReadError(String message, boolean isOverrun);

        /**
         * Fired synchronously on the reader thread with every raw chunk read
         * straight off the wire, before any MIP parsing happens — this is
         * the actual bytes the sensor sent, unfiltered.
         * IMPORTANT: {@code data} is a reused internal buffer; only the
         * first {@code len} bytes are valid, and the array must NOT be
         * retained past the end of this call (copy it if you need to keep
         * it around). Default no-op so existing callbacks don't break.
         */
        default void onRawBytes(byte[] data, int len) {}
    }

    private SerialPort port;
    private Thread readerThread;
    private final AtomicBoolean keepReading = new AtomicBoolean(false);
    private MipParser parser;
    private final LatestReading latest;

    public SerialManager(LatestReading latest) {
        this.latest = latest;
    }

    /** Lists available serial port descriptor strings (system port name + description). */
    public static List<String> listPortDescriptions() {
        SerialPort[] ports = SerialPort.getCommPorts();
        return java.util.Arrays.stream(ports)
                .map(p -> p.getSystemPortName() + " \u2014 " + p.getPortDescription())
                .toList();
    }

    public static SerialPort[] listPorts() {
        return SerialPort.getCommPorts();
    }

    public boolean isConnected() {
        return port != null && port.isOpen();
    }

    /** Opens the given port at 115200 baud and starts the background read loop. */
    public void connect(SerialPort selectedPort, Callback callback) throws IOException {
        port = selectedPort;
        port.setBaudRate(BAUD_RATE);
        port.setNumDataBits(8);
        port.setNumStopBits(SerialPort.ONE_STOP_BIT);
        port.setParity(SerialPort.NO_PARITY);
        // Block on read() until at least 1 byte is available, no timeout — mirrors the
        // Worker's `await reader.read()` which waits for data indefinitely.
        port.setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, 0, 0);

        if (!port.openPort()) {
            throw new IOException("\u0e40\u0e1b\u0e34\u0e14 port \u0e44\u0e21\u0e48\u0e2a\u0e33\u0e40\u0e23\u0e47\u0e08: " + port.getSystemPortName());
        }

        parser = new MipParser(latest, new MipParser.Listener() {
            @Override
            public void onChunk(long totalRawBytes, long packetCount, long checksumErrCount,
                                 boolean latestTouched, List<MipParser.LogLine> logs) {
                if (latestTouched) latest.lastPacketAt.set(System.currentTimeMillis());
                callback.onChunk(totalRawBytes, packetCount, checksumErrCount, latestTouched, logs);
            }

            @Override
            public void onDescriptorSet(int descSet) {
                callback.onDescriptorSet(descSet);
            }
        });
        parser.reset();

        startReaderThread(callback);
    }

    private void startReaderThread(Callback callback) {
        keepReading.set(true);
        readerThread = new Thread(() -> readLoop(callback), "imu-serial-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void readLoop(Callback callback) {
        InputStream in = port.getInputStream();
        byte[] buf = new byte[4096];
        try {
            while (keepReading.get()) {
                int n = in.read(buf);
                if (n < 0) break; // stream closed
                if (n > 0) {
                    // hand the raw bytes to the callback first — this is the
                    // sensor's actual output, untouched by MIP parsing
                    callback.onRawBytes(buf, n);
                    // parser mutates `latest` and computes log lines; safe to call directly,
                    // this whole method runs on the dedicated reader thread only.
                    parser.onBytesReceived(buf, n);
                }
            }
        } catch (IOException e) {
            if (keepReading.get()) {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                boolean overrun = msg.toLowerCase().contains("overrun");
                callback.onReadError(msg, overrun);
            }
        }
    }

    /** Stops the reader thread and closes the port. */
    public void disconnect() {
        keepReading.set(false);
        if (port != null) {
            try {
                port.closePort();
            } catch (Exception ignored) {
            }
        }
        if (readerThread != null) {
            try {
                readerThread.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        readerThread = null;
        port = null;
    }

    /** Closes and reopens the port after a buffer overrun, then restarts the reader thread. */
    public boolean reopenAfterOverrun(Callback callback) {
        try {
            keepReading.set(false);
            port.closePort();
            Thread.sleep(200);
            if (!port.openPort()) return false;
            if (readerThread != null) readerThread.join(500);
            startReaderThread(callback);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Sends a raw, already-checksummed MIP command packet. */
    public void sendCommand(byte[] packet) throws IOException {
        if (port == null || !port.isOpen()) {
            throw new IOException("\u0e22\u0e31\u0e07\u0e44\u0e21\u0e48\u0e44\u0e14\u0e49\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d port");
        }
        OutputStream out = port.getOutputStream();
        out.write(packet);
        out.flush();
    }

    public String portInfo() {
        if (port == null) return "\u2014 \u0e44\u0e21\u0e48\u0e44\u0e14\u0e49\u0e40\u0e0a\u0e37\u0e48\u0e2d\u0e21\u0e15\u0e48\u0e2d \u2014";
        return port.getSystemPortName() + " (" + port.getDescriptivePortName() + ")";
    }
}
