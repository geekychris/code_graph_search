package com.codegraph.core.stats.delivery;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/** Parses the {@code repo}/{@code from}/{@code to}/{@code bucket} query params shared by REST and MCP. */
public final class DeliveryQueryParsing {

    public static final int DEFAULT_WINDOW_DAYS = 90;

    /**
     * Granularity an omitted {@code to} is rounded down to before it enters
     * {@code DeliveryStatsServiceImpl}'s cache key. Without this, every call that
     * defaults {@code to} (a bare {@code GET /api/stats/delivery}, or the MCP tool's
     * own "how much changed last month" usage) would carry a distinct sub-second
     * timestamp and never hit the cache, so {@code git log} would rerun on every
     * request regardless of caching. Rounding shifts the effective window by at most
     * this long, negligible against the 90-day default window.
     */
    static final long DEFAULT_TO_QUANTUM_SECONDS = 5 * 60;

    private DeliveryQueryParsing() {}

    public static Bucket parseBucket(String s) {
        if (s == null || s.isBlank()) return Bucket.WEEK;
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "day" -> Bucket.DAY;
            case "week" -> Bucket.WEEK;
            case "month" -> Bucket.MONTH;
            default -> throw new IllegalArgumentException("bucket must be one of day, week, month");
        };
    }

    public static Instant parseInstantOr(String s, Instant fallback) {
        if (s == null || s.isBlank()) return fallback;
        String trimmed = s.trim();
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException e) {
            try {
                return LocalDate.parse(trimmed).atStartOfDay(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException e2) {
                throw new IllegalArgumentException("Invalid date/time '" + s + "': use ISO-8601 (2026-01-01 or 2026-01-01T00:00:00Z)");
            }
        }
    }

    /** {@code to} defaults to {@code now} (rounded down, see {@link #DEFAULT_TO_QUANTUM_SECONDS}); {@code from} to 90 days before {@code to}; {@code bucket} to week. */
    public static DeliveryQuery parse(String repoId, String from, String to, String bucket, Instant now) {
        Instant parsedTo = parseInstantOr(to, quantizeDown(now, DEFAULT_TO_QUANTUM_SECONDS));
        Instant parsedFrom = parseInstantOr(from, parsedTo.minus(DEFAULT_WINDOW_DAYS, ChronoUnit.DAYS));
        if (!parsedFrom.isBefore(parsedTo)) {
            throw new IllegalArgumentException("from must be before to");
        }
        Bucket b = parseBucket(bucket);
        String repo = repoId == null || repoId.isBlank() ? null : repoId.trim();
        return new DeliveryQuery(repo, parsedFrom, parsedTo, b);
    }

    /** Rounds an instant down to the preceding multiple of {@code quantumSeconds}. */
    static Instant quantizeDown(Instant instant, long quantumSeconds) {
        long epochSeconds = instant.getEpochSecond();
        long floored = Math.floorDiv(epochSeconds, quantumSeconds) * quantumSeconds;
        return Instant.ofEpochSecond(floored);
    }
}
