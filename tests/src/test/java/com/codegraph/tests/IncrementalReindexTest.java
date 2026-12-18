package com.codegraph.tests;

import com.codegraph.app.IncrementalIndexer;
import com.codegraph.app.IndexManagementServiceImpl;
import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.config.RepoConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** A re-index of a git repo re-parses only what changed since the indexed commit. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class IncrementalReindexTest {

    private Path tmp;
    private IndexerService indexer;
    private final ParserRegistry parsers = ParserRegistry.withDefaults();
    private GitMirror git;
    private AppConfig config;

    @BeforeAll
    void setUp() throws Exception {
        tmp = Files.createTempDirectory("codegraph-incr-");
        config = new AppConfig();
        config.getIndexer().setDataDir(tmp.resolve("data").toString());
        indexer = new IndexerService(config.getIndexer());
        git = new GitMirror(tmp.resolve("mirrors"), null, 60);
    }

    @AfterAll
    void tearDown() {
        indexer.close();
    }

    private static RepoConfig rc(String id, Path dir) {
        RepoConfig rc = new RepoConfig();
        rc.setId(id);
        rc.setPath(dir.toString());
        return rc;
    }

    private GitFixture project(String id) throws Exception {
        GitFixture g = new GitFixture(tmp.resolve(id));
        g.write("A.java", "package p; public class A { public void one() {} }");
        g.write("B.java", "package p; public class B { public void gone() {} }");
        g.write("C.java", "package p; public class C { public void same() {} }");
        g.commit("init");
        return g;
    }

    private boolean has(String repo, String name) {
        var q = new com.codegraph.core.model.SearchQuery(name);
        q.setRepoIds(java.util.List.of(repo));
        return indexer.search(q).stream().anyMatch(e -> name.equals(e.getName()));
    }

    @Test
    void reparsesOnlyChangedAndDeletedFiles() throws Exception {
        GitFixture g = project("incr");
        IncrementalIndexer inc = new IncrementalIndexer(indexer, parsers, git);
        String first = g.head();
        assertThat(inc.update(rc("incr", g.dir), null, first, false, false).mode())
                .isEqualTo(IncrementalIndexer.Mode.FULL);   // nothing indexed yet
        assertThat(has("incr", "gone")).isTrue();

        g.write("A.java", "package p; public class A { public void one() {} public void two() {} }");
        g.delete("B.java");
        String second = g.commit("change A, drop B");

        var r = inc.update(rc("incr", g.dir), first, second, false, false);
        assertThat(r.mode()).isEqualTo(IncrementalIndexer.Mode.INCREMENTAL);
        assertThat(r.changed()).isEqualTo(1);
        assertThat(r.deleted()).isEqualTo(1);
        assertThat(has("incr", "two")).isTrue();
        assertThat(has("incr", "gone")).isFalse();
        assertThat(has("incr", "same")).isTrue();

        assertThat(inc.update(rc("incr", g.dir), second, second, false, false).mode())
                .isEqualTo(IncrementalIndexer.Mode.UNCHANGED);
    }

    @Test
    void fullRequestAndUnknownIndexedCommitReindexEverything() throws Exception {
        GitFixture g = project("full");
        IncrementalIndexer inc = new IncrementalIndexer(indexer, parsers, git);
        String head = g.head();
        inc.update(rc("full", g.dir), null, head, false, false);

        assertThat(inc.update(rc("full", g.dir), head, head, true, false).mode()).isEqualTo(IncrementalIndexer.Mode.FULL);
        // a commit the checkout has never seen (force-push, fresh clone)
        String bogus = "0123456789abcdef0123456789abcdef01234567";
        assertThat(inc.update(rc("full", g.dir), bogus, head, false, false).mode()).isEqualTo(IncrementalIndexer.Mode.FULL);
    }

    @Test
    void plainReindexThroughTheServiceIsIncrementalAndRecordsTheCommit() throws Exception {
        GitFixture g = project("svc");
        IndexManagementServiceImpl mgmt = new IndexManagementServiceImpl(indexer, parsers, config);
        assertThat(mgmt.addRepo("svc", "svc", g.dir.toString())).isTrue();
        String first = g.head();
        awaitCommit("svc", first);

        g.write("A.java", "package p; public class A { public void one() {} public void viaService() {} }");
        String second = g.commit("add method");
        assertThat(mgmt.reindexRepo("svc")).isTrue();
        awaitCommit("svc", second);
        assertThat(has("svc", "viaService")).isTrue();
        Repository repo = indexer.getRepository("svc").orElseThrow();
        assertThat(repo.getStatus()).isEqualTo(Repository.IndexingStatus.READY);
        assertThat(repo.getLastError()).isNull();
    }

    private void awaitCommit(String id, String commit) throws Exception {
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            var repo = indexer.getRepository(id);
            if (repo.isPresent() && commit.equals(repo.get().getIndexedCommit())
                    && repo.get().getStatus() == Repository.IndexingStatus.READY) return;
            Thread.sleep(100);
        }
        throw new AssertionError("repo " + id + " never reached " + commit);
    }
}
