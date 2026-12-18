package com.codegraph.core.service;

import com.codegraph.core.model.Repository;

import java.time.Duration;
import java.time.Instant;

/**
 * How current a repo's index is, so consumers can tell whether to trust it.
 *
 * <p>{@code state} is one of {@code never-indexed}, {@code error}, {@code indexing}
 * (a re-index is pending or running, so the index is stale) or {@code fresh}.
 *
 * <p>{@code lagSeconds} is how long the index has been behind a push we know about (seconds
 * since it was first seen), 0 when the index is current, and null when unknown (never
 * indexed). {@code remoteHead} is the newest commit announced for the repo, if known.
 * {@code commitIndexed} answers "is the commit I asked about in the index?" and is null
 * when no commit was asked about.
 */
public record IndexFreshness(String repoId, String state, boolean stale, String indexedCommit,
                             Instant lastIndexed, Long ageSeconds, String jobState,
                             String lastError, Instant lastErrorAt, Long lagSeconds,
                             String remoteHead, Boolean commitIndexed) {

    /** The original shape; the added fields are null. */
    public IndexFreshness(String repoId, String state, boolean stale, String indexedCommit,
                          Instant lastIndexed, Long ageSeconds, String jobState) {
        this(repoId, state, stale, indexedCommit, lastIndexed, ageSeconds, jobState, null, null, null, null, null);
    }

    /**
     * Freshness of {@code repo} using what the portfolio sync knows (job state, announced head,
     * how long the index has been behind); {@code portfolio} may be null.
     *
     * @param commit a commit to check is covered by the index, or null/blank
     */
    public static IndexFreshness forRepo(Repository repo, PortfolioControl portfolio, String commit, Instant now) {
        if (portfolio == null) {
            Boolean covered = commit == null || commit.isBlank() ? null
                    : repo.getIndexedCommit() != null && repo.getIndexedCommit().toLowerCase().startsWith(commit.trim().toLowerCase());
            return of(repo, "idle", now, null, null, covered);
        }
        Boolean covered = commit == null || commit.isBlank() ? null : portfolio.commitIndexed(repo.getId(), commit);
        return of(repo, portfolio.jobState(repo.getId()), now, portfolio.remoteHead(repo.getId()),
                portfolio.behindSince(repo.getId()).orElse(null), covered);
    }

    public static IndexFreshness of(Repository repo, String jobState, Instant now) {
        return of(repo, jobState, now, null, null, null);
    }

    /**
     * @param remoteHead   newest commit announced for the repo (push webhook), or null
     * @param behindSince  when the index was first seen to be behind, or null
     * @param commit       a commit the caller wants to know is indexed, or null
     * @param commitIndexed whether {@code commit} is covered by the index (ignored when {@code commit} is null)
     */
    public static IndexFreshness of(Repository repo, String jobState, Instant now, String remoteHead,
                                    Instant behindSince, Boolean commitIndexed) {
        String job = jobState == null ? "idle" : jobState;
        boolean busy = !job.equals("idle");
        Long age = repo.getLastIndexed() == null ? null
                : Math.max(0, Duration.between(repo.getLastIndexed(), now).getSeconds());
        String state;
        if (repo.getStatus() == Repository.IndexingStatus.ERROR) state = "error";
        else if (repo.getIndexedCommit() == null) state = "never-indexed";
        else if (busy) state = "indexing";
        else state = "fresh";
        Long lag;
        if (behindSince != null) lag = Math.max(0, Duration.between(behindSince, now).getSeconds());
        else lag = state.equals("fresh") ? Long.valueOf(0) : null;
        String error = repo.getStatus() == Repository.IndexingStatus.ERROR || repo.getLastError() != null
                ? repo.getLastError() : null;
        return new IndexFreshness(repo.getId(), state, !state.equals("fresh"), repo.getIndexedCommit(),
                repo.getLastIndexed(), age, job, error, error == null ? null : repo.getLastErrorAt(),
                lag, remoteHead, commitIndexed);
    }
}
