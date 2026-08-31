package com.imulogger.serial;

import com.imulogger.model.ImuSample;
import com.imulogger.model.LatestReading;

import java.util.ArrayList;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Ports the sampling/export timer logic from main.js (sampleTimer, exportTimer,
 * countdownTimer, singleShotTimer, beginLogging/stopLogging). Two modes:
 *   CONTINUOUS - sample every sampleMs, export every exportSec, repeat until stopped.
 *   SINGLE     - sample every sampleMs for exactly exportSec, export once, auto-stop.
 */
public final class LoggingSession {

    public enum Mode { CONTINUOUS, SINGLE }

    public interface Callback {
        void onSample(ImuSample sample, int bufferedCount);
        void onExportDue(List<ImuSample> bufferSnapshot);   // buffer already cleared by caller
        void onCountdownTick(double secondsRemaining);
        void onStopped(int leftoverCount);
    }

    private final LatestReading latest;
    private final Callback callback;

    private Timer timer;
    private final List<ImuSample> buffer = new CopyOnWriteArrayList<>();
    private volatile Mode mode;
    private volatile long nextExportAtMs;
    private volatile boolean running = false;

    public LoggingSession(LatestReading latest, Callback callback) {
        this.latest = latest;
        this.callback = callback;
    }

    public boolean isRunning() { return running; }

    /**
     * @param sampleMs   sampling interval in ms (min 10, matches JS clamp)
     * @param exportMin  minutes part of the export interval
     * @param exportSecPart seconds part (0-59) of the export interval
     */
    public void begin(Mode mode, int sampleMs, int exportMin, int exportSecPart) {
        stop(true); // safety: clear any previous session without double-export

        this.mode = mode;
        int clampedSampleMs = Math.max(10, sampleMs);
        int clampedMin = Math.max(0, exportMin);
        int clampedSecPart = Math.max(0, Math.min(59, exportSecPart));
        int exportSec = Math.max(1, clampedMin * 60 + clampedSecPart);

        buffer.clear();
        timer = new Timer("imu-logging-session", true);
        running = true;

        timer.scheduleAtFixedRate(new TimerTask() {
            @Override public void run() {
                ImuSample s = latest.snapshot();
                buffer.add(s);
                callback.onSample(s, buffer.size());
            }
        }, 0, clampedSampleMs);

        nextExportAtMs = System.currentTimeMillis() + exportSec * 1000L;
        timer.scheduleAtFixedRate(new TimerTask() {
            @Override public void run() {
                double remain = Math.max(0, nextExportAtMs - System.currentTimeMillis());
                callback.onCountdownTick(remain / 1000.0);
            }
        }, 0, 250);

        if (mode == Mode.CONTINUOUS) {
            timer.scheduleAtFixedRate(new TimerTask() {
                @Override public void run() {
                    flushExport();
                    nextExportAtMs = System.currentTimeMillis() + exportSec * 1000L;
                }
            }, exportSec * 1000L, exportSec * 1000L);
        } else {
            timer.schedule(new TimerTask() {
                @Override public void run() {
                    stop(false); // exports remaining buffer, matches single-shot auto-stop
                }
            }, exportSec * 1000L);
        }
    }

    /** Snapshots + clears the buffer, then hands it to the export callback. */
    private void flushExport() {
        if (buffer.isEmpty()) return;
        List<ImuSample> snapshot = new ArrayList<>(buffer);
        buffer.clear();
        callback.onExportDue(snapshot);
    }

    /**
     * Stops all timers. If suppressExport is false and samples remain, exports
     * the leftover buffer first (mirrors stopLogging()'s default behavior).
     */
    public void stop(boolean suppressExport) {
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
        boolean wasRunning = running;
        running = false;
        if (!wasRunning) return;

        int leftover = buffer.size();
        if (!suppressExport && leftover > 0) {
            flushExport();
        }
        callback.onStopped(leftover);
    }
}
