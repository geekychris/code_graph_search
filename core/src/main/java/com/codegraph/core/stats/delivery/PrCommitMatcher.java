package com.codegraph.core.stats.delivery;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises a pull request from a commit subject, for the merge-commit fallback used
 * when no GitHub token is configured: a merge commit ("Merge pull request #123 from
 * owner/branch") or a squash-merge commit whose subject ends "(#123)".
 */
public final class PrCommitMatcher {

    private PrCommitMatcher() {}

    private static final Pattern MERGE_PR = Pattern.compile("^Merge pull request #(\\d+) from .+$");
    private static final Pattern SQUASH_PR = Pattern.compile("^.*\\(#(\\d+)\\)$");

    public enum Kind { MERGE_COMMIT, SQUASH_MERGE }

    public record Match(Kind kind, int prNumber) {}

    public static Optional<Match> match(String subject) {
        if (subject == null) return Optional.empty();
        String s = subject.strip();
        Matcher merge = MERGE_PR.matcher(s);
        if (merge.matches()) return Optional.of(new Match(Kind.MERGE_COMMIT, Integer.parseInt(merge.group(1))));
        Matcher squash = SQUASH_PR.matcher(s);
        if (squash.matches()) return Optional.of(new Match(Kind.SQUASH_MERGE, Integer.parseInt(squash.group(1))));
        return Optional.empty();
    }
}
