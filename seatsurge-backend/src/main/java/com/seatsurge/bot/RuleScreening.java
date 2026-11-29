package com.seatsurge.bot;

/**
 * Fallback screening used when the classifier is switched off or throws. Plain thresholds, no
 * training, so the sale never runs without protection.
 */
public final class RuleScreening {
    private RuleScreening() {}

    public static Decision decide(BotFeatures f) {
        if (f.writesPerMin() > 100) {
            return new Decision(Action.BLOCK, 0.95, String.format("%.0f write requests/min is above the 100/min limit", f.writesPerMin()), "rules");
        }
        if (f.hasTelemetry() && f.minGapMs() < 40 && f.inputEvents() < 3) {
            return new Decision(Action.CHALLENGE, 0.80, String.format("actions %.0f ms apart with no pointer or keyboard activity", f.minGapMs()), "rules");
        }
        if (f.writesPerMin() > 40) {
            return new Decision(Action.CHALLENGE, 0.78, String.format("%.0f write requests/min is above the 40/min limit", f.writesPerMin()), "rules");
        }
        if (!f.hasTelemetry() && f.sessionAgeSec() < 3 && f.writesPerMin() > 8) {
            return new Decision(Action.CHALLENGE, 0.75, "brand-new session acting immediately with no browser activity", "rules");
        }
        if (f.ipUsers() >= 8) {
            return new Decision(Action.DEPRIORITISE, 0.55, String.format("%.0f sessions share this IP", f.ipUsers()), "rules");
        }
        return new Decision(Action.ALLOW, 0.10, "No rule triggered", "rules");
    }
}
