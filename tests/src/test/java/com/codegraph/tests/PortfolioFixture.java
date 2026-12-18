package com.codegraph.tests;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.app.portfolio.PortfolioService;
import com.codegraph.app.portfolio.RepoLister;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * A GitHub-tracked repo without GitHub: a local git repo plays "origin", a fixed lister reports
 * it, and the real {@link PortfolioService} clones, indexes and re-indexes it.
 */
final class PortfolioFixture {

    static final String OWNER = "acme";
    static final String REPO = "proj";

    final Path tmp;
    final GitFixture origin;
    final IndexerService indexer;
    final ParserRegistry parsers = ParserRegistry.withDefaults();
    final GitMirror mirror;
    final AppConfig config = new AppConfig();
    final PortfolioService portfolio;
    boolean isPrivate;

    PortfolioFixture(boolean isPrivate) throws Exception {
        this.isPrivate = isPrivate;
        tmp = Files.createTempDirectory("codegraph-portfolio-");
        origin = new GitFixture(tmp.resolve("origin"));
        origin.write("src/Base.java", "package p; public class Base { public void baseMethod() {} }");
        origin.write("src/Other.java", "package p; public class Other { public void otherMethod() {} }");
        origin.commit("init");

        config.getIndexer().setDataDir(tmp.resolve("data").toString());
        indexer = new IndexerService(config.getIndexer());
        AppConfig.PortfolioConfig pc = config.getPortfolio();
        pc.setEnabled(true);
        pc.setOwners(List.of(OWNER));
        pc.setMirrorDir(tmp.resolve("mirrors").toString());
        pc.setReindexDebounceMs(50);
        pc.setReindexMaxWaitMs(200);
        // Any environment variable that is set will do as the webhook HMAC key
        pc.setWebhookSecretEnv("HOME");
        mirror = new GitMirror(Path.of(pc.getMirrorDir()), null, 60);
        RepoLister lister = owner -> List.of(new RepoLister.RemoteRepo(REPO, OWNER + "/" + REPO, this.isPrivate,
                false, false, origin.dir.toString(), "https://example.com/" + OWNER + "/" + REPO, "main",
                Instant.now(), "test repo", 1));
        portfolio = new PortfolioService(pc, indexer, parsers, lister, mirror);
    }

    /** Syncs once and waits for the first index of the repo. */
    void syncAndWait() throws Exception {
        portfolio.syncAll();
        awaitCommit(origin.head());
    }

    void awaitCommit(String sha) throws Exception {
        long end = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < end) {
            Repository r = indexer.getRepository(REPO).orElse(null);
            if (r != null && sha.equals(r.getIndexedCommit()) && r.getStatus() == Repository.IndexingStatus.READY
                    && portfolio.jobState(REPO).equals("idle")) return;
            Thread.sleep(50);
        }
        throw new AssertionError("index never reached " + sha + ": " + indexer.getRepository(REPO));
    }

    boolean hasSymbol(String name) {
        var q = new com.codegraph.core.model.SearchQuery(name);
        q.setRepoIds(List.of(REPO));
        return indexer.search(q).stream().anyMatch(e -> name.equals(e.getName()));
    }

    void close() {
        portfolio.stop();
        indexer.close();
    }
}
