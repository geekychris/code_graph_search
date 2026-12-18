package com.codegraph.app;

import com.codegraph.app.portfolio.GitMirror;
import com.codegraph.core.config.RepoConfig;
import com.codegraph.core.model.Repository;
import com.codegraph.indexer.IndexerService;
import com.codegraph.parser.ParserRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Brings a git-backed repo's index up to its checked-out commit by re-parsing only the files
 * that changed since the indexed commit, falling back to a full index when there is no usable
 * previous commit (never indexed, history rewritten) or when a full index is asked for.
 *
 * <p>For a local checkout the uncommitted edits are included, so an index built from a
 * developer's tree catches up with both commits and unsaved-to-git work.
 */
public class IncrementalIndexer {

    private static final Logger log = LoggerFactory.getLogger(IncrementalIndexer.class);

    /** What a run did, for logs and tests. */
    public enum Mode { FULL, INCREMENTAL, UNCHANGED }

    public record Result(Mode mode, int changed, int deleted, String commit) {}

    private final IndexerService indexer;
    private final ParserRegistry parsers;
    private final GitMirror git;

    public IncrementalIndexer(IndexerService indexer, ParserRegistry parsers, GitMirror git) {
        this.indexer = indexer;
        this.parsers = parsers;
        this.git = git;
    }

    /**
     * @param rc            how to index the repo (id, root path, excludes)
     * @param indexedCommit the commit the index currently reflects, or null if unknown
     * @param head          the commit now checked out at {@code rc}'s path, or null if not a git checkout
     * @param full          re-parse everything
     * @param includeLocal  also include uncommitted working-tree changes
     */
    public Result update(RepoConfig rc, String indexedCommit, String head, boolean full, boolean includeLocal) {
        Path root = Path.of(rc.getPath()).toAbsolutePath().normalize();
        if (full || head == null || indexedCommit == null) {
            return fullIndex(rc, head, full ? "requested" : "no previous commit");
        }
        GitMirror.ChangeSet committed = head.equals(indexedCommit)
                ? new GitMirror.ChangeSet(List.of(), List.of())
                : git.diff(root, indexedCommit, head);
        if (committed == null) {
            return fullIndex(rc, head, "indexed commit " + abbrev(indexedCommit) + " not in history");
        }
        Set<String> changed = new LinkedHashSet<>(committed.changed());
        Set<String> deleted = new LinkedHashSet<>(committed.deleted());
        if (includeLocal) {
            GitMirror.ChangeSet local = git.workingTreeChanges(root);
            changed.addAll(local.changed());
            deleted.addAll(local.deleted());
            deleted.removeAll(changed);
        }
        if (changed.isEmpty() && deleted.isEmpty()) {
            log.info("Repo '{}' is up to date at {}", rc.getId(), abbrev(head));
            return new Result(Mode.UNCHANGED, 0, 0, head);
        }
        log.info("Incremental index of {} {}..{}: {} changed, {} deleted", rc.getId(),
                abbrev(indexedCommit), abbrev(head), changed.size(), deleted.size());
        indexer.indexRepositoryChanges(rc, changed, deleted, parsers);
        return new Result(Mode.INCREMENTAL, changed.size(), deleted.size(), head);
    }

    private Result fullIndex(RepoConfig rc, String head, String why) {
        log.info("Full index of {} at {} ({})", rc.getId(), abbrev(head), why);
        indexer.indexRepository(rc, parsers);
        return new Result(Mode.FULL, 0, 0, head);
    }

    /** Whether {@code root} is a git checkout this indexer can diff. */
    public boolean isGit(Path root) {
        return Files.exists(root.resolve(".git")) && git.isGitRepo(root);
    }

    public static String abbrev(String sha) {
        return sha == null ? "none" : sha.substring(0, Math.min(8, sha.length()));
    }

    /** The index config portfolio repos use: default excludes plus build and vendor output. */
    public static RepoConfig portfolioConfig(Repository repo, Path dir) {
        RepoConfig rc = new RepoConfig();
        rc.setId(repo.getId());
        rc.setName(repo.getName());
        rc.setPath(dir.toString());
        rc.setVisibility(repo.getVisibility());
        rc.setDescription(repo.getDescription());
        List<String> excludes = new java.util.ArrayList<>(new RepoConfig().getExcludePatterns());
        excludes.addAll(List.of("**/dist/**", "**/vendor/**", "**/.venv/**", "**/venv/**", "**/site-packages/**",
                "**/__pycache__/**", "**/.tox/**", "**/*.min.js"));
        rc.setExcludePatterns(excludes);
        return rc;
    }
}
