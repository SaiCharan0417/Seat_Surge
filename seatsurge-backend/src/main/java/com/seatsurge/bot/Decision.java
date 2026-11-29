package com.seatsurge.bot;

/**
 * One screening decision, with the reason a judge can read on the dashboard.
 * source is "model" (the trained classifier) or "rules" (the fallback).
 */
public record Decision(Action action, double score, String reason, String source) {}
