package com.codegraph.core.stats.delivery;

import java.util.function.Predicate;

/** Delivery stats: lines changed and PRs merged per repo, and rolled up across the repos a caller may see. */
public interface DeliveryStatsService {

    /** Rolls up delivery stats for {@code query.repoId()}, or every visible repo when it is null. */
    DeliveryRollup rollup(DeliveryQuery query, Predicate<String> visible);
}
