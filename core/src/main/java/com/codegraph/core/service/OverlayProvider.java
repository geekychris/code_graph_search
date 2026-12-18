package com.codegraph.core.service;

import com.codegraph.core.security.RequestContext;

import java.util.Set;

/**
 * Resolves a branch or commit of a repository to an overlay: the files that differ from the
 * base index, indexed separately under the pseudo-repo {@code overlayRepoId}. Implemented in
 * the app module, which owns git.
 */
public interface OverlayProvider {

    /**
     * @param baseRepoId the repo being queried
     * @param ref        the branch or commit requested
     * @throws OverlayException when the ref cannot be resolved or the repo does not support overlays
     */
    Overlay resolve(String baseRepoId, RequestContext.Ref ref);

    /**
     * @param changed files added or modified on the ref (their current versions are in {@code overlayRepoId})
     * @param deleted files that exist in the base index but not on the ref
     */
    record Overlay(String baseRepoId, String overlayRepoId, String commit, Set<String> changed, Set<String> deleted) {
        public boolean hides(String filePath) { return changed.contains(filePath) || deleted.contains(filePath); }
        public boolean isEmpty() { return changed.isEmpty() && deleted.isEmpty(); }
    }

    /** The branch or commit cannot be queried; surfaced as 404 over REST. */
    class OverlayException extends RuntimeException {
        public OverlayException(String message) { super(message); }
    }
}
