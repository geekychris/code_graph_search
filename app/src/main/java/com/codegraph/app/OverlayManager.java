package com.codegraph.app;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.AppConfig;
import com.codegraph.core.config.RepoConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.core.security.RequestContext;
import com.codegraph.core.service.OverlayProvider;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Builds and caches branch overlays for git-tracked repos.
 *
 * <p>An overlay is the set of files that differ between the repo's indexed commit and a branch
 * or commit. It is built lazily on first use: the ref is fetched into the repo's mirror, checked
 * out in a detached worktree, and the changed files are indexed under the hidden pseudo-repo
 * {@code <repo>@<slug>}. Deleted files are remembered so base hits for them can be dropped.
 * A branch overlay is re-checked against the remote at most every {@code refreshSeconds}; a
 * commit is immutable and built once. The least recently used overlays beyond
 * {@code maxOverlays} are deleted.
 */
public class OverlayManager implements OverlayProvider {

    private static final Logger log = LoggerFactory.getLogger(OverlayManager.class);

    private record Built(Overlay overlay, String baseCommit, long checkedAtMs, boolean commit) {}

    private final IndexerService indexer;
    private final ParserRegistry parsers;
    private final GitMirror mirror;
    private final Path worktrees;
    private final AppConfig.OverlayConfig config;
    private final Map<String, Object> locks = new ConcurrentHashMap<>();
    /** Access-ordered, so the eldest entry is the least recently used. */
    private final Map<String, Built> built = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true));

    public OverlayManager(IndexerService indexer, ParserRegistry parsers, GitMirror mirror,
                          Path dataDir, AppConfig.OverlayConfig config) {
        this.indexer = indexer;
        this.parsers = parsers;
        this.mirror = mirror;
        this.worktrees = dataDir.resolve("overlays");
        this.config = config;
    }

    @Override
    public Overlay resolve(String baseRepoId, RequestContext.Ref ref) {
        Repository base = indexer.getRepository(baseRepoId)
                .orElseThrow(() -> new OverlayException("Repository not found: " + baseRepoId));
        if (base.getGitUrl() == null || base.getIndexedCommit() == null) {
            throw new OverlayException("Branch and commit queries need a git-tracked, indexed repo; "
                    + baseRepoId + " is not one");
        }
        boolean byCommit = ref.commit() != null && !ref.commit().isBlank();
        String spec = (byCommit ? ref.commit() : ref.branch()).trim();
        if (!safeRef(spec)) throw new OverlayException("Invalid ref: " + spec);
        String slug = slug(byCommit ? spec.toLowerCase() : spec);
        String key = baseRepoId + Repository.OVERLAY_SEPARATOR + (byCommit ? "c-" : "b-") + slug;

        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            Built cached = built.get(key);
            long now = System.currentTimeMillis();
            boolean fresh = cached != null && cached.baseCommit().equals(base.getIndexedCommit())
                    && (cached.commit() || now - cached.checkedAtMs() < config.getRefreshSeconds() * 1000L);
            if (fresh) return cached.overlay();
            Built b = build(base, key, spec, byCommit, cached);
            built.put(key, b);
            evict();
            return b.overlay();
        }
    }

    private Built build(Repository base, String key, String spec, boolean byCommit, Built previous) {
        String sha = mirror.fetchRef(base.getId(), spec, byCommit);
        if (sha == null) {
            throw new OverlayException((byCommit ? "Unknown commit: " : "Unknown branch: ") + spec);
        }
        if (previous != null && previous.overlay().commit().equals(sha)
                && previous.baseCommit().equals(base.getIndexedCommit())) {
            return new Built(previous.overlay(), previous.baseCommit(), System.currentTimeMillis(), byCommit);
        }
        Path mirrorDir = mirror.dirFor(base.getId());
        GitMirror.ChangeSet diff = mirror.diff(mirrorDir, base.getIndexedCommit(), sha);
        if (diff == null) {
            throw new OverlayException("The indexed commit " + IncrementalIndexer.abbrev(base.getIndexedCommit())
                    + " is not in the history of " + spec);
        }
        Path wt = worktrees.resolve(key.replace(Repository.OVERLAY_SEPARATOR, '_'));
        try {
            if (!diff.changed().isEmpty()) {
                mirror.worktree(base.getId(), wt, sha);
            }
        } catch (IOException e) {
            throw new OverlayException("Cannot check out " + spec + ": " + e.getMessage());
        }

        Set<String> changed = new TreeSet<>();
        if (!diff.changed().isEmpty()) {
            Repository ov = indexer.getRepository(key).orElseGet(Repository::new);
            ov.setId(key);
            ov.setName(base.getName() + " (" + spec + ")");
            ov.setRootPath(wt.toString());
            ov.setVisibility(base.getVisibility());
            ov.setSource("overlay");
            ov.setIndexedCommit(sha);
            indexer.saveRepository(ov);
            RepoConfig rc = IncrementalIndexer.portfolioConfig(ov, wt);
            // Files an earlier build of this overlay held that the branch no longer changes
            Set<String> stale = new TreeSet<>(indexer.listFilePaths(key));
            stale.removeAll(diff.changed());
            indexer.indexRepositoryChanges(rc, diff.changed(), stale, parsers);
            changed.addAll(indexer.listFilePaths(key));
        } else if (indexer.getRepository(key).isPresent()) {
            dropOverlayData(key);
        }
        // Files that were changed but are excluded, oversized or unparsable have no overlay
        // elements; the base's old version must not leak through, so they stay hidden too
        Set<String> deleted = new TreeSet<>(diff.deleted());
        for (String f : diff.changed()) if (!changed.contains(f)) deleted.add(f);
        log.info("Overlay {} at {}: {} changed, {} deleted", key, IncrementalIndexer.abbrev(sha), changed.size(), deleted.size());
        return new Built(new Overlay(base.getId(), key, sha, changed, deleted), base.getIndexedCommit(),
                System.currentTimeMillis(), byCommit);
    }

    private void evict() {
        int max = Math.max(1, config.getMaxOverlays());
        List<String> drop = new ArrayList<>();
        synchronized (built) {
            Iterator<String> it = built.keySet().iterator();
            while (built.size() - drop.size() > max && it.hasNext()) drop.add(it.next());
            drop.forEach(built::remove);
        }
        for (String key : drop) {
            log.info("Evicting overlay {}", key);
            dropOverlayData(key);
        }
    }

    private void dropOverlayData(String key) {
        indexer.deleteRepo(key);
        mirror.removeWorktree(Repository.baseIdOf(key), worktrees.resolve(key.replace(Repository.OVERLAY_SEPARATOR, '_')));
    }

    /** Overlays currently held, for tests and diagnostics. */
    public Set<String> overlayIds() {
        synchronized (built) { return new TreeSet<>(built.keySet()); }
    }

    /** Branch names and shas only: nothing that could be taken for an option or escape the mirror. */
    private static boolean safeRef(String ref) {
        return !ref.isEmpty() && ref.length() <= 200 && !ref.startsWith("-") && !ref.contains("..")
                && ref.matches("[A-Za-z0-9._/#+=@-]+") && !ref.contains("@{");
    }

    private static String slug(String spec) {
        String readable = spec.replaceAll("[^A-Za-z0-9._-]", "-");
        if (readable.length() > 40) readable = readable.substring(0, 40);
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(spec.getBytes(StandardCharsets.UTF_8));
            return readable + "-" + HexFormat.of().formatHex(d, 0, 3);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
