package com.codegraph.tests;

import com.codegraph.core.config.AppConfig;
import com.codegraph.core.config.RepoConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.model.SearchQuery;
import com.codegraph.core.model.Visibility;
import com.codegraph.core.security.Principal;
import com.codegraph.core.security.RequestContext;
import com.codegraph.core.service.ScopedGraphService;
import com.codegraph.indexer.IndexerService;
import com.codegraph.mcp.McpServer;
import com.codegraph.rest.ApiAuth;
import com.codegraph.rest.RestServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Read-only MCP scoping: a token can be limited to a list of repositories and made read-only,
 * and both are enforced over REST and MCP.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RepoScopeTest {

    private static final int PORT = 18098;
    private static final String SUFFIX = "-" + System.nanoTime();
    private static final String ALL_TOKEN = "scope-all" + SUFFIX;
    private static final String LISTED = "scope-listed" + SUFFIX;        // all-scope, allow-list [alpha, secret]
    private static final String READONLY = "scope-ro" + SUFFIX;          // all-scope, readOnly, allow-list [alpha]
    private static final String PUBLIC_LISTED = "scope-publist" + SUFFIX; // public scope, allow-list [alpha, secret]
    private static final String RO_ADMIN = "scope-roadmin" + SUFFIX;     // readOnly even though admin: true

    private Path tmp;
    private IndexerService raw;
    private RestServer server;
    private McpServer mcp;
    private final com.codegraph.core.service.IndexManagementService mgmt =
            org.mockito.Mockito.mock(com.codegraph.core.service.IndexManagementService.class);
    private final OkHttpClient http = new OkHttpClient();
    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
    private final String base = "http://localhost:" + PORT;

    @BeforeAll
    void setUp() throws Exception {
        tmp = Files.createTempDirectory("codegraph-scope-");
        AppConfig.IndexerConfig ic = new AppConfig.IndexerConfig();
        ic.setDataDir(tmp.resolve("data").toString());
        raw = new IndexerService(ic);
        index("alpha", Visibility.PUBLIC, "package a; public class AlphaThing {}");
        index("beta", Visibility.PUBLIC, "package b; public class BetaThing {}");
        index("secret", Visibility.PRIVATE, "package s; public class SecretThing {}");

        AppConfig config = new AppConfig();
        config.getServer().setPort(PORT);
        config.getAuth().setEnabled(true);
        config.getAuth().setTokens(List.of(
                token("all", ALL_TOKEN, "all", true, false, null),
                token("listed", LISTED, "all", false, false, List.of("alpha", "secret")),
                token("ro", READONLY, "all", false, true, List.of("alpha")),
                token("publist", PUBLIC_LISTED, "public", false, false, List.of("alpha", "secret")),
                token("roadmin", RO_ADMIN, "all", true, true, null)));
        ScopedGraphService scoped = new ScopedGraphService(raw);
        mcp = new McpServer(scoped, mapper);
        mcp.setIndexManagement(mgmt);
        server = new RestServer(scoped, mcp, config, mapper);
        server.start();
    }

    @AfterAll
    void tearDown() {
        if (server != null) server.stop();
        raw.close();
        http.dispatcher().executorService().shutdown();
    }

    private static AppConfig.TokenConfig token(String name, String raw, String scope, boolean admin,
                                               boolean readOnly, List<String> repos) {
        AppConfig.TokenConfig t = new AppConfig.TokenConfig();
        t.setName(name);
        t.setSha256(ApiAuth.sha256(raw));
        t.setScope(scope);
        t.setAdmin(admin);
        t.setReadOnly(readOnly);
        t.setRepos(repos);
        return t;
    }

    // ---- REST ----

    @Test
    void allowListLimitsRepoListEvenForAnAllScopeToken() throws Exception {
        assertThat(repoIds(ALL_TOKEN)).containsExactlyInAnyOrder("alpha", "beta", "secret");
        assertThat(repoIds(LISTED)).containsExactlyInAnyOrder("alpha", "secret");
        assertThat(repoIds(READONLY)).containsExactly("alpha");
    }

    @Test
    void allowListNeverWidensVisibility() throws Exception {
        // a public-scope token listing a private repo still cannot see it
        assertThat(repoIds(PUBLIC_LISTED)).containsExactly("alpha");
    }

    @Test
    void searchElementAndFreshnessRespectTheAllowList() throws Exception {
        assertThat(searchNames(LISTED, "")).contains("AlphaThing", "SecretThing").doesNotContain("BetaThing");
        assertThat(searchNames(LISTED, "&repo=beta")).isEmpty();
        assertThat(searchNames(ALL_TOKEN, "")).contains("BetaThing");
        assertThat(searchNames(READONLY, "")).contains("AlphaThing").doesNotContain("SecretThing", "BetaThing");

        String betaId = firstId(ALL_TOKEN, "BetaThing");
        assertThat(status("GET", "/api/elements/" + betaId, ALL_TOKEN)).isEqualTo(200);
        assertThat(status("GET", "/api/elements/" + betaId, LISTED)).isEqualTo(404);

        assertThat(status("GET", "/api/index/status?repo=beta", LISTED)).isEqualTo(404);
        assertThat(status("GET", "/api/index/status?repo=secret", LISTED)).isEqualTo(200);
        assertThat(status("GET", "/api/repos/beta/files", LISTED)).isEqualTo(404);
        assertThat(status("GET", "/api/repos/secret/files", LISTED)).isEqualTo(200);
    }

    @Test
    void readOnlyTokenCanReadButNotWrite() throws Exception {
        assertThat(status("GET", "/api/repos", READONLY)).isEqualTo(200);
        assertThat(status("POST", "/api/repos/alpha/reindex", READONLY)).isEqualTo(403);
        assertThat(status("POST", "/api/repos/alpha/reindex", RO_ADMIN)).isEqualTo(403);   // readOnly beats admin
        assertThat(status("DELETE", "/api/repos/alpha", RO_ADMIN)).isEqualTo(403);
        assertThat(status("POST", "/api/repos/alpha/reindex", ALL_TOKEN)).isEqualTo(200);
        JsonNode me = mapper.readTree(body("/api/whoami", READONLY));
        assertThat(me.path("readOnly").asBoolean()).isTrue();
        assertThat(me.path("repos").toString()).isEqualTo("[\"alpha\"]");
    }

    // ---- MCP ----

    private String mcpCall(Principal p, String json) {
        return RequestContext.callAs(p, () -> mcp.handleMessage(json));
    }

    private static Principal principal(boolean seesPrivate, boolean admin, boolean readOnly, Set<String> repos) {
        return new Principal("t", seesPrivate, admin, readOnly, repos);
    }

    private static String callTool(String name, String args) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + name
                + "\",\"arguments\":" + args + "}}";
    }

    @Test
    void mcpListSearchAndFreshnessAreScoped() {
        Principal listed = principal(true, false, false, Set.of("alpha", "secret"));
        String repos = mcpCall(listed, callTool("list_repos", "{}"));
        assertThat(repos).contains("alpha", "secret").doesNotContain("beta");
        assertThat(mcpCall(listed, callTool("search_code", "{\"query\":\"BetaThing\"}"))).doesNotContain("BetaThing.java");
        assertThat(mcpCall(listed, callTool("get_index_status", "{\"repo\":\"beta\"}"))).contains("Repository not found");
        assertThat(mcpCall(listed, callTool("get_index_status", "{\"repo\":\"alpha\"}"))).contains("\\\"repoId\\\":\\\"alpha\\\"");
        assertThat(mcpCall(Principal.LOCAL, callTool("list_repos", "{}"))).contains("beta");
    }

    @Test
    void readOnlyCallerHasNoMutatingToolsAndCannotCallThem() throws Exception {
        Principal ro = principal(true, true, true, null);
        String list = mcpCall(ro, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        List<String> names = mapper.readTree(list).path("result").path("tools").findValuesAsText("name");
        assertThat(names).contains("search_code", "list_repos", "get_index_status")
                .doesNotContain("reindex_repo", "add_repo", "remove_repo", "start_watching", "stop_watching",
                        "refresh_repo", "submit_concepts", "claim_concept_work");

        String reindex = mcpCall(ro, callTool("reindex_repo", "{\"repo_id\":\"alpha\"}"));
        assertThat(reindex).contains("read-only");
        assertThat(mcpCall(ro, callTool("remove_repo", "{\"repo_id\":\"alpha\"}"))).contains("read-only");
        org.mockito.Mockito.verify(mgmt, org.mockito.Mockito.never()).reindexRepo(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(mgmt, org.mockito.Mockito.never()).reindexRepo(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());
        org.mockito.Mockito.verify(mgmt, org.mockito.Mockito.never()).removeRepo(org.mockito.ArgumentMatchers.anyString());

        // a writable caller still sees them
        String all = mcpCall(Principal.LOCAL, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        assertThat(mapper.readTree(all).path("result").path("tools").findValuesAsText("name")).contains("add_repo");
        org.mockito.Mockito.when(mgmt.reindexRepo("alpha", true)).thenReturn(true);
        assertThat(mcpCall(Principal.LOCAL, callTool("reindex_repo", "{\"repo_id\":\"alpha\",\"full\":true}")))
                .contains("Reindexing started");
        org.mockito.Mockito.verify(mgmt).reindexRepo("alpha", true);
    }

    @Test
    void threeArgPrincipalBehavesAsBefore() {
        Principal p = new Principal("x", true, true);
        assertThat(p.readOnly()).isFalse();
        assertThat(p.allowedRepos()).isNull();
        assertThat(p.allowsRepo("anything")).isTrue();
        assertThat(Principal.LOCAL.admin()).isTrue();
        assertThat(new Principal("y", true, true, true, null).admin()).isFalse();   // read-only is never admin
    }

    @Test
    void allowListAppliesToQueriesThroughTheScopedService() {
        ScopedGraphService scoped = new ScopedGraphService(raw);
        Principal listed = principal(true, false, false, Set.of("alpha"));
        List<Repository> repos = RequestContext.callAs(listed, scoped::listRepositories);
        assertThat(repos).extracting(Repository::getId).containsExactly("alpha");
        SearchQuery q = new SearchQuery();
        q.setLimit(500);
        assertThat(RequestContext.callAs(listed, () -> scoped.search(q))).isNotEmpty()
                .allMatch(e -> e.getRepoId().equals("alpha"));
    }

    // ---- helpers ----

    private void index(String id, Visibility v, String source) throws IOException {
        Path dir = tmp.resolve(id);
        Files.createDirectories(dir);
        String cls = source.replaceAll(".*class (\\w+).*", "$1");
        Files.writeString(dir.resolve(cls + ".java"), source);
        RepoConfig rc = new RepoConfig();
        rc.setId(id);
        rc.setPath(dir.toString());
        raw.indexRepository(rc);
        Repository repo = raw.getRepository(id).orElseThrow();
        repo.setVisibility(v);
        raw.saveRepository(repo);
    }

    private List<String> repoIds(String token) throws IOException {
        return mapper.readTree(body("/api/repos", token)).findValuesAsText("id");
    }

    private List<String> searchNames(String token, String extra) throws IOException {
        return mapper.readTree(body("/api/search?limit=100" + extra, token)).path("items").findValuesAsText("name");
    }

    private String firstId(String token, String name) throws IOException {
        for (JsonNode n : mapper.readTree(body("/api/search?limit=100&q=" + name, token)).path("items")) {
            if (name.equals(n.path("name").asText())) return n.path("id").asText();
        }
        throw new AssertionError("no " + name);
    }

    private String body(String path, String token) throws IOException {
        try (Response r = call("GET", path, token)) {
            assertThat(r.code()).as(path).isEqualTo(200);
            return r.body().string();
        }
    }

    private int status(String method, String path, String token) throws IOException {
        try (Response r = call(method, path, token)) {
            return r.code();
        }
    }

    private Response call(String method, String path, String token) throws IOException {
        Request.Builder b = new Request.Builder().url(base + path).header("Authorization", "Bearer " + token);
        b.method(method, method.equals("GET") || method.equals("DELETE") ? null : RequestBody.create(new byte[0]));
        return http.newCall(b.build()).execute();
    }
}
