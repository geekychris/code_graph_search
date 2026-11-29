package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitHubClient;
import com.codegraph.core.stats.delivery.LineCounts;
import com.codegraph.core.stats.delivery.NumstatParser;
import com.codegraph.core.stats.delivery.PrCommitMatcher;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Counts pull requests merged in a period, either from the GitHub API or, when no token
 * is configured (or the repo isn't on github.com), from merge-commit and squash-merge
 * commit subjects. Either way the result records which method was used.
 */
public final class PrCounter {

    public static final String METHOD_GITHUB_API = "github-api";
    public static final String METHOD_MERGE_COMMITS = "merge-commits";

    private PrCounter() {}

    /**
     * How many PRs merged, which method counted them, when each one merged (for
     * bucketing), and {@code githubLines} — the sum of each PR's own additions/deletions
     * as GitHub reports them, only available via {@link #viaGithubApi}. This is kept
     * separate from, and never substituted for, the git-log-derived lines-changed total
     * (see DeliveryRepoStats.lines()): the latter stays method-independent because it
     * already walks every commit on the branch regardless of how PRs were counted.
     */
    public record Result(long count, String method, List<Instant> mergedAt, LineCounts githubLines) {}

    public static Result viaGithubApi(List<GitHubClient.PullRequestSummary> prs) {
        long additions = prs.stream().mapToLong(GitHubClient.PullRequestSummary::additions).sum();
        long deletions = prs.stream().mapToLong(GitHubClient.PullRequestSummary::deletions).sum();
        return new Result(prs.size(), METHOD_GITHUB_API,
                prs.stream().map(GitHubClient.PullRequestSummary::mergedAt).toList(),
                new LineCounts(additions, deletions));
    }

    /** {@code commits} should include merge commits (unlike the numstat log used for lines changed). */
    public static Result viaMergeCommits(List<NumstatParser.CommitChange> commits) {
        TreeSet<Integer> seen = new TreeSet<>();
        List<Instant> mergedAt = new ArrayList<>();
        for (NumstatParser.CommitChange c : commits) {
            PrCommitMatcher.match(c.subject()).ifPresent(m -> {
                if (seen.add(m.prNumber())) mergedAt.add(c.date());
            });
        }
        return new Result(seen.size(), METHOD_MERGE_COMMITS, mergedAt, null);
    }
}
