package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitHubClient;
import com.codegraph.core.stats.delivery.NumstatParser;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PrCounterTest {

    @Test
    void viaGithubApiSumsEachPrsOwnAdditionsAndDeletions() {
        List<GitHubClient.PullRequestSummary> prs = List.of(
                new GitHubClient.PullRequestSummary(1, Instant.parse("2026-01-02T00:00:00Z"), 10, 3),
                new GitHubClient.PullRequestSummary(2, Instant.parse("2026-01-05T00:00:00Z"), 7, 4));

        PrCounter.Result result = PrCounter.viaGithubApi(prs);

        assertThat(result.count()).isEqualTo(2);
        assertThat(result.method()).isEqualTo(PrCounter.METHOD_GITHUB_API);
        assertThat(result.githubLines().additions()).isEqualTo(17);
        assertThat(result.githubLines().deletions()).isEqualTo(7);
    }

    private static final char SEP = NumstatParser.SEP;

    @Test
    void viaMergeCommitsLeavesGithubLinesNull() {
        String log = SEP + "deadbeef" + SEP + "dev@example.com" + SEP + "2026-01-02T00:00:00Z" + SEP
                + "Merge pull request #9 from acme/feature\n\n";
        PrCounter.Result result = PrCounter.viaMergeCommits(NumstatParser.parse(log));

        assertThat(result.count()).isEqualTo(1);
        assertThat(result.method()).isEqualTo(PrCounter.METHOD_MERGE_COMMITS);
        assertThat(result.githubLines()).isNull();
    }
}
