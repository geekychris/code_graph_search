package com.codegraph.app.stats.delivery;

import com.codegraph.core.stats.delivery.DeliveryQuery;
import com.codegraph.core.stats.delivery.DeliveryQueryParsing;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** The cache-key-stability behaviour behind an omitted {@code to}: see DeliveryQueryParsing.DEFAULT_TO_QUANTUM_SECONDS. */
class DeliveryQueryParsingTest {

    private static final long QUANTUM_SECONDS = 300; // DeliveryQueryParsing.DEFAULT_TO_QUANTUM_SECONDS

    @Test
    void omittedToIsRoundedDownSoRepeatedDefaultCallsShareACacheKey() {
        Instant arbitrary = Instant.ofEpochSecond(1_700_000_037L); // not aligned to the quantum
        long bucketStart = Math.floorDiv(arbitrary.getEpochSecond(), QUANTUM_SECONDS) * QUANTUM_SECONDS;

        Instant now1 = Instant.ofEpochSecond(bucketStart);
        Instant now2 = Instant.ofEpochSecond(bucketStart + QUANTUM_SECONDS - 1); // last second of the same bucket
        Instant now3 = Instant.ofEpochSecond(bucketStart + QUANTUM_SECONDS); // first second of the next bucket

        DeliveryQuery q1 = DeliveryQueryParsing.parse(null, null, null, null, now1);
        DeliveryQuery q2 = DeliveryQueryParsing.parse(null, null, null, null, now2);
        DeliveryQuery q3 = DeliveryQueryParsing.parse(null, null, null, null, now3);

        assertThat(q1.to()).isEqualTo(Instant.ofEpochSecond(bucketStart));
        assertThat(q2.to()).isEqualTo(q1.to());
        assertThat(q3.to()).isNotEqualTo(q1.to());
    }

    @Test
    void explicitToIsUsedVerbatimNotRounded() {
        Instant to = Instant.parse("2026-01-01T12:34:56Z");
        DeliveryQuery q = DeliveryQueryParsing.parse(null, null, to.toString(), null, Instant.now());
        assertThat(q.to()).isEqualTo(to);
    }
}
