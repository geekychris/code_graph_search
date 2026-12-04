package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.stats.delivery.Bucket;
import com.codegraph.core.stats.delivery.DeliveryQuery;
import com.codegraph.core.stats.delivery.DeliveryRepoStats;
import com.codegraph.core.stats.delivery.DeliveryRollup;
import com.codegraph.indexer.IndexerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds a fixture git repo with a source commit, a lockfile-only commit, a real merge
 * commit and a squash-merge-style commit across two ISO weeks, then checks lines changed,
 * PR counting (no GitHub token: the merge-commit fallback), bucketing and cache invalidation.
 */
class DeliveryStatsServiceTest {

    @TempDir Path tmp;

    private IndexerService indexer;
    private DeliveryStatsServiceImpl delivery;
    private Path repoDir;

    private static final Instant FROM = Instant.parse("2026-01-05T00:00:00Z"); // Monday, week 1
    private static final Instant TO = Instant.parse("2026-01-19T00:00:00Z");   // Monday, week 3 (2 full weeks later)

    @BeforeEach
    void setUp() throws Exception {
        AppConfig.IndexerConfig ic = new AppConfig.IndexerConfig();
        ic.setDataDir(tmp.resolve("data").toString());
        indexer = new IndexerService(ic);

        repoDir = tmp.resolve("repo");
        Files.createDirectories(repoDir);
        git(repoDir, "init", "-q", "-b", "main");
        git(repoDir, "config", "user.email", "dev@example.com");
        git(repoDir, "config", "user.name", "Dev");

        write(repoDir, "src/Foo.java", "line1\nline2\nline3\nline4\nline5\n"); // 5 lines
        git(repoDir, "add", "-A");
        commitAt(repoDir, "Initial source", "2026-01-05T10:00:00Z");

        write(repoDir, "go.sum", "a\nb\nc\n"); // 3 lines, lockfile: filtered out
        git(repoDir, "add", "-A");
        commitAt(repoDir, "Add lockfile", "2026-01-07T10:00:00Z");

        git(repoDir, "checkout", "-q", "-b", "feature-1");
        write(repoDir, "src/Bar.java", "a\nb\nc\nd\n"); // 4 lines
        git(repoDir, "add", "-A");
        commitAt(repoDir, "Add feature work", "2026-01-12T09:00:00Z");

        git(repoDir, "checkout", "-q", "main");
        mergeAt(repoDir, "Merge pull request #1 from owner/feature-1", "feature-1", "2026-01-12T10:00:00Z");

        write(repoDir, "src/Baz.java", "a\nb\n"); // 2 lines
        git(repoDir, "add", "-A");
        commitAt(repoDir, "Add more work (#2)", "2026-01-14T10:00:00Z");

        Repository repo = new Repository();
        repo.setId("demo");
        repo.setName("demo");
        repo.setRootPath(repoDir.toString());
        repo.setSource("local");
        indexer.saveRepository(repo);

        AppConfig.DeliveryConfig config = new AppConfig.DeliveryConfig();
        config.setBaselinePrsPerWeek(1.0);
        config.setBaselinePrsSource("test");
        config.setBaselineLinesPerWeek(5.5);
        config.setBaselineLinesSource("test");
        delivery = new DeliveryStatsServiceImpl(indexer, new GitMirror(tmp.resolve("mirrors"), null, 30), null, config);
    }

    @AfterEach
    void tearDown() {
        indexer.close();
    }

    @Test
    void countsLinesPrsBucketsAndEngineerComparisonsFromTheFixtureRepo() {
        DeliveryQuery query = new DeliveryQuery("demo", FROM, TO, Bucket.WEEK);
        DeliveryRollup rollup = delivery.rollup(query, id -> true);

        assertThat(rollup.reposSkipped()).isEmpty();
        assertThat(rollup.byRepo()).hasSize(1);
        DeliveryRepoStats s = rollup.byRepo().get(0);
        assertThat(s.repoId()).isEqualTo("demo");

        // no GITHUB_TOKEN-bearing client: falls back to merge-commit/squash-commit subjects
        assertThat(s.prCountingMethod()).isEqualTo("merge-commits");
        assertThat(s.prsMerged()).isEqualTo(2); // "Merge pull request #1 ..." and "... (#2)"
        // the merge-commit fallback has no per-PR GitHub line counts, unlike the github-api method
        assertThat(s.githubReportedLines()).isNull();
        assertThat(rollup.githubReportedLines()).isNull();

        // raw includes the lockfile change (3 lines); filtered excludes it
        assertThat(s.lines().raw().additions()).isEqualTo(5 + 3 + 4 + 2);
        assertThat(s.lines().raw().deletions()).isZero();
        assertThat(s.lines().filtered().additions()).isEqualTo(5 + 4 + 2);

        // commits/authors come from --no-merges: the merge commit itself isn't one of the 4
        assertThat(s.commits()).isEqualTo(4);
        assertThat(s.activeAuthorEmails()).containsExactly("dev@example.com");

        // two ISO week buckets, summing back to the repo totals
        assertThat(s.buckets()).hasSize(2);
        var week1 = s.buckets().get(0);
        var week2 = s.buckets().get(1);
        assertThat(week1.lines().raw().additions()).isEqualTo(5 + 3);
        assertThat(week1.commits()).isEqualTo(2);
        assertThat(week1.prsMerged()).isZero();
        assertThat(week2.lines().raw().additions()).isEqualTo(4 + 2);
        assertThat(week2.commits()).isEqualTo(2);
        assertThat(week2.prsMerged()).isEqualTo(2); // the merge commit and the squash commit both land in week 2

        assertThat(week1.lines().raw().additions() + week2.lines().raw().additions())
                .isEqualTo(s.lines().raw().additions());
        assertThat(week1.commits() + week2.commits()).isEqualTo(s.commits());
        assertThat(week1.prsMerged() + week2.prsMerged()).isEqualTo(s.prsMerged());

        // totals equal the one repo's numbers
        assertThat(rollup.lines()).isEqualTo(s.lines());
        assertThat(rollup.prsMerged()).isEqualTo(2);
        assertThat(rollup.commits()).isEqualTo(4);

        // exactly 2.0 weeks in the period; baselines chosen so the arithmetic comes out even
        assertThat(rollup.byPrs().periodWeeks()).isEqualTo(2.0);
        assertThat(rollup.byPrs().baselineForPeriod()).isEqualTo(2.0);   // 1.0/week * 2 weeks
        assertThat(rollup.byPrs().equivalentEngineers()).isEqualTo(1.0); // 2 PRs / 2.0
        assertThat(rollup.byLines().baselineForPeriod()).isEqualTo(11.0); // 5.5/week * 2 weeks
        assertThat(rollup.byLines().equivalentEngineers()).isEqualTo(1.0); // 11 filtered lines / 11.0
    }

    @Test
    void onRepoIndexedInvalidatesTheCacheAfterANewCommit() throws Exception {
        DeliveryQuery query = new DeliveryQuery("demo", FROM, TO, Bucket.WEEK);
        DeliveryRepoStats before = delivery.rollup(query, id -> true).byRepo().get(0);
        assertThat(before.commits()).isEqualTo(4);

        write(repoDir, "src/Qux.java", "z\n"); // 1 more line
        git(repoDir, "add", "-A");
        commitAt(repoDir, "Add sixth file", "2026-01-15T10:00:00Z");

        // without invalidation, the cached (stale) result is returned
        DeliveryRepoStats stillCached = delivery.rollup(query, id -> true).byRepo().get(0);
        assertThat(stillCached.commits()).isEqualTo(4);

        delivery.onRepoIndexed("demo");

        DeliveryRepoStats after = delivery.rollup(query, id -> true).byRepo().get(0);
        assertThat(after.commits()).isEqualTo(5);
        assertThat(after.lines().raw().additions()).isEqualTo(before.lines().raw().additions() + 1);
    }

    // ---- fixture helpers ----

    private static void write(Path dir, String rel, String content) throws IOException {
        Path p = dir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private static void commitAt(Path dir, String message, String iso) throws Exception {
        run(dir, Map.of("GIT_AUTHOR_DATE", iso, "GIT_COMMITTER_DATE", iso), "commit", "-q", "-m", message);
    }

    private static void mergeAt(Path dir, String message, String branch, String iso) throws Exception {
        run(dir, Map.of("GIT_AUTHOR_DATE", iso, "GIT_COMMITTER_DATE", iso), "merge", "--no-ff", "-q", "-m", message, branch);
    }

    private static void git(Path dir, String... args) throws Exception {
        run(dir, Map.of(), args);
    }

    private static void run(Path dir, Map<String, String> env, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().putAll(env);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IllegalStateException("git " + String.join(" ", args) + ": " + out);
    }
}
