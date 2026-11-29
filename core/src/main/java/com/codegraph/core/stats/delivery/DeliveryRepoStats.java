package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * One repo's delivery stats over a queried period: lines changed on the default branch,
 * PRs merged (however they were counted), commits and active authors, bucketed for a
 * timeline.
 *
 * <p>{@code githubReportedLines} is the sum of each merged PR's own additions/deletions
 * as GitHub reports them, only present when {@code prCountingMethod} is {@code
 * github-api}; it is null under the merge-commit fallback. It is reported alongside,
 * never instead of, {@code lines} — which always comes from {@code git log} over the
 * whole branch and so stays comparable across repos regardless of PR-counting method.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DeliveryRepoStats(
        String repoId,
        String branch,
        LineChangeSummary lines,
        long prsMerged,
        String prCountingMethod,
        LineCounts githubReportedLines,
        long commits,
        List<String> activeAuthorEmails,
        List<DeliveryBucket> buckets) {

    @JsonIgnore
    public int activeAuthors() {
        return activeAuthorEmails == null ? 0 : activeAuthorEmails.size();
    }
}
