package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * One repo's delivery stats over a queried period: lines changed on the default branch,
 * PRs merged (however they were counted), commits and active authors, bucketed for a
 * timeline.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DeliveryRepoStats(
        String repoId,
        String branch,
        LineChangeSummary lines,
        long prsMerged,
        String prCountingMethod,
        long commits,
        List<String> activeAuthorEmails,
        List<DeliveryBucket> buckets) {

    @JsonIgnore
    public int activeAuthors() {
        return activeAuthorEmails == null ? 0 : activeAuthorEmails.size();
    }
}
