package com.codegraph.core.stats.delivery;

/** Compares a period's total against a configurable per-week industry baseline. */
public final class EngineerBaseline {

    private EngineerBaseline() {}

    /**
     * {@code baselineForPeriod = baselinePerWeek * periodWeeks}; {@code equivalentEngineers =
     * periodValue / baselineForPeriod}. {@code periodWeeks} is the period's exact fractional
     * number of weeks ({@link Bucketer#fractionalWeeks}), not rounded to the bucket granularity.
     */
    public static EngineerComparison compare(double periodValue, double baselinePerWeek, double periodWeeks, String source) {
        if (periodWeeks <= 0) throw new IllegalArgumentException("periodWeeks must be > 0");
        if (baselinePerWeek <= 0) throw new IllegalArgumentException("baselinePerWeek must be > 0");
        double baselineForPeriod = baselinePerWeek * periodWeeks;
        double equivalentEngineers = periodValue / baselineForPeriod;
        return new EngineerComparison(periodValue, baselinePerWeek, periodWeeks, baselineForPeriod, equivalentEngineers, source);
    }
}
