package com.codegraph.app.stats.delivery;

import com.codegraph.core.stats.delivery.*;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BucketerTest {

    @Test
    void fractionalWeeksOfATenDayPeriod() {
        Instant from = Instant.parse("2026-01-01T00:00:00Z");
        Instant to = Instant.parse("2026-01-11T00:00:00Z"); // 10 days later
        assertThat(Bucketer.fractionalWeeks(from, to)).isEqualTo(10 / 7.0);
    }

    @Test
    void weekBucketTruncatesToThePrecedingMondayUtc() {
        Instant wednesdayNoon = Instant.parse("2026-03-04T12:00:00Z"); // a Wednesday
        Instant expectedMonday = Instant.parse("2026-03-02T00:00:00Z");
        assertThat(Bucket.WEEK.truncate(wednesdayNoon)).isEqualTo(expectedMonday);
    }

    @Test
    void periodStartingAndEndingMidWeekProducesPartialFirstAndLastBuckets() {
        Instant from = Instant.parse("2026-03-04T12:00:00Z"); // Wednesday noon
        Instant to = Instant.parse("2026-03-19T06:00:00Z");   // Thursday morning

        List<Bucketer.Range> ranges = Bucketer.ranges(from, to, Bucket.WEEK);

        assertThat(ranges).hasSize(3);
        assertThat(ranges.get(0).start()).isEqualTo(from);
        assertThat(ranges.get(0).end()).isEqualTo(Instant.parse("2026-03-09T00:00:00Z"));
        assertThat(ranges.get(1).start()).isEqualTo(Instant.parse("2026-03-09T00:00:00Z"));
        assertThat(ranges.get(1).end()).isEqualTo(Instant.parse("2026-03-16T00:00:00Z"));
        assertThat(ranges.get(2).start()).isEqualTo(Instant.parse("2026-03-16T00:00:00Z"));
        assertThat(ranges.get(2).end()).isEqualTo(to);
    }

    @Test
    void dayAndMonthTruncateCorrectlyAcrossAUtcMonthBoundary() {
        Instant lateJan = Instant.parse("2026-01-31T23:30:00Z");
        assertThat(Bucket.DAY.truncate(lateJan)).isEqualTo(Instant.parse("2026-01-31T00:00:00Z"));
        assertThat(Bucket.DAY.next(Bucket.DAY.truncate(lateJan))).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
        assertThat(Bucket.MONTH.truncate(lateJan)).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));

        Instant earlyFeb = Instant.parse("2026-02-01T05:00:00Z");
        assertThat(Bucket.MONTH.truncate(earlyFeb)).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
        assertThat(Bucket.MONTH.next(Bucket.MONTH.truncate(lateJan))).isEqualTo(Instant.parse("2026-02-01T00:00:00Z"));
    }

    @Test
    void indexOfFindsTheRangeContainingAnInstant() {
        Instant from = Instant.parse("2026-03-04T12:00:00Z");
        Instant to = Instant.parse("2026-03-19T06:00:00Z");
        List<Bucketer.Range> ranges = Bucketer.ranges(from, to, Bucket.WEEK);

        assertThat(Bucketer.indexOf(ranges, from)).isZero();
        assertThat(Bucketer.indexOf(ranges, Instant.parse("2026-03-10T00:00:00Z"))).isEqualTo(1);
        assertThat(Bucketer.indexOf(ranges, Instant.parse("2026-03-18T00:00:00Z"))).isEqualTo(2);
        assertThat(Bucketer.indexOf(ranges, Instant.parse("2026-01-01T00:00:00Z"))).isEqualTo(-1);
        assertThat(Bucketer.indexOf(ranges, to)).isEqualTo(-1); // end is exclusive
    }
}
