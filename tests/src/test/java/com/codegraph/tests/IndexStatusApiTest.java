package com.codegraph.tests;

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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code GET /api/index/status?repo=&commit=} and its MCP twin report the same freshness data. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IndexStatusApiTest {

    private static final int PORT = 18097;
    private static final String TOKEN = "status-token-" + System.nanoTime();

    private PortfolioFixture fx;
    private RestServer server;
    private McpServer mcp;
    private String indexed;
    private final OkHttpClient http = new OkHttpClient();
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    @BeforeAll
    void setUp() throws Exception {
        fx = new PortfolioFixture(false);
        fx.syncAndWait();
        indexed = fx.origin.head();
        AppConfig config = fx.config;
        config.getServer().setPort(PORT);
        config.getAuth().setEnabled(true);
        config.getAuth().setAnonymous("deny");
        AppConfig.TokenConfig t = new AppConfig.TokenConfig();
        t.setName("t");
        t.setSha256(ApiAuth.sha256(TOKEN));
        t.setScope("all");
        config.getAuth().setTokens(List.of(t));
        ScopedGraphService scoped = new ScopedGraphService(fx.indexer);
        mcp = new McpServer(scoped, mapper);
        mcp.registerPortfolioTools(fx.portfolio, scoped::canSeeRepo);
        server = new RestServer(scoped, mcp, config, mapper);
        server.setPortfolio(fx.portfolio);
        server.start();
    }

    @AfterAll
    void tearDown() {
        if (server != null) server.stop();
        if (fx != null) fx.close();
        http.dispatcher().executorService().shutdown();
    }

    private Response get(String path, String token) throws Exception {
        Request.Builder b = new Request.Builder().url("http://localhost:" + PORT + path);
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.newCall(b.build()).execute();
    }

    private JsonNode ok(String path) throws Exception {
        try (Response r = get(path, TOKEN)) {
            assertThat(r.code()).as(path).isEqualTo(200);
            return mapper.readTree(r.body().string());
        }
    }

    @Test
    void reportsIndexedCommitLagAndLastError() throws Exception {
        JsonNode s = ok("/api/index/status?repo=" + PortfolioFixture.REPO);
        assertThat(s.path("repoId").asText()).isEqualTo(PortfolioFixture.REPO);
        assertThat(s.path("indexedCommit").asText()).isEqualTo(indexed);
        assertThat(s.path("state").asText()).isEqualTo("fresh");
        assertThat(s.path("lagSeconds").asLong()).isZero();
        assertThat(s.has("lastError")).isTrue();
        assertThat(s.path("lastError").isNull()).isTrue();
        assertThat(s.path("commitIndexed").isNull()).isTrue();   // no commit asked about
    }

    @Test
    void aliasWithoutApiPrefixAnswersTheSame() throws Exception {
        assertThat(ok("/index/status?repo=" + PortfolioFixture.REPO).path("indexedCommit").asText()).isEqualTo(indexed);
    }

    @Test
    void commitIndexedFollowsTheIndexedCommitAndItsHistory() throws Exception {
        String base = "/api/index/status?repo=" + PortfolioFixture.REPO + "&commit=";
        assertThat(ok(base + indexed).path("commitIndexed").asBoolean()).isTrue();
        assertThat(ok(base + indexed.substring(0, 10)).path("commitIndexed").asBoolean()).isTrue();
        assertThat(ok(base + "0123456789abcdef0123456789abcdef01234567").path("commitIndexed").asBoolean()).isFalse();
    }

    @Test
    void hostileCommitValueIsNotPassedToGit() throws Exception {
        JsonNode s = ok("/api/index/status?repo=" + PortfolioFixture.REPO + "&commit=--all");
        assertThat(s.path("commitIndexed").asBoolean()).isFalse();
        s = ok("/index/status?repo=" + PortfolioFixture.REPO + "&commit=--output%3D/tmp/x");
        assertThat(s.path("commitIndexed").asBoolean()).isFalse();
    }

    @Test
    @Order(Integer.MAX_VALUE)   // leaves a debounced job pending, so it must run last
    void anAnnouncedPushShowsAsLagUntilIndexed() throws Exception {
        String payload = "{\"ref\":\"refs/heads/main\",\"after\":\"" + "f".repeat(40) + "\",\"repository\":{\"name\":\""
                + PortfolioFixture.REPO + "\",\"default_branch\":\"main\",\"owner\":{\"login\":\"" + PortfolioFixture.OWNER + "\"}}}";
        // the job fails to find that sha, so it stays behind; what matters is the lag fields while pending
        fx.config.getPortfolio().setReindexDebounceMs(60_000);
        fx.portfolio.handleWebhook("push", payload.getBytes());
        JsonNode s = ok("/api/index/status?repo=" + PortfolioFixture.REPO);
        assertThat(s.path("state").asText()).isEqualTo("indexing");
        assertThat(s.path("remoteHead").asText()).isEqualTo("f".repeat(40));
        assertThat(s.path("lagSeconds").asLong()).isGreaterThanOrEqualTo(0);
        assertThat(s.path("stale").asBoolean()).isTrue();
    }

    @Test
    void missingRepoParamIsBadRequestAndUnknownRepoIsNotFound() throws Exception {
        try (Response r = get("/api/index/status", TOKEN)) { assertThat(r.code()).isEqualTo(400); }
        try (Response r = get("/api/index/status?repo=nope", TOKEN)) { assertThat(r.code()).isEqualTo(404); }
    }

    @Test
    void authIsEnforced() throws Exception {
        try (Response r = get("/api/index/status?repo=" + PortfolioFixture.REPO, null)) { assertThat(r.code()).isEqualTo(401); }
        try (Response r = get("/index/status?repo=" + PortfolioFixture.REPO, null)) { assertThat(r.code()).isEqualTo(401); }
        try (Response r = get("/api/index/status?repo=" + PortfolioFixture.REPO, "wrong")) { assertThat(r.code()).isEqualTo(401); }
    }

    @Test
    void mcpToolReturnsTheSameData() throws Exception {
        String call = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"get_index_status\","
                + "\"arguments\":{\"repo\":\"" + PortfolioFixture.REPO + "\",\"commit\":\"" + indexed + "\"}}}";
        String reply = com.codegraph.core.security.RequestContext.callAs(
                new com.codegraph.core.security.Principal("t", true, false), () -> mcp.handleMessage(call));
        JsonNode text = mapper.readTree(mapper.readTree(reply).path("result").path("content").get(0).path("text").asText());
        assertThat(text.path("indexedCommit").asText()).isEqualTo(indexed);
        assertThat(text.has("lagSeconds")).isTrue();
        assertThat(text.has("lastError")).isTrue();
        assertThat(text.path("commitIndexed").asBoolean()).isTrue();

        String missing = call.replace(PortfolioFixture.REPO, "nope");
        assertThat(com.codegraph.core.security.RequestContext.callAs(
                new com.codegraph.core.security.Principal("t", true, false), () -> mcp.handleMessage(missing)))
                .contains("Repository not found");
    }
}
