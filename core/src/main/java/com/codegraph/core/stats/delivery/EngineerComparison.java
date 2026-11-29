package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One period's total against what an industry-median engineer produces in the same
 * period, by one measure (PRs or lines). {@code equivalentEngineers} is the period
 * total expressed as a headcount at the baseline rate.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EngineerComparison(
        double periodValue,
        double baselinePerWeek,
        double periodWeeks,
        double baselineForPeriod,
        double equivalentEngineers,
        String source) {
}
