package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/** One timeline point: lines changed, PRs merged and commits within {@code [start, end)}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DeliveryBucket(Instant start, Instant end, LineChangeSummary lines, long prsMerged, long commits) {

    public static DeliveryBucket empty(Instant start, Instant end) {
        return new DeliveryBucket(start, end, LineChangeSummary.ZERO, 0, 0);
    }
}
