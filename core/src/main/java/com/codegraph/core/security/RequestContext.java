package com.codegraph.core.security;

import java.util.function.Supplier;

/**
 * Holds the {@link Principal} for the current request thread.
 *
 * <p>The REST server sets it in a before-handler and clears it afterwards; MCP over
 * stdio runs with {@link #setDefault(Principal) a default} of {@link Principal#LOCAL}.
 * When nothing is set the default applies, which is {@link Principal#ANONYMOUS} so a
 * forgotten code path fails closed.
 */
public final class RequestContext {

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();
    private static volatile Principal defaultPrincipal = Principal.ANONYMOUS;

    private RequestContext() {}

    public static Principal current() {
        Principal p = CURRENT.get();
        return p != null ? p : defaultPrincipal;
    }

    public static void set(Principal principal) { CURRENT.set(principal); }

    public static void clear() {
        CURRENT.remove();
        REF.remove();
    }

    /**
     * The branch or commit a request wants to see, instead of the indexed default branch.
     * {@code commit} wins when both are given.
     */
    public record Ref(String branch, String commit) {
        public boolean isSet() {
            return (branch != null && !branch.isBlank()) || (commit != null && !commit.isBlank());
        }

        /** Directory-safe label: the commit if given, else the branch. */
        public String label() {
            return commit != null && !commit.isBlank() ? commit.trim() : branch == null ? "" : branch.trim();
        }
    }

    private static final ThreadLocal<Ref> REF = new ThreadLocal<>();

    /** The ref set for this request, or null for the default (base) index. */
    public static Ref ref() {
        Ref r = REF.get();
        return r != null && r.isSet() ? r : null;
    }

    public static void setRef(Ref ref) {
        if (ref == null || !ref.isSet()) REF.remove(); else REF.set(ref);
    }

    /** Runs {@code body} with {@code ref} set, restoring the previous ref afterwards. */
    public static <T> T callWithRef(Ref ref, Supplier<T> body) {
        Ref previous = REF.get();
        setRef(ref);
        try {
            return body.get();
        } finally {
            if (previous != null) REF.set(previous); else REF.remove();
        }
    }

    /** Principal used when no request has set one (stdio mode, auth disabled). */
    public static void setDefault(Principal principal) {
        defaultPrincipal = principal != null ? principal : Principal.ANONYMOUS;
    }

    /** Runs {@code body} as {@code principal}, restoring the previous principal afterwards. */
    public static <T> T callAs(Principal principal, Supplier<T> body) {
        Principal previous = CURRENT.get();
        CURRENT.set(principal);
        try {
            return body.get();
        } finally {
            if (previous != null) CURRENT.set(previous); else CURRENT.remove();
        }
    }
}
