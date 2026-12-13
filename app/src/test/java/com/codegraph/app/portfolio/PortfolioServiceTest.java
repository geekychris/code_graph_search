package com.codegraph.app.portfolio;

import com.codegraph.core.config.AppConfig;
import com.codegraph.core.model.CodeElement;
import com.codegraph.core.model.Repository;
import com.codegraph.core.model.SearchQuery;
import com.codegraph.core.model.Visibility;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;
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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Syncs a "GitHub" listing that points at local git repositories, so the whole
 * list → clone → index → push → incremental re-index loop runs without a network.
 */
class PortfolioServiceTest {

    @TempDir Path tmp;

    private IndexerService indexer;
    private PortfolioService portfolio;
    private Path origin;
    private final List<RepoLister.RemoteRepo> listing = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        AppConfig.IndexerConfig ic = new AppConfig.IndexerConfig();
        ic.setDataDir(tmp.resolve("data").toString());
        ic.setIndexingThreads(2);
        indexer = new IndexerService(ic);

        origin = tmp.resolve("origin/widgets");
        Files.createDirectories(origin.resolve("src"));
        git(origin, "init", "-q", "-b", "main");
        git(origin, "config", "user.email", "test@example.com");
        git(origin, "config", "user.name", "Test");
        write("src/Alpha.java", "package w; public class Alpha { public void run() {} }");
        write("src/Gamma.java", "package w; public class Gamma { public void keep() {} }");
        commit("first");

        AppConfig.PortfolioConfig pc = new AppConfig.PortfolioConfig();
        pc.setEnabled(true);
        pc.setOwners(List.of("someone"));
        pc.setConcurrency(1);
        GitMirror mirror = new GitMirror(tmp.resolve("mirrors"), null, 60);
        portfolio = new PortfolioService(pc, indexer, ParserRegistry.withDefaults(), owner -> listing, mirror);

        listing.add(remote("widgets", false, false, Instant.parse("2026-11-01T00:00:00Z")));
        listing.add(remote("forked-thing", true, true, Instant.parse("2026-11-01T00:00:00Z")));
    }

    @AfterEach
    void tearDown() {
        portfolio.stop();
        indexer.close();
    }

    @Test
    void syncIndexesNewReposAndSkipsForks() throws Exception {
        PortfolioService.SyncReport report = portfolio.syncAll();

        assertThat(report.listed()).isEqualTo(2);
        assertThat(report.tracked()).isEqualTo(1);
        assertThat(report.skipped()).isEqualTo(1);
        awaitIdle();

        Repository repo = indexer.getRepository("widgets").orElseThrow();
        assertThat(repo.getVisibility()).isEqualTo(Visibility.PUBLIC);
        assertThat(repo.getSource()).isEqualTo("github");
        assertThat(repo.getIndexedCommit()).isEqualTo(head());
        assertThat(repo.getStatus()).isEqualTo(Repository.IndexingStatus.READY);
        assertThat(names("widgets")).contains("Alpha", "Gamma");
        assertThat(indexer.getRepository("forked-thing")).isEmpty();
    }

    @Test
    void explicitOrParserChangeReindexReparsesAtTheSameCommit() throws Exception {
        portfolio.syncAll();
        awaitIdle();
        // Simulate parsed state going missing (as with a newly added parser)
        indexer.deleteElementsForFile("widgets", "src/Alpha.java");
        assertThat(names("widgets")).doesNotContain("Alpha");

        // A plain sync at the same commit leaves it alone
        portfolio.enqueue("widgets");
        awaitIdle();
        assertThat(names("widgets")).doesNotContain("Alpha");

        // An explicit re-index re-parses every file
        portfolio.enqueue("widgets", true);
        awaitIdle();
        assertThat(names("widgets")).contains("Alpha", "Gamma");

        // A changed parser set makes the next job a full one, and the sync schedules it
        indexer.deleteElementsForFile("widgets", "src/Alpha.java");
        indexer.saveRepoFact("widgets", PortfolioService.PARSERS_FACT, head(), "0:older-parsers");
        PortfolioService.SyncReport report = portfolio.syncAll();
        assertThat(report.queued()).isEqualTo(1);
        awaitIdle();
        assertThat(names("widgets")).contains("Alpha");
        assertThat(indexer.listRepoFacts(PortfolioService.PARSERS_FACT)).containsEntry("widgets", portfolio.parsersSignature());
    }

    @Test
    void pushReindexesOnlyChangedFiles() throws Exception {
        portfolio.syncAll();
        awaitIdle();
        String gammaId = idOf("widgets", "Gamma");
        String firstCommit = head();

        // Delete Alpha, add Beta, leave Gamma alone
        Files.delete(origin.resolve("src/Alpha.java"));
        write("src/Beta.java", "package w; public class Beta { public void go() {} }");
        commit("second");

        // Nothing re-indexes until GitHub reports a newer push
        PortfolioService.SyncReport unchanged = portfolio.syncAll();
        assertThat(unchanged.queued()).isZero();

        listing.set(0, remote("widgets", false, false, Instant.parse("2026-11-02T00:00:00Z")));
        PortfolioService.SyncReport pushed = portfolio.syncAll();
        assertThat(pushed.queued()).isEqualTo(1);
        awaitIdle();

        Repository repo = indexer.getRepository("widgets").orElseThrow();
        assertThat(repo.getIndexedCommit()).isEqualTo(head()).isNotEqualTo(firstCommit);
        assertThat(names("widgets")).contains("Beta", "Gamma").doesNotContain("Alpha");
        // Gamma was not touched, so it keeps its id
        assertThat(idOf("widgets", "Gamma")).isEqualTo(gammaId);
        assertThat(indexer.listFilePaths("widgets")).doesNotContain("src/Alpha.java");
    }

    @Test
    void editingACalleeKeepsCallsIntoItFromUntouchedFiles() throws Exception {
        write("src/Util.java", "package w; public class Util { public static int helper() { return 1; } }");
        write("src/Caller.java", "package w; public class Caller { public int use() { return Util.helper(); } }");
        commit("caller");
        portfolio.syncAll();
        awaitIdle();
        String helperId = idOf("widgets", "helper");
        assertThat(indexer.getCallers(helperId)).extracting(CodeElement::getName).contains("use");

        // Change only Util.java; Caller.java is not re-parsed
        write("src/Util.java", "package w; public class Util { public static int helper() { return 2; } public void more() {} }");
        commit("edit util");
        listing.set(0, remote("widgets", false, false, Instant.parse("2026-11-03T00:00:00Z")));
        portfolio.syncAll();
        awaitIdle();

        assertThat(idOf("widgets", "helper")).isEqualTo(helperId);
        assertThat(indexer.getCallers(helperId)).extracting(CodeElement::getName).contains("use");
    }

    @Test
    void visibilityFollowsGitHub() throws Exception {
        portfolio.syncAll();
        awaitIdle();
        listing.set(0, new RepoLister.RemoteRepo("widgets", "someone/widgets", true, false, false,
                origin.toUri().toString(), "https://example.invalid/widgets", "main",
                Instant.parse("2026-11-01T00:00:00Z"), null, 1));
        portfolio.syncAll();
        assertThat(indexer.getRepository("widgets").orElseThrow().getVisibility()).isEqualTo(Visibility.PRIVATE);
    }

    @Test
    void webhookSignatureIsRequired() {
        // No secret configured: every signature is rejected
        assertThat(portfolio.verifySignature("{}".getBytes(), "sha256=00")).isFalse();
        assertThat(portfolio.verifySignature("{}".getBytes(), null)).isFalse();
    }

    // ---- webhooks and debounce ----

    private byte[] push(String ref) {
        return ("{\"ref\":\"" + ref + "\",\"repository\":{\"name\":\"widgets\",\"owner\":{\"login\":\"someone\"}}}").getBytes();
    }

    private byte[] pullRequest(String action, boolean merged, String base) {
        return ("{\"action\":\"" + action + "\",\"pull_request\":{\"merged\":" + merged + ",\"base\":{\"ref\":\""
                + base + "\"}},\"repository\":{\"name\":\"widgets\",\"owner\":{\"login\":\"someone\"}}}").getBytes();
    }

    private void indexedWithDebounce(long debounceMs, long maxWaitMs) throws Exception {
        AppConfig.PortfolioConfig pc = new AppConfig.PortfolioConfig();
        pc.setEnabled(true);
        pc.setOwners(List.of("someone"));
        pc.setConcurrency(1);
        pc.setReindexDebounceMs(debounceMs);
        pc.setReindexMaxWaitMs(maxWaitMs);
        portfolio.stop();
        portfolio = new PortfolioService(pc, indexer, ParserRegistry.withDefaults(), owner -> listing,
                new GitMirror(tmp.resolve("mirrors"), null, 60));
        portfolio.syncAll();
        awaitIdle();
    }

    private void awaitState(String state) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!state.equals(portfolio.jobState("widgets"))) {
            if (System.nanoTime() > deadline) throw new AssertionError("never reached " + state);
            Thread.sleep(10);
        }
    }

    @Test
    void burstOfPushesCoalescesIntoOneIndexRun() throws Exception {
        indexedWithDebounce(300, 10_000);
        write("src/Delta.java", "package w; public class Delta {}");
        commit("delta");
        for (int i = 0; i < 5; i++) {
            assertThat(portfolio.handleWebhook("push", push("refs/heads/main"))).startsWith("queued");
            Thread.sleep(50);
        }
        assertThat(portfolio.jobState("widgets")).isEqualTo("debouncing");
        assertThat(portfolio.activeJobs()).isEmpty();
        awaitState("running");
        awaitIdle();
        assertThat(portfolio.jobState("widgets")).isEqualTo("idle");
        assertThat(indexer.getRepository("widgets").orElseThrow().getIndexedCommit()).isEqualTo(head());
        assertThat(names("widgets")).contains("Delta");
    }

    @Test
    void maxWaitCapsDebounce() throws Exception {
        indexedWithDebounce(400, 800);
        write("src/Delta.java", "package w; public class Delta {}");
        commit("delta");
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        boolean started = false;
        while (System.nanoTime() < end && !started) {   // pushes every 100ms never leave a 400ms gap
            portfolio.handleWebhook("push", push("refs/heads/main"));
            Thread.sleep(100);
            started = !portfolio.activeJobs().isEmpty() || head().equals(
                    indexer.getRepository("widgets").orElseThrow().getIndexedCommit());
        }
        assertThat(started).as("index run began during the burst").isTrue();
        awaitIdle();
    }

    @Test
    void pushToNonDefaultBranchIsIgnored() throws Exception {
        indexedWithDebounce(0, 0);
        String before = indexer.getRepository("widgets").orElseThrow().getIndexedCommit();
        write("src/Delta.java", "package w; public class Delta {}");
        commit("delta");
        assertThat(portfolio.handleWebhook("push", push("refs/heads/feature"))).startsWith("ignored");
        assertThat(portfolio.jobState("widgets")).isEqualTo("idle");
        Thread.sleep(200);
        assertThat(indexer.getRepository("widgets").orElseThrow().getIndexedCommit()).isEqualTo(before);
    }

    @Test
    void pushToDefaultBranchReindexesIncrementally() throws Exception {
        indexedWithDebounce(0, 0);
        String gammaId = idOf("widgets", "Gamma");
        write("src/Delta.java", "package w; public class Delta {}");
        Files.delete(origin.resolve("src/Alpha.java"));
        commit("delta, no alpha");
        assertThat(portfolio.handleWebhook("push", push("refs/heads/main"))).startsWith("queued");
        awaitIdle();
        assertThat(names("widgets")).contains("Delta", "Gamma").doesNotContain("Alpha");
        assertThat(idOf("widgets", "Gamma")).isEqualTo(gammaId);   // untouched file was not re-parsed
        assertThat(indexer.getRepository("widgets").orElseThrow().getIndexedCommit()).isEqualTo(head());
    }

    @Test
    void mergedPullRequestEventTriggersReindex() throws Exception {
        indexedWithDebounce(0, 0);
        assertThat(portfolio.handleWebhook("pull_request", pullRequest("closed", false, "main"))).startsWith("ignored");
        assertThat(portfolio.handleWebhook("pull_request", pullRequest("closed", true, "release"))).startsWith("ignored");
        assertThat(portfolio.handleWebhook("pull_request", pullRequest("opened", false, "main"))).startsWith("ignored");
        assertThat(portfolio.jobState("widgets")).isEqualTo("idle");
        write("src/Delta.java", "package w; public class Delta {}");
        commit("merge");
        assertThat(portfolio.handleWebhook("pull_request", pullRequest("closed", true, "main"))).startsWith("queued");
        awaitIdle();
        assertThat(indexer.getRepository("widgets").orElseThrow().getIndexedCommit()).isEqualTo(head());
    }

    @Test
    void debounceZeroEnqueuesImmediately() throws Exception {
        indexedWithDebounce(0, 0);
        write("src/Delta.java", "package w; public class Delta {}");
        commit("delta");
        portfolio.handleWebhook("push", push("refs/heads/main"));
        assertThat(portfolio.jobState("widgets")).isNotEqualTo("debouncing");
        awaitIdle();
        assertThat(names("widgets")).contains("Delta");
    }

    @Test
    void parsesNameStatus() {
        GitMirror.ChangeSet cs = GitMirror.parseNameStatus("M\0src/A.java\0D\0src/B.java\0A\0src/c d.java\0");
        assertThat(cs.changed()).containsExactly("src/A.java", "src/c d.java");
        assertThat(cs.deleted()).containsExactly("src/B.java");
    }

    // ---- helpers ----

    private RepoLister.RemoteRepo remote(String name, boolean isPrivate, boolean fork, Instant pushedAt) {
        return new RepoLister.RemoteRepo(name, "someone/" + name, isPrivate, fork, false,
                origin.toUri().toString(), "https://example.invalid/" + name, "main", pushedAt, null, 1);
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        Thread.sleep(50);
        while (!portfolio.activeJobs().isEmpty()) {
            if (System.nanoTime() > deadline) throw new AssertionError("index jobs did not finish");
            Thread.sleep(50);
        }
    }

    private List<String> names(String repoId) {
        SearchQuery q = new SearchQuery();
        q.setRepoIds(List.of(repoId));
        q.setLimit(500);
        return indexer.search(q).stream().map(CodeElement::getName).toList();
    }

    private String idOf(String repoId, String name) {
        SearchQuery q = new SearchQuery();
        q.setRepoIds(List.of(repoId));
        q.setLimit(500);
        return indexer.search(q).stream().filter(e -> name.equals(e.getName()))
                .map(CodeElement::getId).findFirst().orElseThrow();
    }

    private void write(String rel, String content) throws IOException {
        Path p = origin.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private void commit(String message) throws Exception {
        git(origin, "add", "-A");
        git(origin, "commit", "-q", "-m", message);
    }

    private String head() throws Exception {
        return git(origin, "rev-parse", "HEAD").trim();
    }

    private static String git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IllegalStateException("git " + String.join(" ", args) + ": " + out);
        return out;
    }
}
