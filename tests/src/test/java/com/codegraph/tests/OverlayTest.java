package com.codegraph.tests;

import com.codegraph.app.OverlayManager;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.service.ScopedGraphService;
import com.codegraph.mcp.McpServer;
import com.codegraph.rest.ApiAuth;
import com.codegraph.rest.RestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Query a branch as base index plus overlay: symbols added on the branch are found, symbols
 * deleted on it are not, and queries without a branch are exactly what they were.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OverlayTest {

    private static final int PORT = 18096;
    private static final String PUBLIC_TOKEN = "overlay-public-" + System.nanoTime();
    private static final String READER_TOKEN = "overlay-reader-" + System.nanoTime();

    private PortfolioFixture fx;
    private RestServer server;
    private OverlayManager overlays;
    private String mainSha;
    private String featureSha;
    private final OkHttpClient http = new OkHttpClient();
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    @BeforeAll
    void setUp() throws Exception {
        fx = new PortfolioFixture(false);
        mainSha = fx.origin.head();
        // A feature branch: modify Base, add Feature, delete Other
        fx.origin.checkout("feature/x", true);
        fx.origin.write("src/Base.java",
                "package p; public class Base { public void baseMethod() {} public void branchOnlyMethod() {} }");
        fx.origin.write("src/Feature.java", "package p; public class Feature { public void featureMethod() {} }");
        fx.origin.delete("src/Other.java");
        featureSha = fx.origin.commit("feature work");
        fx.origin.checkout("main", false);
        fx.syncAndWait();

        AppConfig config = fx.config;
        config.getServer().setPort(PORT);
        config.getAuth().setEnabled(true);
        config.getAuth().setTokens(List.of(token("reader", READER_TOKEN, "all"), token("public", PUBLIC_TOKEN, "public")));
        config.getOverlays().setRefreshSeconds(0);   // always re-check a branch against origin

        overlays = new OverlayManager(fx.indexer, fx.parsers, fx.mirror, fx.tmp.resolve("data"), config.getOverlays());
        ScopedGraphService scoped = new ScopedGraphService(fx.indexer);
        scoped.setOverlayProvider(overlays);
        server = new RestServer(scoped, new McpServer(scoped, mapper), config, mapper);
        server.setPortfolio(fx.portfolio);
        server.start();
    }

    @AfterAll
    void tearDown() {
        if (server != null) server.stop();
        if (fx != null) fx.close();
        http.dispatcher().executorService().shutdown();
    }

    private static AppConfig.TokenConfig token(String name, String raw, String scope) {
        AppConfig.TokenConfig t = new AppConfig.TokenConfig();
        t.setName(name);
        t.setSha256(ApiAuth.sha256(raw));
        t.setScope(scope);
        return t;
    }

    private Response get(String path, String token) throws Exception {
        Request.Builder b = new Request.Builder().url("http://localhost:" + PORT + path);
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.newCall(b.build()).execute();
    }

    private JsonNode json(String path) throws Exception {
        try (Response r = get(path, READER_TOKEN)) {
            assertThat(r.code()).as(path).isEqualTo(200);
            return mapper.readTree(r.body().string());
        }
    }

    private List<String> names(String path) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode n : json(path).path("items")) out.add(n.path("name").asText());
        return out;
    }

    private static final String REPO = PortfolioFixture.REPO;

    @Test
    void branchQueryFindsSymbolsAddedAndChangedOnTheBranch() throws Exception {
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO + "&branch=feature/x")).contains("featureMethod");
        assertThat(names("/api/search?q=branchOnlyMethod&repo=" + REPO + "&branch=feature/x")).contains("branchOnlyMethod");
        // unchanged files still come from the base
        assertThat(names("/api/search?q=baseMethod&repo=" + REPO + "&branch=feature/x")).contains("baseMethod");
    }

    @Test
    void branchQueryOmitsSymbolsDeletedOnTheBranch() throws Exception {
        assertThat(names("/api/search?q=otherMethod&repo=" + REPO)).contains("otherMethod");
        assertThat(names("/api/search?q=otherMethod&repo=" + REPO + "&branch=feature/x")).doesNotContain("otherMethod");
        assertThat(json("/api/repos/" + REPO + "/files?branch=feature/x").toString())
                .contains("src/Feature.java").doesNotContain("src/Other.java");
    }

    @Test
    void baseQueriesAreUnchanged() throws Exception {
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO)).doesNotContain("featureMethod");
        assertThat(names("/api/search?q=branchOnlyMethod&repo=" + REPO)).doesNotContain("branchOnlyMethod");
        assertThat(names("/api/search?q=otherMethod&repo=" + REPO)).contains("otherMethod");
        assertThat(json("/api/repos/" + REPO + "/files").toString()).contains("src/Other.java").doesNotContain("Feature");
        // asking for the branch first must not leak into the next base query
        names("/api/search?q=featureMethod&repo=" + REPO + "&branch=feature/x");
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO)).doesNotContain("featureMethod");
    }

    @Test
    void unscopedSearchNeverReturnsOverlayPseudoRepos() throws Exception {
        names("/api/search?q=featureMethod&repo=" + REPO + "&branch=feature/x");   // builds the overlay
        names("/api/search?q=featureMethod&repo=" + REPO + "&commit=" + featureSha);
        JsonNode all = json("/api/search?q=featureMethod");
        assertThat(all.path("items").size()).isZero();
        for (JsonNode n : json("/api/search?q=baseMethod").path("items")) {
            assertThat(n.path("repoId").asText()).doesNotContain("@");
        }
        assertThat(json("/api/search?q=baseMethod").path("total").asLong()).isPositive();
        // and the pseudo-repo is not reachable by id
        try (Response r = get("/api/repos/" + REPO + "@b-feature-x/freshness", READER_TOKEN)) {
            assertThat(r.code()).isEqualTo(404);
        }
    }

    @Test
    void commitParameterWorksAndWinsOverBranch() throws Exception {
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO + "&commit=" + featureSha)).contains("featureMethod");
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO + "&branch=main&commit=" + featureSha))
                .contains("featureMethod");
        // the base commit as a "commit" overlay is the base
        assertThat(names("/api/search?q=featureMethod&repo=" + REPO + "&commit=" + mainSha)).doesNotContain("featureMethod");
    }

    @Test
    void unknownRefsAreNotFound() throws Exception {
        try (Response r = get("/api/search?q=x&repo=" + REPO + "&commit=0123456789abcdef0123456789abcdef01234567", READER_TOKEN)) {
            assertThat(r.code()).isEqualTo(404);
        }
        try (Response r = get("/api/search?q=x&repo=" + REPO + "&branch=no-such-branch", READER_TOKEN)) {
            assertThat(r.code()).isEqualTo(404);
        }
        try (Response r = get("/api/search?q=x&repo=" + REPO + "&branch=--upload-pack=x", READER_TOKEN)) {
            assertThat(r.code()).isEqualTo(404);   // never reaches git as an option
        }
        try (Response r = get("/api/search?q=x&branch=feature/x", READER_TOKEN)) {
            assertThat(r.code()).isEqualTo(404);   // a ref needs a repo to apply to
        }
    }

    @Test
    void overlayPseudoReposAreHiddenFromTheRepoList() throws Exception {
        json("/api/search?q=featureMethod&repo=" + REPO + "&branch=feature/x");
        assertThat(overlays.overlayIds()).isNotEmpty();
        JsonNode repos = json("/api/repos");
        assertThat(repos.findValuesAsText("id")).containsExactly(REPO);
    }

    @Test
    void overlayFollowsNewCommitsOnTheBranch() throws Exception {
        fx.origin.checkout("feature/x", false);
        fx.origin.write("src/Feature.java",
                "package p; public class Feature { public void featureMethod() {} public void laterMethod() {} }");
        fx.origin.commit("more feature work");
        fx.origin.checkout("main", false);
        assertThat(names("/api/search?q=laterMethod&repo=" + REPO + "&branch=feature/x")).contains("laterMethod");
    }

    @Test
    void privateRepoOverlayIsInvisibleToAPublicToken() throws Exception {
        PortfolioFixture priv = new PortfolioFixture(true);
        try {
            // same server cannot track a second repo with this fixture; check through the scoping layer instead
            priv.syncAndWait();
            ScopedGraphService scoped = new ScopedGraphService(priv.indexer);
            OverlayManager om = new OverlayManager(priv.indexer, priv.parsers, priv.mirror,
                    priv.tmp.resolve("data"), priv.config.getOverlays());
            scoped.setOverlayProvider(om);
            var q = new com.codegraph.core.model.SearchQuery("baseMethod");
            q.setRepoIds(List.of(PortfolioFixture.REPO));
            var ref = new com.codegraph.core.security.RequestContext.Ref("main", null);
            var asPublic = new com.codegraph.core.security.Principal("p", false, false);
            var asAll = new com.codegraph.core.security.Principal("a", true, false);
            assertThat(com.codegraph.core.security.RequestContext.callAs(asPublic, () ->
                    com.codegraph.core.security.RequestContext.callWithRef(ref, () -> scoped.search(q)))).isEmpty();
            var q2 = new com.codegraph.core.model.SearchQuery("baseMethod");
            q2.setRepoIds(List.of(PortfolioFixture.REPO));
            assertThat(com.codegraph.core.security.RequestContext.callAs(asAll, () ->
                    com.codegraph.core.security.RequestContext.callWithRef(ref, () -> scoped.search(q2)))).isNotEmpty();
            // an overlay id resolves to its base repo for visibility
            assertThat(com.codegraph.core.security.RequestContext.callAs(asPublic,
                    () -> scoped.canSeeRepo(PortfolioFixture.REPO + "@feature"))).isFalse();
            assertThat(com.codegraph.core.security.RequestContext.callAs(asAll,
                    () -> scoped.canSeeRepo(PortfolioFixture.REPO + "@feature"))).isTrue();
        } finally {
            priv.close();
        }
    }
}
