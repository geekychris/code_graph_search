package com.codegraph.core.service;

import com.codegraph.core.model.Repository;

import java.time.Duration;
import java.time.Instant;

/**
 * How current a repo's index is, so consumers can tell whether to trust it.
 *
 * <p>{@code state} is one of {@code never-indexed}, {@code error}, {@code indexing}
 * (a re-index is pending or running, so the index is stale) or {@code fresh}.
 */
public record IndexFreshness(String repoId, String state, boolean stale, String indexedCommit,
                             Instant lastIndexed, Long ageSeconds, String jobState) {

    public static IndexFreshness of(Repository repo, String jobState, Instant now) {
        String job = jobState == null ? "idle" : jobState;
        boolean busy = !job.equals("idle");
        Long age = repo.getLastIndexed() == null ? null
                : Math.max(0, Duration.between(repo.getLastIndexed(), now).getSeconds());
        String state;
        if (repo.getIndexedCommit() == null) state = "never-indexed";
        else if (repo.getStatus() == Repository.IndexingStatus.ERROR) state = "error";
        else if (busy) state = "indexing";
        else state = "fresh";
        return new IndexFreshness(repo.getId(), state, !state.equals("fresh"), repo.getIndexedCommit(),
                repo.getLastIndexed(), age, job);
    }
}
