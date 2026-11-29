package com.seatsurge.bot;

/**
 * What we know about one browsing session when it joins the queue or tries to hold seats.
 *
 * writesPerMin   state-changing requests (join, hold, pay) in the last minute, counted by Redis
 * meanGapMs      average time between the user's clicks/keys (from the browser's telemetry)
 * minGapMs       the shortest gap between two actions
 * inputEvents    pointer moves + clicks + key presses in the last 5 s window (keyboard users count too)
 * sessionAgeSec  seconds since the session was created
 * ipUsers        distinct sessions seen from the same IP in the last 2 minutes
 * hasTelemetry   whether the browser has reported any activity yet
 *
 * When there is no telemetry, the three browser-side numbers are replaced by typical human
 * values, so the missing data speaks only through hasTelemetry and cannot look bot-like by itself.
 */
public record BotFeatures(double writesPerMin, double meanGapMs, double minGapMs, double inputEvents,
                          double sessionAgeSec, double ipUsers, boolean hasTelemetry) {

    public static final String[] NAMES = {
        "write rate", "average gap", "shortest gap", "input activity", "session age", "sessions on this IP", "no telemetry"
    };
    public static final int SIZE = NAMES.length;

    public static final double IMPUTED_MEAN_GAP = 1800;
    public static final double IMPUTED_MIN_GAP = 350;
    public static final double IMPUTED_INPUT = 50;

    /** Log-scaled numeric vector fed to the model. */
    public double[] vector() {
        double mean = hasTelemetry ? meanGapMs : IMPUTED_MEAN_GAP;
        double min = hasTelemetry ? minGapMs : IMPUTED_MIN_GAP;
        double input = hasTelemetry ? inputEvents : IMPUTED_INPUT;
        return new double[] {
            Math.log1p(Math.max(0, writesPerMin)),
            Math.log1p(Math.max(0, mean)),
            Math.log1p(Math.max(0, min)),
            Math.log1p(Math.max(0, input)),
            Math.log1p(Math.max(0, sessionAgeSec)),
            Math.log1p(Math.min(50, Math.max(0, ipUsers))),
            hasTelemetry ? 0.0 : 1.0
        };
    }

    /** Plain-English description of one feature's raw value, used in decision reasons. */
    public String describe(int feature) {
        switch (feature) {
            case 0: return String.format("%.0f write requests/min", writesPerMin);
            case 1: return hasTelemetry ? String.format("%.0f ms between actions on average", meanGapMs) : "no activity data";
            case 2: return hasTelemetry ? String.format("%.0f ms between the fastest two actions", minGapMs) : "no activity data";
            case 3: return hasTelemetry ? String.format("%.0f pointer/keyboard events in 5 s", inputEvents) : "no activity data";
            case 4: return sessionAgeSec < 120 ? String.format("session only %.0f s old", sessionAgeSec) : String.format("session %.0f min old", sessionAgeSec / 60);
            case 5: return ipUsers <= 1 ? "only session on this IP" : String.format("%.0f sessions share this IP", ipUsers);
            default: return "browser reported no activity";
        }
    }
}
