package com.codegraph.tests;

import com.codegraph.core.model.Repository;
import com.codegraph.core.service.IndexFreshness;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class IndexFreshnessTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private static Repository repo(String commit, Repository.IndexingStatus status) {
        Repository r = new Repository();
        r.setId("r");
        r.setIndexedCommit(commit);
        r.setStatus(status);
        r.setLastIndexed(NOW.minusSeconds(90));
        return r;
    }

    @Test
    void neverIndexedWithoutCommit() {
        IndexFreshness f = IndexFreshness.of(repo(null, Repository.IndexingStatus.PENDING), "idle", NOW);
        assertThat(f.state()).isEqualTo("never-indexed");
        assertThat(f.stale()).isTrue();
    }

    @Test
    void errorState() {
        IndexFreshness f = IndexFreshness.of(repo("abc", Repository.IndexingStatus.ERROR), "idle", NOW);
        assertThat(f.state()).isEqualTo("error");
        assertThat(f.stale()).isTrue();
    }

    @Test
    void busyJobMakesItStale() {
        for (String job : new String[]{"running", "debouncing"}) {
            IndexFreshness f = IndexFreshness.of(repo("abc", Repository.IndexingStatus.READY), job, NOW);
            assertThat(f.state()).isEqualTo("indexing");
            assertThat(f.stale()).isTrue();
        }
    }

    @Test
    void idleReadyIsFreshWithAge() {
        IndexFreshness f = IndexFreshness.of(repo("abc", Repository.IndexingStatus.READY), "idle", NOW);
        assertThat(f.state()).isEqualTo("fresh");
        assertThat(f.stale()).isFalse();
        assertThat(f.ageSeconds()).isEqualTo(90);
        assertThat(f.indexedCommit()).isEqualTo("abc");
    }

    @Test
    void oldSevenArgConstructorStillWorks() {
        IndexFreshness f = new IndexFreshness("r", "fresh", false, "abc", NOW, 5L, "idle");
        assertThat(f.lastError()).isNull();
        assertThat(f.lagSeconds()).isNull();
        assertThat(f.remoteHead()).isNull();
        assertThat(f.commitIndexed()).isNull();
    }

    @Test
    void freshIndexHasZeroLagAndNeverIndexedHasUnknownLag() {
        assertThat(IndexFreshness.of(repo("abc", Repository.IndexingStatus.READY), "idle", NOW).lagSeconds()).isZero();
        assertThat(IndexFreshness.of(repo(null, Repository.IndexingStatus.PENDING), "idle", NOW).lagSeconds()).isNull();
    }

    @Test
    void lagIsTimeSinceTheIndexFellBehind() {
        IndexFreshness f = IndexFreshness.of(repo("abc", Repository.IndexingStatus.READY), "running", NOW,
                "def", NOW.minusSeconds(42), false);
        assertThat(f.state()).isEqualTo("indexing");
        assertThat(f.lagSeconds()).isEqualTo(42);
        assertThat(f.remoteHead()).isEqualTo("def");
        assertThat(f.commitIndexed()).isFalse();
    }

    @Test
    void errorStateExposesLastError() {
        Repository r = repo("abc", Repository.IndexingStatus.ERROR);
        r.setLastError("git fetch failed");
        r.setLastErrorAt(NOW.minusSeconds(3));
        IndexFreshness f = IndexFreshness.of(r, "idle", NOW);
        assertThat(f.state()).isEqualTo("error");
        assertThat(f.lastError()).isEqualTo("git fetch failed");
        assertThat(f.lastErrorAt()).isEqualTo(NOW.minusSeconds(3));
    }

    @Test
    void healthyRepoHasNoLastError() {
        assertThat(IndexFreshness.of(repo("abc", Repository.IndexingStatus.READY), "idle", NOW).lastError()).isNull();
    }
}
