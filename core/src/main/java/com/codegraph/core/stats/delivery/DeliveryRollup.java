package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * Delivery stats for everything the caller asked for: totals (one repo, or every visible
 * repo combined), a timeline, the two engineer comparisons kept separate (never blended),
 * and a per-repo breakdown.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DeliveryRollup(
        DeliveryQuery query,
        LineChangeSummary lines,
        long prsMerged,
        long commits,
        List<String> activeAuthorEmails,
        List<DeliveryBucket> buckets,
        EngineerComparison byPrs,
        EngineerComparison byLines,
        List<DeliveryRepoStats> byRepo,
        List<RepoSkipped> reposSkipped) {

    @JsonIgnore
    public int activeAuthors() {
        return activeAuthorEmails == null ? 0 : activeAuthorEmails.size();
    }

    /** A repo that couldn't be counted: no usable git checkout, or not visible to the caller. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RepoSkipped(String repoId, String reason) {}
}
