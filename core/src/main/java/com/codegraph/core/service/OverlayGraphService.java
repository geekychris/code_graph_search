package com.codegraph.core.service;

import com.codegraph.core.model.CodeElement;
import com.codegraph.core.model.SearchQuery;
import com.codegraph.core.security.RequestContext;
import com.codegraph.core.service.OverlayProvider.Overlay;

import java.util.*;

/**
 * Answers queries about a branch or commit as the base index plus an overlay: the files
 * changed on that ref are indexed separately, and a base hit for a changed or deleted file is
 * dropped in favour of the overlay's version.
 *
 * <p>Covers search, files, qualified names and file listings. Elements carry their repo id, so
 * an overlay element can be fetched by id and walked with the structure calls like any other.
 * Call graphs and usages do not cross the overlay/base boundary.
 *
 * <p>Works on the unscoped service: callers check visibility of the base repo first.
 */
public class OverlayGraphService {

    private final GraphService raw;
    private final OverlayProvider provider;

    public OverlayGraphService(GraphService raw, OverlayProvider provider) {
        this.raw = raw;
        this.provider = provider;
    }

    private Map<String, Overlay> resolveAll(List<String> repoIds, RequestContext.Ref ref) {
        if (repoIds == null || repoIds.isEmpty()) {
            throw new OverlayProvider.OverlayException("A branch or commit needs a repo to apply to");
        }
        Map<String, Overlay> out = new LinkedHashMap<>();
        for (String id : repoIds) out.put(id, provider.resolve(id, ref));
        return out;
    }

    public List<CodeElement> search(SearchQuery q, RequestContext.Ref ref) {
        Map<String, Overlay> overlays = resolveAll(q.getRepoIds(), ref);
        int want = q.getOffset() + q.getLimit();

        List<CodeElement> merged = new ArrayList<>();
        SearchQuery overlayQuery = copy(q, 500, 0);
        overlayQuery.setRepoIds(overlays.values().stream().filter(o -> !o.changed().isEmpty())
                .map(Overlay::overlayRepoId).toList());
        if (!overlayQuery.getRepoIds().isEmpty()) merged.addAll(raw.search(overlayQuery));

        // Over-fetch the base: hits in changed files are dropped afterwards
        for (CodeElement e : raw.search(copy(q, Math.min(500, want * 3 + 50), 0))) {
            Overlay o = overlays.get(e.getRepoId());
            if (o == null || !o.hides(e.getFilePath())) merged.add(e);
        }
        int from = Math.min(q.getOffset(), merged.size());
        return new ArrayList<>(merged.subList(from, Math.min(merged.size(), from + q.getLimit())));
    }

    /** An estimate: base matches plus overlay matches, less the base hits seen in hidden files. */
    public long count(SearchQuery q, RequestContext.Ref ref) {
        Map<String, Overlay> overlays = resolveAll(q.getRepoIds(), ref);
        long total = raw.count(copy(q, q.getLimit(), 0));
        List<String> overlayIds = overlays.values().stream().filter(o -> !o.changed().isEmpty())
                .map(Overlay::overlayRepoId).toList();
        if (!overlayIds.isEmpty()) {
            SearchQuery oq = copy(q, q.getLimit(), 0);
            oq.setRepoIds(overlayIds);
            total += raw.count(oq);
        }
        long dropped = raw.search(copy(q, 500, 0)).stream()
                .filter(e -> overlays.containsKey(e.getRepoId()) && overlays.get(e.getRepoId()).hides(e.getFilePath()))
                .count();
        return Math.max(0, total - dropped);
    }

    public List<CodeElement> getElementsByFile(String repoId, String filePath, RequestContext.Ref ref) {
        Overlay o = provider.resolve(repoId, ref);
        if (o.deleted().contains(filePath)) return List.of();
        if (o.changed().contains(filePath)) return raw.getElementsByFile(o.overlayRepoId(), filePath);
        return raw.getElementsByFile(repoId, filePath);
    }

    public List<CodeElement> getElementsByQualifiedName(String repoId, String qualifiedName, RequestContext.Ref ref) {
        Overlay o = provider.resolve(repoId, ref);
        List<CodeElement> out = new ArrayList<>();
        if (!o.changed().isEmpty()) out.addAll(raw.getElementsByQualifiedName(o.overlayRepoId(), qualifiedName));
        for (CodeElement e : raw.getElementsByQualifiedName(repoId, qualifiedName)) {
            if (!o.hides(e.getFilePath())) out.add(e);
        }
        return out;
    }

    public List<String> listFilePaths(String repoId, RequestContext.Ref ref) {
        Overlay o = provider.resolve(repoId, ref);
        TreeSet<String> paths = new TreeSet<>(raw.listFilePaths(repoId));
        paths.removeAll(o.deleted());
        if (!o.changed().isEmpty()) paths.addAll(raw.listFilePaths(o.overlayRepoId()));
        return new ArrayList<>(paths);
    }

    private static SearchQuery copy(SearchQuery q, int limit, int offset) {
        SearchQuery c = new SearchQuery(q.getQuery());
        c.setRepoIds(q.getRepoIds());
        c.setElementTypes(q.getElementTypes());
        c.setLanguages(q.getLanguages());
        c.setFilePathPattern(q.getFilePathPattern());
        c.setQualifiedNamePrefix(q.getQualifiedNamePrefix());
        c.setVisibility(q.getVisibility());
        c.setModifierFilter(q.getModifierFilter());
        c.setSortBy(q.getSortBy());
        c.setSortAscending(q.isSortAscending());
        c.setLimit(limit);
        c.setOffset(offset);
        return c;
    }
}
