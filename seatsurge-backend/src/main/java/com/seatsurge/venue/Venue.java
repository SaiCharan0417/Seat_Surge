package com.seatsurge.venue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The one venue: 50 rows x 100 seats = 5,000 seats. Seat index = row * COLS + col (0-based). */
public final class Venue {
    public static final int ROWS = 50;
    public static final int COLS = 100;
    public static final int SEATS = ROWS * COLS;
    public static final int MAX_GROUP = 6;

    private Venue() {}

    public static int row(int seat) {
        return seat / COLS;
    }

    public static int col(int seat) {
        return seat % COLS;
    }

    /** Premium rows 1-10, Gold rows 11-30, Silver rows 31-50 (matches the React app). */
    public static int price(int seat) {
        int r = row(seat);
        if (r < 10) return 4000;
        if (r < 30) return 2500;
        return 1200;
    }

    public static int total(List<Integer> seats) {
        int sum = 0;
        for (int s : seats) sum += price(s);
        return sum;
    }

    /**
     * A group must be 1-6 seats, distinct, inside the venue, in ONE row and side by side.
     * Returns null when valid, otherwise a message that is safe to show to the user.
     */
    public static String validateGroup(List<Integer> seats) {
        if (seats == null || seats.isEmpty()) return "Choose at least one seat.";
        if (seats.size() > MAX_GROUP) return "You can hold at most " + MAX_GROUP + " seats at once.";
        Set<Integer> seen = new HashSet<>();
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (Integer s : seats) {
            if (s == null || s < 0 || s >= SEATS) return "That seat does not exist.";
            if (!seen.add(s)) return "The same seat was chosen twice.";
            min = Math.min(min, s);
            max = Math.max(max, s);
        }
        if (row(min) != row(max)) return "Seats in a group must be in the same row.";
        if (max - min != seats.size() - 1) return "Seats in a group must be side by side.";
        return null;
    }
}
