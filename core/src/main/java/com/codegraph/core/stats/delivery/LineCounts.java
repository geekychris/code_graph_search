package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Additions and deletions over some set of commits. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LineCounts(long additions, long deletions) {

    public static final LineCounts ZERO = new LineCounts(0, 0);

    public long total() {
        return additions + deletions;
    }

    public LineCounts add(LineCounts other) {
        return new LineCounts(additions + other.additions, deletions + other.deletions);
    }
}
