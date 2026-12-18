package com.codegraph.mcp.tools;

import com.codegraph.core.model.Repository;
import com.codegraph.core.service.GraphService;
import com.codegraph.core.service.IndexFreshness;
import com.codegraph.core.service.IndexManagementService;
import com.codegraph.core.service.PortfolioControl;
import com.codegraph.mcp.McpTool;

import java.time.Instant;
import java.util.*;
import java.util.function.Predicate;

/**
 * MCP tools for managing the code index: reindexing repos, adding/removing repos,
 * controlling file watching, and viewing recent file changes.
 */
public class IndexManagementTools {

    // -------------------------------------------------------------------------
    // reindex_repo
    // -------------------------------------------------------------------------

    public static class ReindexRepo implements McpTool {
        private final IndexManagementService mgmt;
        public ReindexRepo(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "reindex_repo"; }

        @Override
        public String getDescription() {
            return "Re-index a repository. By default only the files changed since the indexed commit are "
                    + "re-parsed; pass full=true to re-parse every file (after modifying parser config, or "
                    + "if the index looks wrong). The operation runs asynchronously — use get_index_status "
                    + "or list_repos to check progress.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();
            Map<String, Object> repoId = new LinkedHashMap<>();
            repoId.put("type", "string");
            repoId.put("description", "The repository ID to reindex.");
            props.put("repo_id", repoId);
            props.put("full", Map.of("type", "boolean", "default", false,
                    "description", "Re-parse every file instead of only the changed ones."));
            schema.put("properties", props);
            schema.put("required", List.of("repo_id"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String repoId = (String) args.get("repo_id");
            if (repoId == null || repoId.isBlank()) return "Error: repo_id is required";
            boolean full = Boolean.parseBoolean(String.valueOf(args.getOrDefault("full", false)));
            boolean started = mgmt.reindexRepo(repoId, full);
            if (started) {
                return "Reindexing started for repo: " + repoId + "\nUse list_repos to check progress.";
            } else {
                return "Repository not found: " + repoId;
            }
        }
    }

    // -------------------------------------------------------------------------
    // get_index_freshness / refresh_repo
    // -------------------------------------------------------------------------

    private static Map<String, Object> repoIdSchema(String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("repo_id", Map.of("type", "string", "description", description)));
        schema.put("required", List.of("repo_id"));
        return schema;
    }

    public static class GetIndexFreshness implements McpTool {
        private final GraphService graph;
        private final PortfolioControl portfolio;
        private final Predicate<String> visible;
        public GetIndexFreshness(GraphService graph, PortfolioControl portfolio, Predicate<String> visible) {
            this.graph = graph;
            this.portfolio = portfolio;
            this.visible = visible;
        }

        @Override public String getName() { return "get_index_freshness"; }

        @Override
        public String getDescription() {
            return "Report how fresh a repository's index is: the commit it reflects, when it was last indexed, "
                    + "and a state (fresh, indexing, error, never-indexed). Check this before relying on search "
                    + "results; if the state is 'indexing' the index is stale and a re-index is on its way.";
        }

        @Override
        public Map<String, Object> getInputSchema() { return repoIdSchema("The repository ID."); }

        @Override
        public Object execute(Map<String, Object> args) {
            String repoId = (String) args.get("repo_id");
            if (repoId == null || repoId.isBlank()) return "Error: repo_id is required";
            Optional<Repository> repo = visible.test(repoId) ? graph.getRepository(repoId) : Optional.empty();
            if (repo.isEmpty()) return "Repository not found: " + repoId;
            return IndexFreshness.of(repo.get(), portfolio.jobState(repoId), Instant.now());
        }
    }

    /**
     * get_index_status: the REST {@code /api/index/status} answer as a tool. Takes the graph as
     * seen by the caller, so hidden or out-of-scope repos are "not found".
     */
    public static class GetIndexStatus implements McpTool {
        private final GraphService graph;
        private final java.util.function.Supplier<PortfolioControl> portfolio;
        public GetIndexStatus(GraphService graph, java.util.function.Supplier<PortfolioControl> portfolio) {
            this.graph = graph;
            this.portfolio = portfolio;
        }

        @Override public String getName() { return "get_index_status"; }

        @Override
        public String getDescription() {
            return "Freshness of a repository's index: indexedCommit, lagSeconds (how long it has been behind a "
                    + "known push; 0 when current), lastError, state (fresh, indexing, error, never-indexed) and, "
                    + "when you pass a commit, commitIndexed (is that commit covered by the index). Call this "
                    + "before trusting search results for the commit you are working on; if it is not indexed, "
                    + "query with branch or commit to get an overlay of your changes instead.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("repo", Map.of("type", "string", "description", "The repository ID."));
            props.put("commit", Map.of("type", "string", "description", "Optional commit sha to check against the index."));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            schema.put("required", List.of("repo"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) {
            Object r = args.containsKey("repo") ? args.get("repo") : args.get("repo_id");
            String repoId = r == null ? null : r.toString();
            if (repoId == null || repoId.isBlank()) return "Error: repo is required";
            Optional<Repository> repo = graph.getRepository(repoId);
            if (repo.isEmpty()) return "Repository not found: " + repoId;
            Object commit = args.get("commit");
            return IndexFreshness.forRepo(repo.get(), portfolio.get(), commit == null ? null : commit.toString(), Instant.now());
        }
    }

    public static class RefreshRepo implements McpTool {
        private final PortfolioControl portfolio;
        private final Predicate<String> visible;
        public RefreshRepo(PortfolioControl portfolio, Predicate<String> visible) {
            this.portfolio = portfolio;
            this.visible = visible;
        }

        @Override public String getName() { return "refresh_repo"; }

        @Override
        public String getDescription() {
            return "Fetch a GitHub-tracked repository and incrementally re-index the files changed since the "
                    + "indexed commit. Bursts of requests are coalesced. Runs asynchronously; poll "
                    + "get_index_freshness. Needs an admin token.";
        }

        @Override
        public Map<String, Object> getInputSchema() { return repoIdSchema("The repository ID to refresh."); }

        @Override
        public Object execute(Map<String, Object> args) {
            String repoId = (String) args.get("repo_id");
            if (repoId == null || repoId.isBlank()) return "Error: repo_id is required";
            if (!visible.test(repoId) || !portfolio.enqueueDebounced(repoId)) return "Repository not found: " + repoId;
            return "Refresh queued for repo: " + repoId + " (state: " + portfolio.jobState(repoId) + ")";
        }
    }

    // -------------------------------------------------------------------------
    // add_repo
    // -------------------------------------------------------------------------

    public static class AddRepo implements McpTool {
        private final IndexManagementService mgmt;
        public AddRepo(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "add_repo"; }

        @Override
        public String getDescription() {
            return "Add a new repository to the code graph and start indexing it. Provide the absolute "
                    + "path to the repository root directory. The repo will be indexed asynchronously and "
                    + "automatically watched for file changes (if watching is enabled).";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();

            Map<String, Object> id = new LinkedHashMap<>();
            id.put("type", "string");
            id.put("description", "Unique ID for the repository (e.g. 'my-project').");
            props.put("id", id);

            Map<String, Object> name = new LinkedHashMap<>();
            name.put("type", "string");
            name.put("description", "Display name for the repository.");
            props.put("name", name);

            Map<String, Object> path = new LinkedHashMap<>();
            path.put("type", "string");
            path.put("description", "Absolute path to the repository root directory.");
            props.put("path", path);

            schema.put("properties", props);
            schema.put("required", List.of("id", "path"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String id = (String) args.get("id");
            String name = (String) args.getOrDefault("name", id);
            String path = (String) args.get("path");
            if (id == null || path == null) return "Error: 'id' and 'path' are required";

            boolean added = mgmt.addRepo(id, name, path);
            if (added) {
                return "Repository '" + id + "' added and indexing started.\n"
                        + "Path: " + path + "\n"
                        + "Use list_repos to check indexing progress.";
            } else {
                return "Failed to add repository. The path may not exist or is not a directory: " + path;
            }
        }
    }

    // -------------------------------------------------------------------------
    // remove_repo
    // -------------------------------------------------------------------------

    public static class RemoveRepo implements McpTool {
        private final IndexManagementService mgmt;
        public RemoveRepo(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "remove_repo"; }

        @Override
        public String getDescription() {
            return "Remove a repository from the code graph. This deletes all indexed elements, edges, "
                    + "and search data for the repo. The repository will also be unregistered from file watching. "
                    + "This action cannot be undone — use add_repo to re-add and reindex.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();
            Map<String, Object> repoId = new LinkedHashMap<>();
            repoId.put("type", "string");
            repoId.put("description", "The repository ID to remove.");
            props.put("repo_id", repoId);
            schema.put("properties", props);
            schema.put("required", List.of("repo_id"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String repoId = (String) args.get("repo_id");
            if (repoId == null) return "Error: repo_id is required";
            boolean removed = mgmt.removeRepo(repoId);
            return removed
                    ? "Repository '" + repoId + "' removed. All indexed data deleted."
                    : "Repository not found: " + repoId;
        }
    }

    // -------------------------------------------------------------------------
    // get_watch_status
    // -------------------------------------------------------------------------

    public static class GetWatchStatus implements McpTool {
        private final IndexManagementService mgmt;
        public GetWatchStatus(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "get_watch_status"; }

        @Override
        public String getDescription() {
            return "Get the status of the file watcher — whether it's running, which repos are being "
                    + "watched, and how many directories are monitored. On macOS, uses native FSEvents "
                    + "for efficient change detection.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", new LinkedHashMap<>());
            schema.put("required", List.of());
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            StringBuilder sb = new StringBuilder("## File Watcher Status\n\n");
            sb.append("- **Running:** ").append(mgmt.isWatching() ? "Yes" : "No").append("\n");
            sb.append("- **Watched directories:** ").append(mgmt.getWatchedDirectoryCount()).append("\n");

            Set<String> watchedRepos = mgmt.getWatchedRepoIds();
            sb.append("- **Watched repositories:** ").append(watchedRepos.size()).append("\n");
            for (String id : watchedRepos) {
                sb.append("  - ").append(id).append("\n");
            }
            return sb.toString();
        }
    }

    // -------------------------------------------------------------------------
    // list_recent_changes
    // -------------------------------------------------------------------------

    public static class ListRecentChanges implements McpTool {
        private final IndexManagementService mgmt;
        public ListRecentChanges(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "list_recent_changes"; }

        @Override
        public String getDescription() {
            return "List recently changed files detected by the file watcher. Shows which files were "
                    + "modified or deleted, with timestamps. Useful for understanding what changed "
                    + "recently and verifying that the watcher is picking up changes. Optionally filter "
                    + "by repository ID.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();

            Map<String, Object> repoId = new LinkedHashMap<>();
            repoId.put("type", "string");
            repoId.put("description", "Optional repository ID to filter changes by.");
            props.put("repo_id", repoId);

            Map<String, Object> limit = new LinkedHashMap<>();
            limit.put("type", "integer");
            limit.put("description", "Maximum number of changes to return (default 50).");
            limit.put("default", 50);
            props.put("limit", limit);

            schema.put("properties", props);
            schema.put("required", List.of());
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String repoId = (String) args.get("repo_id");
            int limit = ((Number) args.getOrDefault("limit", 50)).intValue();

            List<IndexManagementService.FileChange> changes = repoId != null
                    ? mgmt.getRecentChanges(repoId, limit)
                    : mgmt.getRecentChanges(limit);

            if (changes.isEmpty()) {
                return "No recent file changes recorded."
                        + (mgmt.isWatching() ? "" : "\n\nNote: File watcher is not currently running.");
            }

            StringBuilder sb = new StringBuilder("## Recent File Changes");
            if (repoId != null) sb.append(" (repo: ").append(repoId).append(")");
            sb.append(" — ").append(changes.size()).append(" event(s)\n\n");

            for (IndexManagementService.FileChange change : changes) {
                String icon = change.changeType().equals("DELETED") ? "[DEL]" : "[MOD]";
                sb.append("- ").append(icon).append(" ");
                if (repoId == null) sb.append("[").append(change.repoId()).append("] ");
                sb.append(change.filePath());
                sb.append(" — ").append(change.timestamp()).append("\n");
            }
            return sb.toString();
        }
    }

    // -------------------------------------------------------------------------
    // start_watching / stop_watching
    // -------------------------------------------------------------------------

    public static class StartWatching implements McpTool {
        private final IndexManagementService mgmt;
        public StartWatching(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "start_watching"; }

        @Override
        public String getDescription() {
            return "Start watching a repository for file changes. When files are created, modified, or "
                    + "deleted, the index is automatically updated. Changes are debounced to avoid "
                    + "excessive reindexing during rapid edits.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();
            Map<String, Object> repoId = new LinkedHashMap<>();
            repoId.put("type", "string");
            repoId.put("description", "The repository ID to start watching.");
            props.put("repo_id", repoId);
            schema.put("properties", props);
            schema.put("required", List.of("repo_id"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String repoId = (String) args.get("repo_id");
            if (repoId == null) return "Error: repo_id is required";
            boolean started = mgmt.startWatching(repoId);
            return started
                    ? "Now watching repo '" + repoId + "' for file changes."
                    : "Failed to start watching. Repository may not exist: " + repoId;
        }
    }

    public static class StopWatching implements McpTool {
        private final IndexManagementService mgmt;
        public StopWatching(IndexManagementService mgmt) { this.mgmt = mgmt; }

        @Override public String getName() { return "stop_watching"; }

        @Override
        public String getDescription() {
            return "Stop watching a repository for file changes. The existing index data is preserved — "
                    + "only automatic updates stop. Use start_watching to resume.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();
            Map<String, Object> repoId = new LinkedHashMap<>();
            repoId.put("type", "string");
            repoId.put("description", "The repository ID to stop watching.");
            props.put("repo_id", repoId);
            schema.put("properties", props);
            schema.put("required", List.of("repo_id"));
            return schema;
        }

        @Override
        public Object execute(Map<String, Object> args) throws Exception {
            String repoId = (String) args.get("repo_id");
            if (repoId == null) return "Error: repo_id is required";
            mgmt.stopWatching(repoId);
            return "Stopped watching repo '" + repoId + "'. Index data preserved.";
        }
    }
}
