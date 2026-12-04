package com.codegraph.mcp.tools;

import com.codegraph.core.stats.delivery.DeliveryQueryParsing;
import com.codegraph.core.stats.delivery.DeliveryRepoStats;
import com.codegraph.core.stats.delivery.DeliveryRollup;
import com.codegraph.core.stats.delivery.DeliveryStatsService;
import com.codegraph.mcp.McpTool;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Delivery stats for agents: lines changed and PRs merged over a period, per repo and
 * rolled up, compared with an industry-median engineer. Returns the same JSON shape as
 * {@code GET /api/stats/delivery}, so "how much changed in X last month, and what is
 * that in engineers" can be answered directly from the result.
 */
public final class DeliveryStatsTools {

    private DeliveryStatsTools() {}

    public static class DeliveryStats implements McpTool {
        private final DeliveryStatsService delivery;
        private final Predicate<String> visible;

        public DeliveryStats(DeliveryStatsService delivery, Predicate<String> visible) {
            this.delivery = delivery;
            this.visible = visible;
        }

        @Override public String getName() { return "delivery_stats"; }

        @Override
        public String getDescription() {
            return "Lines of code changed and pull requests merged over a period, per repo and totalled, "
                    + "compared with an industry-median engineer (configurable baselines: default 2 merged "
                    + "PRs/week, ~100 lines changed/week). With repo: that repo only. Without: every repo you "
                    + "can see, with a per-repo breakdown. Reports which method counted PRs (GitHub API or "
                    + "merge-commit subjects) and both the raw and filtered (generated/vendored files excluded) "
                    + "line counts. Example: how much changed in acme/widgets last month, and what is that in engineers.";
        }

        @Override
        public Map<String, Object> getInputSchema() {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("repo", prop("string", "One repository id. Omit for every repo you can see."));
            props.put("from", prop("string", "Period start, ISO-8601 (2026-01-01 or 2026-01-01T00:00:00Z). Default: 90 days before 'to'."));
            props.put("to", prop("string", "Period end, ISO-8601. Default: now."));
            props.put("bucket", prop("string", "Timeline granularity: day, week or month (default week)."));
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("type", "object");
            s.put("properties", props);
            s.put("required", List.of());
            return s;
        }

        @Override
        public Object execute(Map<String, Object> args) {
            var query = DeliveryQueryParsing.parse(str(args, "repo"), str(args, "from"), str(args, "to"),
                    str(args, "bucket"), Instant.now());
            try {
                return view(delivery.rollup(query, visible));
            } catch (IllegalArgumentException e) {
                return e.getMessage();
            }
        }

        static Map<String, Object> view(DeliveryRollup r) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("query", r.query());
            out.put("lines", r.lines());
            out.put("prsMerged", r.prsMerged());
            out.put("commits", r.commits());
            out.put("activeAuthorEmails", r.activeAuthorEmails());
            out.put("activeAuthors", r.activeAuthors());
            out.put("buckets", r.buckets());
            out.put("byPrs", r.byPrs());
            out.put("byLines", r.byLines());
            out.put("githubReportedLines", r.githubReportedLines());
            out.put("byRepo", r.byRepo().stream().map(DeliveryStats::repoView).toList());
            out.put("reposSkipped", r.reposSkipped());
            return out;
        }

        static Map<String, Object> repoView(DeliveryRepoStats s) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("repoId", s.repoId());
            out.put("branch", s.branch());
            out.put("lines", s.lines());
            out.put("prsMerged", s.prsMerged());
            out.put("prCountingMethod", s.prCountingMethod());
            out.put("githubReportedLines", s.githubReportedLines());
            out.put("commits", s.commits());
            out.put("activeAuthorEmails", s.activeAuthorEmails());
            out.put("activeAuthors", s.activeAuthors());
            out.put("buckets", s.buckets());
            return out;
        }

        private static Map<String, Object> prop(String type, String description) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("type", type);
            p.put("description", description);
            return p;
        }

        private static String str(Map<String, Object> args, String key) {
            Object v = args.get(key);
            return v == null || v.toString().isBlank() ? null : v.toString();
        }
    }
}
