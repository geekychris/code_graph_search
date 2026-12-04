package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Locale;

/** A timeline granularity for delivery stats, always truncated in UTC. */
public enum Bucket {
    DAY, WEEK, MONTH;

    /** The start of the bucket containing {@code instant}: midnight UTC, the preceding Monday for WEEK, or the 1st for MONTH. */
    public Instant truncate(Instant instant) {
        LocalDate date = instant.atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate truncated = switch (this) {
            case DAY -> date;
            case WEEK -> date.minusDays(date.getDayOfWeek().getValue() - 1L); // Monday == 1
            case MONTH -> date.withDayOfMonth(1);
        };
        return truncated.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    /** The start of the next bucket after a truncated instant. */
    public Instant next(Instant truncated) {
        ZonedDateTime z = truncated.atZone(ZoneOffset.UTC);
        return switch (this) {
            case DAY -> z.plusDays(1).toInstant();
            case WEEK -> z.plusWeeks(1).toInstant();
            case MONTH -> z.plusMonths(1).toInstant();
        };
    }

    @JsonValue
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    @JsonCreator
    public static Bucket fromId(String id) {
        return valueOf(id.toUpperCase(Locale.ROOT));
    }
}
