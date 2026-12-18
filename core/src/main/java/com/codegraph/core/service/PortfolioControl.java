package com.codegraph.core.service;

import java.util.Map;

/**
 * Operations on the GitHub portfolio sync, for the REST and MCP layers.
 * Implemented in the app module, which owns git and GitHub access.
 */
public interface PortfolioControl {

    /** Lists the owners' repos, updates the registry and queues index jobs. Returns a report. */
    Object syncNow();

    /** Queues a fetch and re-index of one tracked repo. False if the repo is unknown. */
    boolean enqueue(String repoId);

    /** Like {@link #enqueue(String)}; with {@code full}, re-parses every file even at the same commit. */
    default boolean enqueue(String repoId, boolean full) {
        return enqueue(repoId);
    }

    /** Job state of a repo: "idle", "debouncing" or "running". */
    default String jobState(String repoId) {
        return "idle";
    }

    /**
     * Like {@link #enqueue(String)}, but coalesces a burst of requests into one incremental
     * index run after a quiet period. Returns false if the repo is unknown.
     */
    default boolean enqueueDebounced(String repoId) {
        return enqueue(repoId);
    }

    /** When the repo was first seen to be behind a push that is not indexed yet; empty if up to date or unknown. */
    default java.util.Optional<java.time.Instant> behindSince(String repoId) {
        return java.util.Optional.empty();
    }

    /** Newest commit announced for the repo by a push webhook and not yet indexed, or null. */
    default String remoteHead(String repoId) {
        return null;
    }

    /** True if {@code commit} (a full or abbreviated sha) is the indexed commit or one of its ancestors. */
    default boolean commitIndexed(String repoId, String commit) {
        return false;
    }

    /** Last sync report and queued/running jobs. */
    Map<String, Object> status();

    /** True if the body carries a valid GitHub webhook signature. */
    boolean verifySignature(byte[] body, String signatureHeader);

    /** Acts on a verified webhook and returns a short description of what it did. */
    String handleWebhook(String event, byte[] body);
}
