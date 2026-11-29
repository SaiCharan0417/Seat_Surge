package com.seatsurge.payment;

import java.util.function.LongSupplier;

/**
 * Hand-written circuit breaker for the payment service.
 *
 * CLOSED    : calls go through. N failures in a row open the circuit.
 * OPEN      : calls are rejected immediately (the user is told "you were not charged, retry shortly")
 *             so a dead payment service cannot pile up threads. After openMs it lets one trial through.
 * HALF_OPEN : one trial call is in flight. Success closes the circuit, failure re-opens it.
 */
public final class CircuitBreaker {
    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long openMs;
    private final LongSupplier clock;

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private long openedAt = 0;
    private boolean trialInFlight = false;

    public CircuitBreaker(int failureThreshold, long openMs, LongSupplier clockMillis) {
        this.failureThreshold = failureThreshold;
        this.openMs = openMs;
        this.clock = clockMillis;
    }

    public CircuitBreaker(int failureThreshold, long openMs) {
        this(failureThreshold, openMs, System::currentTimeMillis);
    }

    /** Ask before calling the payment service. */
    public synchronized boolean allowRequest() {
        switch (state) {
            case CLOSED:
                return true;
            case OPEN:
                if (clock.getAsLong() - openedAt >= openMs) {
                    state = State.HALF_OPEN;
                    trialInFlight = true;
                    return true;
                }
                return false;
            default: // HALF_OPEN: only one trial at a time
                if (!trialInFlight) {
                    trialInFlight = true;
                    return true;
                }
                return false;
        }
    }

    public synchronized void recordSuccess() {
        consecutiveFailures = 0;
        trialInFlight = false;
        state = State.CLOSED;
    }

    public synchronized void recordFailure() {
        trialInFlight = false;
        if (state == State.HALF_OPEN) {
            open();
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) open();
    }

    private void open() {
        state = State.OPEN;
        openedAt = clock.getAsLong();
    }

    public synchronized State state() {
        if (state == State.OPEN && clock.getAsLong() - openedAt >= openMs) return State.HALF_OPEN;
        return state;
    }
}
