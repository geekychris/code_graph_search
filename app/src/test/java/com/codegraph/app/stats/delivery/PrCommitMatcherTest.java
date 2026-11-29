package com.codegraph.app.stats.delivery;

import com.codegraph.core.stats.delivery.*;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PrCommitMatcherTest {

    @Test
    void matchesMergeCommitSubject() {
        var match = PrCommitMatcher.match("Merge pull request #123 from owner/branch");
        assertThat(match).isPresent();
        assertThat(match.get().kind()).isEqualTo(PrCommitMatcher.Kind.MERGE_COMMIT);
        assertThat(match.get().prNumber()).isEqualTo(123);
    }

    @Test
    void matchesSquashMergeSubject() {
        var match = PrCommitMatcher.match("Add feature X (#456)");
        assertThat(match).isPresent();
        assertThat(match.get().kind()).isEqualTo(PrCommitMatcher.Kind.SQUASH_MERGE);
        assertThat(match.get().prNumber()).isEqualTo(456);
    }

    @Test
    void unrelatedSubjectMatchesNeither() {
        assertThat(PrCommitMatcher.match("Fix a typo in the README")).isEmpty();
        assertThat(PrCommitMatcher.match(null)).isEmpty();
    }
}
