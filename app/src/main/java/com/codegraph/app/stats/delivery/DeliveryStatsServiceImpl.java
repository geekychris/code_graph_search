package com.codegraph.app.stats.delivery;

import com.codegraph.app.portfolio.GitHubClient;
import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.stats.delivery.Bucket;
import com.codegraph.core.stats.delivery.Bucketer;
import com.codegraph.core.stats.delivery.DeliveryBucket;
import com.codegraph.core.stats.delivery.DeliveryQuery;
import com.codegraph.core.stats.delivery.DeliveryRepoStats;
import com.codegraph.core.stats.delivery.DeliveryRollup;
import com.codegraph.core.stats.delivery.DeliveryStatsService;
import com.codegraph.core.stats.delivery.EngineerBaseline;
import com.codegraph.core.stats.delivery.EngineerComparison;
import com.codegraph.core.stats.delivery.LineChangeSummary;
import com.codegraph.core.stats.delivery.LineCounts;
import com.codegraph.core.stats.delivery.NumstatParser;
import com.codegraph.indexer.IndexerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Delivery stats computed from each repo's git history (and, when a GitHub token is
 * configured, the GitHub API for PR counts). Results are cached in memory per
 * {@code (repo, from, to, bucket)}, evicted by {@link #onRepoIndexed} the same way
 * {@code StatsServiceImpl} and {@code DependencyService} react to a reindex.
 */
public class DeliveryStatsServiceImpl implements DeliveryStatsService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryStatsServiceImpl.class);

    private final IndexerService indexer;
    private final GitMirror git;
    private final GitHubClient github; // null: no token configured, always use the merge-commit fallback
    private final AppConfig.DeliveryConfig config;
    private final ConcurrentHashMap<CacheKey, DeliveryRepoStats> cache = new ConcurrentHashMap<>();

    private record CacheKey(String repoId, Instant from, Instant to, Bucket bucket) {}

    public DeliveryStatsServiceImpl(IndexerService indexer, GitMirror git, GitHubClient github, AppConfig.DeliveryConfig config) {
        this.indexer = indexer;
        this.git = git;
        this.github = github;
        this.config = config;
    }

    /** Index listener: a repo's delivery stats depend on its git history, so a reindex (new commits) invalidates its cache entries. */
    public void onRepoIndexed(String repoId) {
        cache.keySet().removeIf(k -> k.repoId().equals(repoId));
    }

    @Override
    public DeliveryRollup rollup(DeliveryQuery query, Predicate<String> visible) {
        List<Repository> candidates;
        List<DeliveryRollup.RepoSkipped> skipped = new ArrayList<>();
        if (query.repoId() != null) {
            Optional<Repository> r = indexer.getRepository(query.repoId()).filter(repo -> visible.test(repo.getId()));
            candidates = r.map(List::of).orElse(List.of());
            if (candidates.isEmpty()) skipped.add(new DeliveryRollup.RepoSkipped(query.repoId(), "unknown repository, or not visible"));
        } else {
            candidates = indexer.listRepositories().stream().filter(r -> visible.test(r.getId())).toList();
        }

        List<DeliveryRepoStats> byRepo = new ArrayList<>();
        for (Repository r : candidates) {
            try {
                DeliveryRepoStats s = statsFor(r, query);
                if (s == null) skipped.add(new DeliveryRollup.RepoSkipped(r.getId(), "no usable git checkout"));
                else byRepo.add(s);
            } catch (IOException e) {
                log.warn("Delivery stats failed for {}: {}", r.getId(), e.getMessage());
                skipped.add(new DeliveryRollup.RepoSkipped(r.getId(), "git log failed: " + e.getMessage()));
            }
        }

        LineChangeSummary totalLines = LineChangeSummary.ZERO;
        long totalPrs = 0, totalCommits = 0;
        TreeSet<String> authors = new TreeSet<>();
        List<DeliveryBucket> aggregated = null;
        LineCounts totalGithubLines = LineCounts.ZERO;
        boolean allGithubApi = !byRepo.isEmpty();
        for (DeliveryRepoStats s : byRepo) {
            totalLines = totalLines.add(s.lines());
            totalPrs += s.prsMerged();
            totalCommits += s.commits();
            if (s.activeAuthorEmails() != null) authors.addAll(s.activeAuthorEmails());
            aggregated = mergeBuckets(aggregated, s.buckets());
            if (s.githubReportedLines() != null) totalGithubLines = totalGithubLines.add(s.githubReportedLines());
            else allGithubApi = false;
        }
        if (aggregated == null) {
            aggregated = Bucketer.ranges(query.from(), query.to(), query.bucket()).stream()
                    .map(r -> DeliveryBucket.empty(r.start(), r.end())).toList();
        }

        double weeks = Bucketer.fractionalWeeks(query.from(), query.to());
        EngineerComparison byPrs = EngineerBaseline.compare(
                totalPrs, config.getBaselinePrsPerWeek(), weeks, config.getBaselinePrsSource());
        EngineerComparison byLines = EngineerBaseline.compare(
                totalLines.filtered().total(), config.getBaselineLinesPerWeek(), weeks, config.getBaselineLinesSource());

        return new DeliveryRollup(query, totalLines, totalPrs, totalCommits, List.copyOf(authors),
                aggregated, byPrs, byLines, allGithubApi ? totalGithubLines : null, byRepo, skipped);
    }

    private static List<DeliveryBucket> mergeBuckets(List<DeliveryBucket> acc, List<DeliveryBucket> add) {
        if (acc == null) return new ArrayList<>(add);
        List<DeliveryBucket> out = new ArrayList<>(acc.size());
        for (int i = 0; i < acc.size(); i++) {
            DeliveryBucket a = acc.get(i), b = add.get(i);
            out.add(new DeliveryBucket(a.start(), a.end(), a.lines().add(b.lines()), a.prsMerged() + b.prsMerged(), a.commits() + b.commits()));
        }
        return out;
    }

    private DeliveryRepoStats statsFor(Repository r, DeliveryQuery query) throws IOException {
        if (r.getRootPath() == null) return null;
        Path dir = Path.of(r.getRootPath());
        if (!git.isGitRepo(dir)) return null;

        CacheKey key = new CacheKey(r.getId(), query.from(), query.to(), query.bucket());
        DeliveryRepoStats cached = cache.get(key);
        if (cached != null) return cached;

        String ref = r.getDefaultBranch() != null && !r.getDefaultBranch().isBlank() ? r.getDefaultBranch() : null;
        DeliveryGitScanner.LinesResult lr = DeliveryGitScanner.scan(git, dir, ref, query.from(), query.to(), query.bucket());
        PrCounter.Result prResult = countPrs(r, dir, ref, query);

        long[] prsPerBucket = new long[lr.buckets().size()];
        for (Instant mergedAt : prResult.mergedAt()) {
            int idx = Bucketer.indexOf(lr.ranges(), mergedAt);
            if (idx >= 0) prsPerBucket[idx]++;
        }
        List<DeliveryBucket> buckets = new ArrayList<>();
        for (int i = 0; i < lr.buckets().size(); i++) {
            DeliveryBucket b = lr.buckets().get(i);
            buckets.add(new DeliveryBucket(b.start(), b.end(), b.lines(), prsPerBucket[i], b.commits()));
        }

        DeliveryRepoStats stats = new DeliveryRepoStats(r.getId(), ref == null ? "HEAD" : ref, lr.lines(),
                prResult.count(), prResult.method(), prResult.githubLines(), lr.commits(), lr.activeAuthorEmails(), buckets);
        cache.put(key, stats);
        return stats;
    }

    private PrCounter.Result countPrs(Repository r, Path dir, String ref, DeliveryQuery query) throws IOException {
        if (github != null) {
            Optional<GitHubClient.OwnerRepo> ownerRepo = GitHubClient.parseOwnerRepo(r.getGitUrl());
            if (ownerRepo.isPresent()) {
                try {
                    List<GitHubClient.PullRequestSummary> prs = github.listMergedPulls(
                            ownerRepo.get().owner(), ownerRepo.get().repo(), ref, query.from(), query.to());
                    return PrCounter.viaGithubApi(prs);
                } catch (IOException e) {
                    log.warn("GitHub PR count failed for {}, falling back to merge-commits: {}", r.getId(), e.getMessage());
                }
            }
        }
        String mergeLog = git.mergeCommitLog(dir, ref, query.from(), query.to());
        return PrCounter.viaMergeCommits(NumstatParser.parse(mergeLog));
    }
}
