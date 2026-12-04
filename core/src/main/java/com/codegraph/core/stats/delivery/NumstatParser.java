package com.codegraph.core.stats.delivery;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses {@code git log --numstat} output produced with the pretty format
 * {@value #PRETTY_FORMAT}, where {@link #SEP} (SOH, a byte that never appears in a commit
 * subject) separates each commit's header fields.
 */
public final class NumstatParser {

    private NumstatParser() {}

    public static final char SEP = '';
    public static final String PRETTY_FORMAT = SEP + "%H" + SEP + "%ae" + SEP + "%aI" + SEP + "%s";

    /** One commit's metadata and the files it changed. */
    public record CommitChange(String hash, String authorEmail, Instant date, String subject, List<FileChange> files) {}

    /** One file's line delta in a commit. {@code binary} files have no usable counts (git reports {@code -\t-}). */
    public record FileChange(String path, long additions, long deletions, boolean binary) {}

    public static List<CommitChange> parse(String text) {
        List<CommitChange> out = new ArrayList<>();
        String hash = null, email = null, subject = null;
        Instant date = null;
        List<FileChange> files = new ArrayList<>();

        for (String line : text.split("\n", -1)) {
            if (line.isEmpty()) continue;
            if (line.charAt(0) == SEP) {
                if (hash != null) out.add(new CommitChange(hash, email, date, subject, List.copyOf(files)));
                String[] parts = line.substring(1).split(String.valueOf(SEP), 4);
                hash = parts[0];
                email = parts.length > 1 ? parts[1] : "";
                date = parts.length > 2 ? parseInstant(parts[2]) : null;
                subject = parts.length > 3 ? parts[3] : "";
                files = new ArrayList<>();
            } else {
                FileChange fc = parseNumstatLine(line);
                if (fc != null) files.add(fc);
            }
        }
        if (hash != null) out.add(new CommitChange(hash, email, date, subject, List.copyOf(files)));
        return out;
    }

    public static FileChange parseNumstatLine(String line) {
        String[] parts = line.split("\t", 3);
        if (parts.length < 3) return null;
        boolean binary = "-".equals(parts[0]) && "-".equals(parts[1]);
        long additions = binary ? 0 : parseLongOr0(parts[0]);
        long deletions = binary ? 0 : parseLongOr0(parts[1]);
        return new FileChange(resolvePath(parts[2]), additions, deletions, binary);
    }

    /**
     * Resolves a numstat path to its post-change name: {@code old.txt => new.txt} becomes
     * {@code new.txt}; a partial rename {@code src/{old => new}/File.java} becomes
     * {@code src/new/File.java}.
     */
    public static String resolvePath(String raw) {
        String path = unquote(raw);
        int brace = path.indexOf('{');
        if (brace >= 0) {
            int close = path.indexOf('}', brace);
            if (close > brace) {
                String prefix = path.substring(0, brace);
                String suffix = path.substring(close + 1);
                String inner = path.substring(brace + 1, close);
                return prefix + lastArrowPart(inner) + suffix;
            }
        }
        if (path.contains(" => ")) return lastArrowPart(path);
        return path;
    }

    private static String lastArrowPart(String s) {
        String[] parts = s.split(" => ", 2);
        return parts[parts.length - 1].trim();
    }

    private static String unquote(String raw) {
        if (raw.length() >= 2 && raw.charAt(0) == '"' && raw.charAt(raw.length() - 1) == '"') {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    private static long parseLongOr0(String s) {
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }

    private static Instant parseInstant(String s) {
        try { return Instant.parse(s); }
        catch (DateTimeParseException e) {
            try { return java.time.OffsetDateTime.parse(s).toInstant(); }
            catch (Exception e2) { return null; }
        }
    }
}
