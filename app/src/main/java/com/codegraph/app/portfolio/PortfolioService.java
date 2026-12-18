package com.codegraph.app.portfolio;

import com.codegraph.core.config.AppConfig;
import com.codegraph.core.config.RepoConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.model.Visibility;
import com.codegraph.core.service.PortfolioControl;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * Keeps the index in step with every repository the configured GitHub owners have.
 *
 * <p>A sync lists the owners' repos, records each one (visibility, URLs, default branch,
 * last push) in the registry, and queues an index job for any repo that is new, has been
 * pushed since it was indexed, or failed last time. A job fetches the repo's checkout and
 * re-indexes only the files changed since the indexed commit, falling back to a full
 * index when there is no usable previous commit.
 *
 * <p>Syncs run at startup, every {@code syncIntervalMinutes}, on demand, and per repo
 * from GitHub push webhooks.
 */
public class PortfolioService implements PortfolioControl {

    private static final Logger log = LoggerFactory.getLogger(PortfolioService.class);
    public static final String SOURCE_GITHUB = "github";

    private final AppConfig.PortfolioConfig config;
    private final IndexerService indexer;
    private final ParserRegistry parsers;
    private final RepoLister lister;
    private final GitMirror mirror;
    private final List<String> defaultExcludes = new RepoConfig().getExcludePatterns();
    private final ObjectMapper mapper = new ObjectMapper();

    private final ExecutorService jobs;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "portfolio-sync");
        t.setDaemon(true);
        return t;
    });

    /** Separate from the sync scheduler, which can be busy for minutes in a large sync. */
    private final ScheduledExecutorService debouncer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "portfolio-debounce");
        t.setDaemon(true);
        return t;
    });
    private record Pending(ScheduledFuture<?> timer, long firstAtNanos) {}
    /** Repos waiting out the debounce quiet period. */
    private final Map<String, Pending> debouncing = new HashMap<>();

    /** Repos with a job queued or running; a second request while running re-runs once after. */
    private final ConcurrentHashMap<String, Boolean> inFlight = new ConcurrentHashMap<>();
    /** Repos whose next index job re-parses every file, whatever the commit. */
    private final Set<String> forceFull = ConcurrentHashMap.newKeySet();
    /** When each repo was first seen to be behind a push (cleared when an index job catches up). */
    private final ConcurrentHashMap<String, Instant> behindSince = new ConcurrentHashMap<>();
    /** Newest commit announced by a push webhook, per repo. */
    private final ConcurrentHashMap<String, String> remoteHeads = new ConcurrentHashMap<>();

    /**
     * Bump when a parser's output changes, so already-indexed repos are re-parsed.
     * Adding or removing a parser changes the signature by itself.
     */
    static final int PARSER_REVISION = 1;
    static final String PARSERS_FACT = "parsers";
    /** Latest push time seen from GitHub per repo, applied once the repo is indexed. */
    private final ConcurrentHashMap<String, Optional<Instant>> pendingPush = new ConcurrentHashMap<>();
    private volatile SyncReport lastSync;
    /** Counts each repo at its indexed commit (null: no stats). */
    private volatile com.codegraph.app.stats.StatsServiceImpl stats;

    public void setStats(com.codegraph.app.stats.StatsServiceImpl stats) {
        this.stats = stats;
    }

    /** What one sync found and did. */
    public record SyncReport(Instant at, int listed, int tracked, int queued, int skipped, List<String> errors) {}

    public PortfolioService(AppConfig.PortfolioConfig config, IndexerService indexer, ParserRegistry parsers,
                            RepoLister lister, GitMirror mirror) {
        this.config = config;
        this.indexer = indexer;
        this.parsers = parsers;
        this.lister = lister;
        this.mirror = mirror;
        this.jobs = Executors.newFixedThreadPool(Math.max(1, config.getConcurrency()), r -> {
            Thread t = new Thread(r, "portfolio-index");
            t.setDaemon(true);
            return t;
        });
    }

    /** Builds the service from config, reading the GitHub token from the configured environment variable. */
    public static PortfolioService fromConfig(AppConfig.PortfolioConfig config, IndexerService indexer,
                                              ParserRegistry parsers) {
        String token = System.getenv(config.getGithubTokenEnv());
        if (token == null || token.isBlank()) {
            log.warn("{} is not set: only public repositories will be synced", config.getGithubTokenEnv());
            token = null;
        }
        GitHubClient github = new GitHubClient(config.getGithubApiUrl(), token);
        GitMirror mirror = new GitMirror(Path.of(config.getMirrorDir()).toAbsolutePath(), token,
                config.getGitTimeoutSeconds());
        return new PortfolioService(config, indexer, parsers, github, mirror);
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    public void start() {
        int minutes = Math.max(1, config.getSyncIntervalMinutes());
        scheduler.scheduleWithFixedDelay(this::syncAllQuietly, 0, minutes, TimeUnit.MINUTES);
        log.info("Portfolio sync every {} min for owners {}", minutes, config.getOwners());
    }

    public void stop() {
        scheduler.shutdownNow();
        debouncer.shutdownNow();
        jobs.shutdownNow();
    }

    private void syncAllQuietly() {
        try {
            syncAll();
        } catch (Exception e) {
            log.error("Portfolio sync failed: {}", e.getMessage(), e);
        }
    }

    // -------------------------------------------------------------------------
    // Sync
    // -------------------------------------------------------------------------

    /** Lists every owner's repos, updates the registry and queues index jobs. */
    public synchronized SyncReport syncAll() {
        int listed = 0, tracked = 0, queued = 0, skipped = 0;
        List<String> errors = new ArrayList<>();
        for (String owner : config.getOwners()) {
            List<RepoLister.RemoteRepo> remote;
            try {
                remote = lister.listRepos(owner);
            } catch (Exception e) {
                errors.add(owner + ": " + e.getMessage());
                log.error("Cannot list repos for {}: {}", owner, e.getMessage());
                continue;
            }
            listed += remote.size();
            for (RepoLister.RemoteRepo r : remote) {
                if (!wanted(r)) {
                    skipped++;
                    continue;
                }
                tracked++;
                Repository repo = record(owner, r);
                if (needsIndexing(repo, r)) {
                    if (repo.getIndexedCommit() != null) behindSince.putIfAbsent(repo.getId(), Instant.now());
                    if (enqueue(repo.getId())) queued++;
                }
            }
        }
        lastSync = new SyncReport(Instant.now(), listed, tracked, queued, skipped, errors);
        log.info("Portfolio sync: {} listed, {} tracked, {} queued, {} skipped{}", listed, tracked, queued, skipped,
                errors.isEmpty() ? "" : ", errors: " + errors);
        return lastSync;
    }

    public SyncReport lastSync() { return lastSync; }

    @Override
    public Object syncNow() { return syncAll(); }

    @Override
    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("owners", config.getOwners());
        m.put("lastSync", lastSync);
        m.put("activeJobs", new TreeSet<>(inFlight.keySet()));
        return m;
    }

    /** Repo ids with a job queued or running. */
    public Set<String> activeJobs() { return Set.copyOf(inFlight.keySet()); }

    private boolean wanted(RepoLister.RemoteRepo r) {
        if (r.fork() && !config.isIncludeForks()) return false;
        if (r.archived() && !config.isIncludeArchived()) return false;
        if (!config.getInclude().isEmpty() && !config.getInclude().contains(r.name())) return false;
        return !config.getExclude().contains(r.name());
    }

    /** Registry id: the bare name for the first owner, {@code owner__name} for any others. */
    String repoId(String owner, String name) {
        boolean primary = config.getOwners().isEmpty() || config.getOwners().get(0).equalsIgnoreCase(owner);
        return primary ? name : owner + "__" + name;
    }

    private Repository record(String owner, RepoLister.RemoteRepo r) {
        String id = repoId(owner, r.name());
        Repository repo = indexer.getRepository(id).orElseGet(() -> {
            Repository fresh = new Repository();
            fresh.setStatus(Repository.IndexingStatus.PENDING);
            return fresh;
        });
        repo.setId(id);
        repo.setName(r.name());
        repo.setSource(SOURCE_GITHUB);
        repo.setVisibility(r.isPrivate() ? Visibility.PRIVATE : Visibility.PUBLIC);
        repo.setGitUrl(r.cloneUrl());
        repo.setHtmlUrl(r.htmlUrl());
        repo.setDefaultBranch(r.defaultBranch());
        repo.setArchived(r.archived());
        repo.setRootPath(mirror.dirFor(id).toString());
        if (r.description() != null) repo.setDescription(r.description());
        // pushedAt is only advanced after a successful index, so it doubles as "indexed as of"
        indexer.saveRepository(repo);
        pendingPush.put(id, Optional.ofNullable(r.pushedAt()));
        return repo;
    }

    /** The parsers in use, so repos indexed with an older set can be re-parsed. */
    String parsersSignature() {
        return PARSER_REVISION + ":" + parsers.getParsers().stream()
                .map(p -> p.getLanguage().name() + "=" + p.getClass().getSimpleName()).sorted()
                .collect(java.util.stream.Collectors.joining(","));
    }

    private boolean parsersChanged(String repoId) {
        return !parsersSignature().equals(indexer.listRepoFacts(PARSERS_FACT).get(repoId));
    }

    private boolean needsIndexing(Repository repo, RepoLister.RemoteRepo r) {
        if (repo.getIndexedCommit() == null) return true;
        if (parsersChanged(repo.getId())) return true;
        if (stats != null && stats.stale(repo.getId(), repo.getIndexedCommit())) return true;
        if (repo.getStatus() == Repository.IndexingStatus.ERROR) return true;
        if (r.pushedAt() == null || repo.getPushedAt() == null) return true;
        return r.pushedAt().isAfter(repo.getPushedAt());
    }

    /** Queues an index job for a tracked repo. Returns false if it is unknown. */
    @Override
    public boolean enqueue(String repoId) {
        return enqueue(repoId, false);
    }

    /** Queues an index job; with {@code full}, every file is re-parsed even if the commit is unchanged. */
    @Override
    public boolean enqueue(String repoId, boolean full) {
        if (indexer.getRepository(repoId).isEmpty()) return false;
        if (full) forceFull.add(repoId);
        Boolean previous = inFlight.putIfAbsent(repoId, Boolean.FALSE);
        if (previous != null) {
            inFlight.put(repoId, Boolean.TRUE);   // running: run once more when it finishes
            return true;
        }
        jobs.submit(() -> runJob(repoId));
        return true;
    }

    /**
     * Queues an index job after a quiet period of {@code reindexDebounceMs}, restarting the
     * wait on each new request but never waiting longer than {@code reindexMaxWaitMs} from the
     * first one. With a debounce of 0 this is {@link #enqueue(String)}.
     */
    @Override
    public boolean enqueueDebounced(String repoId) {
        if (indexer.getRepository(repoId).isEmpty()) return false;
        long quiet = config.getReindexDebounceMs();
        if (quiet <= 0) return enqueue(repoId);
        long maxWait = Math.max(quiet, config.getReindexMaxWaitMs());
        long now = System.nanoTime();
        synchronized (debouncing) {
            Pending old = debouncing.remove(repoId);
            long first = old == null ? now : old.firstAtNanos();
            if (old != null) old.timer().cancel(false);
            long remainingMax = TimeUnit.MILLISECONDS.toNanos(maxWait) - (now - first);
            long delayNanos = Math.max(0, Math.min(TimeUnit.MILLISECONDS.toNanos(quiet), remainingMax));
            ScheduledFuture<?> timer;
            try {
                timer = debouncer.schedule(() -> {
                    synchronized (debouncing) { debouncing.remove(repoId); }
                    enqueue(repoId);
                }, delayNanos, TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException e) {
                return enqueue(repoId);   // shutting down
            }
            debouncing.put(repoId, new Pending(timer, first));
        }
        return true;
    }

    @Override
    public String jobState(String repoId) {
        if (inFlight.containsKey(repoId)) return "running";
        synchronized (debouncing) {
            return debouncing.containsKey(repoId) ? "debouncing" : "idle";
        }
    }

    private void runJob(String repoId) {
        try {
            indexRepo(repoId);
        } catch (Exception e) {
            log.error("Index job for {} failed: {}", repoId, e.getMessage(), e);
            indexer.getRepository(repoId).ifPresent(r -> {
                r.setStatus(Repository.IndexingStatus.ERROR);
                r.setLastError(String.valueOf(e.getMessage()));
                r.setLastErrorAt(Instant.now());
                indexer.saveRepository(r);
            });
            behindSince.putIfAbsent(repoId, Instant.now());
        } finally {
            if (Boolean.TRUE.equals(inFlight.remove(repoId))) {
                enqueue(repoId);
            }
        }
    }

    /** Fetches the repo and brings its index up to the fetched commit. */
    void indexRepo(String repoId) throws Exception {
        Repository repo = indexer.getRepository(repoId).orElseThrow();
        String sha = mirror.sync(repoId, repo.getGitUrl(), repo.getDefaultBranch());
        Path dir = mirror.dirFor(repoId);
        RepoConfig rc = toRepoConfig(repo, dir);

        boolean full = forceFull.remove(repoId) | parsersChanged(repoId);
        if (sha == null) {
            log.info("Repo {} is empty", repoId);
        } else if (full) {
            log.info("Full re-index of {} at {} (requested, or the parsers changed)", repoId, abbrev(sha));
            indexer.indexRepository(rc, parsers);
        } else if (sha.equals(repo.getIndexedCommit())) {
            log.debug("Repo {} already at {}", repoId, sha);
        } else {
            GitMirror.ChangeSet changes = repo.getIndexedCommit() == null ? null
                    : mirror.diff(dir, repo.getIndexedCommit(), sha);
            if (changes == null) {
                log.info("Full index of {} at {}", repoId, abbrev(sha));
                indexer.indexRepository(rc, parsers);
            } else {
                log.info("Incremental index of {} {}..{}: {} changed, {} deleted", repoId,
                        abbrev(repo.getIndexedCommit()), abbrev(sha), changes.changed().size(), changes.deleted().size());
                indexer.indexRepositoryChanges(rc, changes.changed(), changes.deleted(), parsers);
            }
        }

        if (sha != null) indexer.saveRepoFact(repoId, PARSERS_FACT, sha, parsersSignature());
        if (sha != null && stats != null && stats.stale(repoId, sha)) stats.compute(repoId, dir, sha);
        Repository latest = indexer.getRepository(repoId).orElse(repo);
        latest.setIndexedCommit(sha);
        latest.setStatus(Repository.IndexingStatus.READY);
        latest.setLastError(null);
        latest.setLastErrorAt(null);
        Optional<Instant> pushed = pendingPush.remove(repoId);
        if (pushed != null) latest.setPushedAt(pushed.orElse(Instant.now()));
        else if (latest.getPushedAt() == null) latest.setPushedAt(Instant.now());
        indexer.saveRepository(latest);
        // Caught up, unless another request arrived while this job ran (it re-runs once more)
        if (!Boolean.TRUE.equals(inFlight.get(repoId))) {
            behindSince.remove(repoId);
            if (sha != null && sha.equals(remoteHeads.get(repoId))) remoteHeads.remove(repoId);
        }
    }

    private RepoConfig toRepoConfig(Repository repo, Path dir) {
        return com.codegraph.app.IncrementalIndexer.portfolioConfig(repo, dir);
    }

    @Override
    public Optional<Instant> behindSince(String repoId) {
        return Optional.ofNullable(behindSince.get(repoId));
    }

    @Override
    public String remoteHead(String repoId) {
        return remoteHeads.get(repoId);
    }

    /** True if {@code commit} is the indexed commit or one of its ancestors. */
    @Override
    public boolean commitIndexed(String repoId, String commit) {
        if (commit == null || commit.isBlank()) return false;
        Optional<Repository> repo = indexer.getRepository(repoId);
        String indexed = repo.map(Repository::getIndexedCommit).orElse(null);
        if (indexed == null) return false;
        String c = commit.trim().toLowerCase();
        if (!c.matches("[0-9a-f]{4,64}")) return false;   // never hand arbitrary text to git
        if (indexed.toLowerCase().startsWith(c)) return true;
        Path dir = mirror.dirFor(repoId);
        if (!mirror.hasCommit(dir, c)) return false;
        return mirror.isAncestor(dir, c, indexed);
    }

    private static String abbrev(String sha) {
        return sha == null ? "none" : sha.substring(0, Math.min(8, sha.length()));
    }

    // -------------------------------------------------------------------------
    // Webhooks
    // -------------------------------------------------------------------------

    /**
     * Verifies a GitHub webhook's {@code X-Hub-Signature-256} against the configured
     * secret. Returns false when no secret is configured, so webhooks are off by default.
     */
    @Override
    public boolean verifySignature(byte[] body, String signatureHeader) {
        String secret = System.getenv(config.getWebhookSecretEnv());
        if (secret == null || secret.isBlank() || signatureHeader == null
                || !signatureHeader.startsWith("sha256=")) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Handles a verified webhook. A push to a tracked repo's default branch, or a pull request merged into it,
     * queues its index job (debounced, so a burst of merges runs once); other branches are ignored.
     * A repository event (created, renamed, made public or private, deleted) triggers a
     * full sync so the registry and visibility catch up.
     */
    @Override
    public String handleWebhook(String event, byte[] body) {
        try {
            JsonNode payload = mapper.readTree(body);
            String owner = payload.path("repository").path("owner").path("login").asText("");
            String name = payload.path("repository").path("name").asText("");
            switch (event == null ? "" : event) {
                case "ping" -> { return "pong"; }
                case "push" -> {
                    String id = repoId(owner, name);
                    Optional<Repository> repo = indexer.getRepository(id);
                    if (repo.isEmpty()) {
                        CompletableFuture.runAsync(this::syncAllQuietly);
                        return "unknown repo " + id + ": full sync queued";
                    }
                    String ref = payload.path("ref").asText("");
                    String branch = defaultBranch(repo.get(), payload);
                    if (!ref.isEmpty() && branch != null && !ref.equals("refs/heads/" + branch)) {
                        return "ignored push to " + ref + " (default branch is " + branch + ")";
                    }
                    pendingPush.put(id, Optional.of(Instant.now()));
                    String after = payload.path("after").asText("");
                    if (!after.isEmpty() && !after.matches("0+")) remoteHeads.put(id, after);
                    behindSince.putIfAbsent(id, Instant.now());
                    enqueueDebounced(id);
                    return "queued " + id;
                }
                case "pull_request" -> {
                    String id = repoId(owner, name);
                    JsonNode pr = payload.path("pull_request");
                    if (!"closed".equals(payload.path("action").asText()) || !pr.path("merged").asBoolean(false)) {
                        return "ignored pull_request (not merged)";
                    }
                    Optional<Repository> repo = indexer.getRepository(id);
                    if (repo.isEmpty()) {
                        CompletableFuture.runAsync(this::syncAllQuietly);
                        return "unknown repo " + id + ": full sync queued";
                    }
                    String base = pr.path("base").path("ref").asText("");
                    String branch = defaultBranch(repo.get(), payload);
                    if (branch != null && !branch.equals(base)) {
                        return "ignored merge into " + base + " (default branch is " + branch + ")";
                    }
                    pendingPush.put(id, Optional.of(Instant.now()));
                    String merged = pr.path("merge_commit_sha").asText("");
                    if (!merged.isEmpty()) remoteHeads.put(id, merged);
                    behindSince.putIfAbsent(id, Instant.now());
                    enqueueDebounced(id);
                    return "queued " + id;
                }
                case "repository", "public", "member" -> {
                    CompletableFuture.runAsync(this::syncAllQuietly);
                    return "full sync queued";
                }
                default -> { return "ignored " + event; }
            }
        } catch (Exception e) {
            return "bad payload: " + e.getMessage();
        }
    }

    private static String defaultBranch(Repository repo, JsonNode payload) {
        if (repo.getDefaultBranch() != null && !repo.getDefaultBranch().isBlank()) return repo.getDefaultBranch();
        String fromPayload = payload.path("repository").path("default_branch").asText("");
        return fromPayload.isEmpty() ? null : fromPayload;
    }
}
