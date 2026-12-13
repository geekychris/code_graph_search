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

    /** Job state of a repo: "idle", "debouncing", "queued" or "running". */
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

    /** Last sync report and queued/running jobs. */
    Map<String, Object> status();

    /** True if the body carries a valid GitHub webhook signature. */
    boolean verifySignature(byte[] body, String signatureHeader);

    /** Acts on a verified webhook and returns a short description of what it did. */
    String handleWebhook(String event, byte[] body);
}
