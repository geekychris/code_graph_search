package com.codegraph.tests;

import com.codegraph.core.service.ScopedGraphService;
import com.codegraph.mcp.McpServer;
import com.codegraph.rest.RestServer;
import com.codegraph.core.config.AppConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.junit.jupiter.api.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The existing push-webhook path: a signed push to the default branch makes the new symbol
 * searchable and the indexed commit equal to the pushed sha, within the debounce window.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PushWebhookReindexTest {

    private static final int PORT = 18095;
    private PortfolioFixture fx;
    private RestServer server;
    private final OkHttpClient http = new OkHttpClient();

    @BeforeAll
    void setUp() throws Exception {
        assumeTrue(System.getenv("HOME") != null, "needs an environment variable to key the webhook HMAC");
        fx = new PortfolioFixture(false);
        fx.syncAndWait();
        AppConfig config = fx.config;
        config.getServer().setPort(PORT);
        ObjectMapper mapper = new ObjectMapper();
        ScopedGraphService scoped = new ScopedGraphService(fx.indexer);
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

    private String post(String event, String json, boolean sign) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        Request.Builder b = new Request.Builder().url("http://localhost:" + PORT + "/api/hooks/github")
                .header("X-GitHub-Event", event).post(RequestBody.create(body, MediaType.parse("application/json")));
        if (sign) {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(System.getenv("HOME").getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            b.header("X-Hub-Signature-256", "sha256=" + HexFormat.of().formatHex(mac.doFinal(body)));
        }
        try (Response r = http.newCall(b.build()).execute()) {
            return r.code() + " " + r.body().string();
        }
    }

    private static String push(String ref, String after) {
        return "{\"ref\":\"" + ref + "\",\"after\":\"" + after + "\",\"repository\":{\"name\":\""
                + PortfolioFixture.REPO + "\",\"default_branch\":\"main\",\"owner\":{\"login\":\""
                + PortfolioFixture.OWNER + "\"}}}";
    }

    @Test
    void signedPushToTheDefaultBranchIsIndexedWithinTheDebounceWindow() throws Exception {
        assertThat(fx.hasSymbol("pushedMethod")).isFalse();
        fx.origin.write("src/Base.java",
                "package p; public class Base { public void baseMethod() {} public void pushedMethod() {} }");
        String sha = fx.origin.commit("add pushedMethod");

        assertThat(post("push", push("refs/heads/main", sha), false)).startsWith("401");
        assertThat(fx.hasSymbol("pushedMethod")).isFalse();

        assertThat(post("push", push("refs/heads/main", sha), true)).startsWith("200").contains("queued");
        fx.awaitCommit(sha);
        assertThat(fx.hasSymbol("pushedMethod")).isTrue();
        var repo = fx.indexer.getRepository(PortfolioFixture.REPO).orElseThrow();
        assertThat(repo.getIndexedCommit()).isEqualTo(sha);
        assertThat(fx.portfolio.behindSince(PortfolioFixture.REPO)).isEmpty();   // caught up
    }

    @Test
    void pushToAnotherBranchIsIgnored() throws Exception {
        String before = fx.indexer.getRepository(PortfolioFixture.REPO).orElseThrow().getIndexedCommit();
        assertThat(post("push", push("refs/heads/feature", "abc"), true)).contains("ignored push to refs/heads/feature");
        Thread.sleep(300);   // longer than the debounce window
        assertThat(fx.portfolio.jobState(PortfolioFixture.REPO)).isEqualTo("idle");
        assertThat(fx.indexer.getRepository(PortfolioFixture.REPO).orElseThrow().getIndexedCommit()).isEqualTo(before);
    }

    @Test
    void failedIndexJobRecordsLastErrorAndSuccessClearsIt() throws Exception {
        // Break the clone's origin so the next fetch fails
        var origin = fx.origin.dir;
        var moved = origin.resolveSibling("origin-away");
        java.nio.file.Files.move(origin, moved);
        try {
            fx.portfolio.enqueue(PortfolioFixture.REPO);
            long end = System.currentTimeMillis() + 20_000;
            String err = null;
            while (System.currentTimeMillis() < end && err == null) {
                err = fx.indexer.getRepository(PortfolioFixture.REPO).map(r -> r.getLastError()).orElse(null);
                Thread.sleep(50);
            }
            assertThat(err).isNotNull();
        } finally {
            java.nio.file.Files.move(moved, origin);
        }
        fx.portfolio.enqueue(PortfolioFixture.REPO);
        long end = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < end
                && fx.indexer.getRepository(PortfolioFixture.REPO).orElseThrow().getLastError() != null) Thread.sleep(50);
        assertThat(fx.indexer.getRepository(PortfolioFixture.REPO).orElseThrow().getLastError()).isNull();
    }
}
