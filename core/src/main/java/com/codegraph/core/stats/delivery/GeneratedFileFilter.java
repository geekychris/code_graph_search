package com.codegraph.core.stats.delivery;

import java.util.List;
import java.util.Set;

/**
 * Decides whether a changed file is generated or vendored, so delivery stats can report
 * "filtered" lines-changed alongside the raw git numbers. Mirrors cloud-stack's
 * {@code internal/analytics.IsGeneratedFile} (see docs/DELIVERY.md, "Delivery metrics") so the
 * two systems agree on the same repository.
 */
public final class GeneratedFileFilter {

    private GeneratedFileFilter() {}

    private static final Set<String> LOCKFILE_NAMES = Set.of(
            "go.sum", "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "Cargo.lock", "poetry.lock", "Gemfile.lock");

    /** Case-sensitive substrings that mark a line as a generated-file header. */
    private static final List<String> HEADER_MARKERS = List.of(
            "DO NOT EDIT", "@generated", "Code generated", "AUTO-GENERATED", "@automatically generated");

    /** True for lockfiles, Xcode project files, vendored/node_modules paths and minified bundles. */
    public static boolean isGeneratedByName(String path) {
        if (path == null || path.isBlank()) return false;
        String name = fileName(path);
        if (LOCKFILE_NAMES.contains(name)) return true;
        if (name.endsWith(".pbxproj")) return true;
        if (path.contains("vendor/") || path.startsWith("vendor/")) return true;
        if (path.contains("node_modules/") || path.startsWith("node_modules/")) return true;
        return isMinified(name);
    }

    private static boolean isMinified(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.matches(".*[.-]min\\.[a-z0-9]+$");
    }

    /** True when {@code header} (the file's first few lines) carries a generated-file marker. */
    public static boolean isGeneratedByHeader(String header) {
        if (header == null) return false;
        for (String marker : HEADER_MARKERS) {
            if (header.contains(marker)) return true;
        }
        return false;
    }

    /** {@code header} may be null when the content isn't available (deleted file, binary). */
    public static boolean isGenerated(String path, String header) {
        return isGeneratedByName(path) || isGeneratedByHeader(header);
    }

    private static String fileName(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }
}
