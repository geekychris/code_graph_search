package com.codegraph.core.stats.delivery;

import java.time.Instant;

/** A delivery-stats request: one repo or (when {@code repoId} is null) every visible repo. */
public record DeliveryQuery(String repoId, Instant from, Instant to, Bucket bucket) {}
