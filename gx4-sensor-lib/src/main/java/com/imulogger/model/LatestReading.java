package com.imulogger.model;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe holder for the most recently decoded sensor values.
 * Written by the serial reader thread, read by the JavaFX UI thread and by
 * the sampling timer. Mirrors the `latest` object in the original main.js.
 *
 * Individual fields are plain volatile doubles guarded by NaN-as-"no value"
 * (rather than boxed Double + a lock) so the hot read path off the serial
 * thread stays lock-free and cheap.
 */
public final class LatestReading {

    public volatile double ax = Double.NaN, ay = Double.NaN, az = Double.NaN;
    public volatile double gx = Double.NaN, gy = Double.NaN, gz = Double.NaN;
    public volatile double mx = Double.NaN, my = Double.NaN, mz = Double.NaN;
    public volatile double roll = Double.NaN, pitch = Double.NaN, yaw = Double.NaN;

    public final AtomicLong lastPacketAt = new AtomicLong(0);

    public static Double box(double v) {
        return Double.isNaN(v) ? null : v;
    }

    /** Snapshot the current values into an immutable ImuSample stamped with now(). */
    public ImuSample snapshot() {
        return new ImuSample(
                System.currentTimeMillis(),
                box(ax), box(ay), box(az),
                box(gx), box(gy), box(gz),
                box(mx), box(my), box(mz),
                box(roll), box(pitch), box(yaw)
        );
    }
}
