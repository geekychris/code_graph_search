package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.stats.delivery.Bucket;
import com.codegraph.core.stats.delivery.Bucketer;
import com.codegraph.core.stats.delivery.DeliveryBucket;
import com.codegraph.core.stats.delivery.GeneratedFileFilter;
import com.codegraph.core.stats.delivery.LineChangeSummary;
import com.codegraph.core.stats.delivery.LineCounts;
import com.codegraph.core.stats.delivery.NumstatParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Turns a {@code git log --numstat} pull into delivery stats: lines changed (raw and
 * filtered), commits, active authors, and a timeline bucketed per {@link Bucket}.
 *
 * <p>The generated-file header sniff ({@link GeneratedFileFilter#isGeneratedByHeader})
 * reads each changed file's current content on disk, not the historical blob at the
 * commit it changed in: good enough to catch generated files that slipped past the
 * by-name rules, without a {@code git cat-file} round trip per changed file per commit.
 */
public final class DeliveryGitScanner {

    private DeliveryGitScanner() {}

    /** One repo's scanned lines/commits/authors over a period, bucketed for a timeline. */
    public record LinesResult(
            LineChangeSummary lines, long commits, List<String> activeAuthorEmails,
            List<Bucketer.Range> ranges, List<DeliveryBucket> buckets) {}

    public static LinesResult scan(GitMirror git, Path dir, String ref, Instant from, Instant to, Bucket bucket)
            throws IOException {
        String raw = git.numstatLog(dir, ref, from, to);
        List<NumstatParser.CommitChange> commits = NumstatParser.parse(raw).stream()
                .filter(c -> c.date() != null && !c.date().isBefore(from) && c.date().isBefore(to))
                .toList();

        List<Bucketer.Range> ranges = Bucketer.ranges(from, to, bucket);
        LineCounts[] bucketRaw = new LineCounts[ranges.size()];
        LineCounts[] bucketFiltered = new LineCounts[ranges.size()];
        long[] bucketCommits = new long[ranges.size()];
        java.util.Arrays.fill(bucketRaw, LineCounts.ZERO);
        java.util.Arrays.fill(bucketFiltered, LineCounts.ZERO);

        LineCounts totalRaw = LineCounts.ZERO;
        LineCounts totalFiltered = LineCounts.ZERO;
        TreeSet<String> authors = new TreeSet<>();

        for (NumstatParser.CommitChange c : commits) {
            if (c.authorEmail() != null && !c.authorEmail().isBlank()) authors.add(c.authorEmail());

            long addR = 0, delR = 0, addF = 0, delF = 0;
            for (NumstatParser.FileChange f : c.files()) {
                addR += f.additions();
                delR += f.deletions();
                if (!isGenerated(dir, f.path())) {
                    addF += f.additions();
                    delF += f.deletions();
                }
            }
            LineCounts commitRaw = new LineCounts(addR, delR);
            LineCounts commitFiltered = new LineCounts(addF, delF);
            totalRaw = totalRaw.add(commitRaw);
            totalFiltered = totalFiltered.add(commitFiltered);

            int idx = Bucketer.indexOf(ranges, c.date());
            if (idx >= 0) {
                bucketRaw[idx] = bucketRaw[idx].add(commitRaw);
                bucketFiltered[idx] = bucketFiltered[idx].add(commitFiltered);
                bucketCommits[idx]++;
            }
        }

        List<DeliveryBucket> buckets = new ArrayList<>();
        for (int i = 0; i < ranges.size(); i++) {
            buckets.add(new DeliveryBucket(ranges.get(i).start(), ranges.get(i).end(),
                    new LineChangeSummary(bucketRaw[i], bucketFiltered[i]), 0, bucketCommits[i]));
        }

        return new LinesResult(new LineChangeSummary(totalRaw, totalFiltered), commits.size(),
                List.copyOf(authors), ranges, buckets);
    }

    private static boolean isGenerated(Path dir, String path) {
        if (GeneratedFileFilter.isGeneratedByName(path)) return true;
        try {
            Path p = dir.resolve(path);
            if (!Files.isRegularFile(p)) return false;
            byte[] head = new byte[512];
            int n;
            try (InputStream in = Files.newInputStream(p)) {
                n = in.read(head);
            }
            if (n <= 0) return false;
            return GeneratedFileFilter.isGeneratedByHeader(new String(head, 0, n, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }
}
