package com.codegraph.core.security;

import java.util.Set;

/**
 * The caller a request runs as.
 *
 * @param name          token name or "anonymous", for logs and audit
 * @param seesPrivate   true if the caller may see private repositories
 * @param admin         true if the caller may add, remove, reindex or sync repositories
 * @param readOnly      true if the caller may never change anything (no mutating MCP tools or REST writes);
 *                      a read-only caller is never {@code admin}
 * @param allowedRepos  when non-null, the only repositories the caller may see, whatever its
 *                      public/private scope. It narrows visibility and never widens it.
 */
public record Principal(String name, boolean seesPrivate, boolean admin, boolean readOnly,
                        Set<String> allowedRepos) {

    public Principal {
        if (readOnly) admin = false;
        allowedRepos = allowedRepos == null ? null : Set.copyOf(allowedRepos);
    }

    /** A caller with no repository allow-list and write access decided by {@code admin}. */
    public Principal(String name, boolean seesPrivate, boolean admin) {
        this(name, seesPrivate, admin, false, null);
    }

    /** A trusted local process (MCP over stdio, auth disabled on a laptop). Sees everything. */
    public static final Principal LOCAL = new Principal("local", true, true);

    /** An unauthenticated caller. Sees public repositories only. */
    public static final Principal ANONYMOUS = new Principal("anonymous", false, false);

    /** True if the repository allow-list (when there is one) includes {@code baseRepoId}. */
    public boolean allowsRepo(String baseRepoId) {
        return allowedRepos == null || (baseRepoId != null && allowedRepos.contains(baseRepoId));
    }
}
