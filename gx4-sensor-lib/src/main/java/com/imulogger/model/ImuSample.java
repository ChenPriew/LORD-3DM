package com.imulogger.model;

/**
 * One sampled row of IMU data, taken at a fixed interval from the latest
 * decoded values (mirrors the "row" object pushed into dataBuffer in the
 * original main.js: t, ax..az, gx..gz, mx..mz, roll/pitch/yaw).
 *
 * Fields use Double (not double) so a channel that hasn't been received
 * yet (e.g. magnetometer on a 3DM-GX4-15, which has none) can be null and
 * rendered as "—", exactly like the web version's fmt().
 */
public record ImuSample(
        long timestampMs,
        Double ax, Double ay, Double az,
        Double gx, Double gy, Double gz,
        Double mx, Double my, Double mz,
        Double roll, Double pitch, Double yaw) {
    public static String fmt(Double v) {
        return v == null ? "\u2014" : String.format("%.6f", v);
    }
}
