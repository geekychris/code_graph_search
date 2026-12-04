package com.codegraph.core.stats.delivery;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Splits a period into bucket-sized ranges, and the fractional weeks it spans. */
public final class Bucketer {

    private static final double MILLIS_PER_WEEK = 7.0 * 24 * 60 * 60 * 1000;

    private Bucketer() {}

    /** One bucket's clipped range inside the requested period: {@code [start, end)}. */
    public record Range(Instant start, Instant end) {}

    /** The exact number of weeks between {@code from} and {@code to}, for dividing totals by. */
    public static double fractionalWeeks(Instant from, Instant to) {
        return Duration.between(from, to).toMillis() / MILLIS_PER_WEEK;
    }

    /**
     * {@code bucket}-sized ranges covering {@code [from, to)}. The first and last ranges are
     * clipped to the period, so they can be shorter than a full bucket.
     */
    public static List<Range> ranges(Instant from, Instant to, Bucket bucket) {
        List<Range> out = new ArrayList<>();
        if (!from.isBefore(to)) return out;
        Instant cursor = bucket.truncate(from);
        while (cursor.isBefore(to)) {
            Instant end = bucket.next(cursor);
            Instant start = cursor.isBefore(from) ? from : cursor;
            Instant clippedEnd = end.isAfter(to) ? to : end;
            out.add(new Range(start, clippedEnd));
            cursor = end;
        }
        return out;
    }

    /** The index of the range containing {@code instant}, or -1 when it falls outside all of them. */
    public static int indexOf(List<Range> ranges, Instant instant) {
        for (int i = 0; i < ranges.size(); i++) {
            Range r = ranges.get(i);
            if (!instant.isBefore(r.start()) && instant.isBefore(r.end())) return i;
        }
        return -1;
    }
}
