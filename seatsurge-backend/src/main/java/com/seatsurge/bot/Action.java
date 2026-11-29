package com.seatsurge.bot;

/** What the sale flow does with a session, from least to most severe. */
public enum Action {
    ALLOW("Allow"),
    DEPRIORITISE("Deprioritise"),
    CHALLENGE("Challenge"),
    BLOCK("Block");

    private final String label;

    Action(String label) {
        this.label = label;
    }

    /** Capitalised name shown on the dashboard. */
    public String label() {
        return label;
    }

    /** Risk score to action. The same thresholds are used by the model; the rules fallback sets its own. */
    public static Action fromScore(double p) {
        if (p >= 0.90) return BLOCK;
        if (p >= 0.70) return CHALLENGE;
        if (p >= 0.45) return DEPRIORITISE;
        return ALLOW;
    }
}
