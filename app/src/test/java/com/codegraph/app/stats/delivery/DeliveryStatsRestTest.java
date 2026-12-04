package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.model.Visibility;
import com.codegraph.core.service.ScopedGraphService;
import com.codegraph.core.stats.delivery.Bucket;
import com.codegraph.core.stats.delivery.Bucketer;
import com.codegraph.indexer.IndexerService;
import com.codegraph.mcp.McpServer;
import com.codegraph.rest.RestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Starts a real RestServer against a fixture repo and fires HTTP requests at GET /api/stats/delivery. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeliveryStatsRestTest {

    private static final int PORT = 18099;

    private IndexerService indexer;
    private RestServer restServer;
    private OkHttpClient http;
    private String baseUrl;
    private ObjectMapper mapper;

    @BeforeAll
    void setUp() throws Exception {
        AppConfig.IndexerConfig ic = new AppConfig.IndexerConfig();
        ic.setDataDir(Files.createTempDirectory("delivery-rest-data").toString());
        indexer = new IndexerService(ic);

        Path publicDir = Files.createTempDirectory("public-repo");
        buildFixtureRepo(publicDir);
        Path privateDir = Files.createTempDirectory("private-repo");
        buildFixtureRepo(privateDir);

        Repository pub = new Repository();
        pub.setId("public-repo");
        pub.setName("public-repo");
        pub.setRootPath(publicDir.toString());
        pub.setSource("local");
        pub.setVisibility(Visibility.PUBLIC);
        indexer.saveRepository(pub);

        Repository priv = new Repository();
        priv.setId("private-repo");
        priv.setName("private-repo");
        priv.setRootPath(privateDir.toString());
        priv.setSource("local");
        priv.setVisibility(Visibility.PRIVATE);
        indexer.saveRepository(priv);

        AppConfig.DeliveryConfig deliveryConfig = new AppConfig.DeliveryConfig();
        DeliveryStatsServiceImpl delivery = new DeliveryStatsServiceImpl(indexer,
                new GitMirror(Files.createTempDirectory("mirrors"), null, 30), null, deliveryConfig);

        mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        AppConfig config = new AppConfig();
        AppConfig.ServerConfig serverConfig = new AppConfig.ServerConfig();
        serverConfig.setPort(PORT);
        serverConfig.setMcpHttpEnabled(false);
        config.setServer(serverConfig);
        AppConfig.AuthConfig authConfig = new AppConfig.AuthConfig();
        authConfig.setEnabled(true);   // so an unauthenticated request is anonymous, not LOCAL (sees-all)
        authConfig.setAnonymous("public");
        config.setAuth(authConfig);

        ScopedGraphService scoped = new ScopedGraphService(indexer);
        McpServer mcpServer = new McpServer(scoped, mapper);
        mcpServer.registerAllTools();

        restServer = new RestServer(scoped, mcpServer, config, mapper);
        restServer.setDeliveryStats(delivery);
        restServer.start();

        http = new OkHttpClient();
        baseUrl = "http://localhost:" + PORT;
    }

    @AfterAll
    void tearDown() {
        if (restServer != null) restServer.stop();
        if (indexer != null) indexer.close();
        if (http != null) http.dispatcher().executorService().shutdown();
    }

    @Test
    void noParamsReturnsTheDefaultNinetyDayWeekWindowWithTheFixtureRepo() throws Exception {
        JsonNode body = get("/api/stats/delivery");

        assertThat(body.path("query").path("bucket").asText()).isEqualTo("week");
        Instant from = Instant.parse(body.path("query").path("from").asText());
        Instant to = Instant.parse(body.path("query").path("to").asText());
        assertThat(from).isBefore(to);
        assertThat(java.time.Duration.between(from, to).toDays()).isCloseTo(90, org.assertj.core.data.Offset.offset(1L));

        List<String> repoIds = new ArrayList<>();
        body.path("byRepo").forEach(n -> repoIds.add(n.path("repoId").asText()));
        assertThat(repoIds).contains("public-repo");
    }

    @Test
    void explicitParamsProduceExpectedDayBucketCount() throws Exception {
        Instant to = Instant.now();
        Instant from = to.minus(2, ChronoUnit.DAYS);
        int expectedBuckets = Bucketer.ranges(from, to, Bucket.DAY).size();

        JsonNode body = get("/api/stats/delivery?repo=public-repo&from=" + from + "&to=" + to + "&bucket=day");

        assertThat(body.path("query").path("bucket").asText()).isEqualTo("day");
        assertThat(body.path("buckets")).hasSize(expectedBuckets);
        assertThat(body.path("byRepo")).hasSize(1);
        assertThat(body.path("byRepo").get(0).path("repoId").asText()).isEqualTo("public-repo");
    }

    @Test
    void bogusBucketReturns400() throws Exception {
        try (Response resp = getRaw("/api/stats/delivery?bucket=bogus")) {
            assertThat(resp.code()).isEqualTo(400);
        }
    }

    @Test
    void aRepoRejectedByVisibilityIsAbsentWithoutErroring() throws Exception {
        JsonNode all = get("/api/stats/delivery");
        List<String> repoIds = new ArrayList<>();
        all.path("byRepo").forEach(n -> repoIds.add(n.path("repoId").asText()));
        assertThat(repoIds).doesNotContain("private-repo");

        JsonNode explicit = get("/api/stats/delivery?repo=private-repo");
        assertThat(explicit.path("byRepo")).isEmpty();
        List<String> skippedIds = new ArrayList<>();
        explicit.path("reposSkipped").forEach(n -> skippedIds.add(n.path("repoId").asText()));
        assertThat(skippedIds).contains("private-repo");
    }

    // ---- helpers ----

    private JsonNode get(String path) throws IOException {
        try (Response response = getRaw(path)) {
            assertThat(response.code()).as("GET %s status", path).isBetween(200, 299);
            return mapper.readTree(response.body().string());
        }
    }

    private Response getRaw(String path) throws IOException {
        Request request = new Request.Builder().url(baseUrl + path).get().build();
        return http.newCall(request).execute();
    }

    private static void buildFixtureRepo(Path dir) throws Exception {
        git(dir, "init", "-q", "-b", "main");
        git(dir, "config", "user.email", "dev@example.com");
        git(dir, "config", "user.name", "Dev");
        Files.writeString(dir.resolve("Foo.java"), "class Foo {}\n");
        git(dir, "add", "-A");
        git(dir, "commit", "-q", "-m", "Initial source");
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new IllegalStateException("git " + String.join(" ", args) + ": " + out);
    }
}
