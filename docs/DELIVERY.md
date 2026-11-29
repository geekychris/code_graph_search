# Delivery stats

Lines of code changed and pull requests merged, per repository and totalled, over a
chosen period and bucket (day, week or month) — compared with what an industry-median
engineer produces in the same period.

- **UI:** the top-level **Delivery** page (date range, bucket, repo filter; a timeline of
  lines changed and PRs merged per bucket; totals cards; a per-repo table).
- **REST:** `GET /api/stats/delivery`.
- **MCP:** `delivery_stats`.

![Delivery stats page](../assets/delivery-stats.png)

*Rendered from representative sample data to the exact layout, colors and chart math of
`DeliveryView.tsx` (this build sandbox has no browser/GUI libraries available to capture a
live screenshot of the running app — see the PR description for details). Open the page
itself in a running instance at `/` → **Delivery** to see it against real indexed repos.*

## When it's computed and cached

Unlike [project stats](STATS.md), delivery stats aren't stored as a repo fact — the
query is parameterized by an arbitrary `from`/`to`/`bucket`, which doesn't fit a
one-value-per-repo fact. Instead each repo's result is cached **in memory**, keyed by
`(repo, from, to, bucket)`, and computed on first request for that combination by
reading its git history. It's invalidated the same way project stats are: a file-watcher
reindex or a portfolio sync calls the same index-listener hook
(`IndexerService.addIndexListener`), which drops every cached entry for that repo so the
next request recomputes from the fresh history.

Each repo is scanned on its default branch (the GitHub default branch for portfolio
repos; `HEAD` for local, non-GitHub repos).

An omitted `to` defaults to "now", rounded down to the preceding 5-minute mark before
it enters the cache key (`DeliveryQueryParsing.DEFAULT_TO_QUANTUM_SECONDS`). Without
this, every request that leaves `to` out — a bare `GET /api/stats/delivery`, or the
MCP tool's own "how much changed last month" usage — would carry a distinct
sub-second timestamp and never actually hit the cache, defeating the point of caching
for the single most common call shape. Rounding shifts the effective window by at most
five minutes, negligible against the 90-day default.

## Delivery metrics

### Lines changed

From `git log --numstat --no-merges` over the period. Merge commits are excluded so
their constituent commits' lines aren't double-counted. Both **raw** (every changed
line) and **filtered** (generated and vendored files excluded) totals are reported,
additions and deletions kept separate.

A changed file is filtered out when:

| Rule | Matches |
|---|---|
| Lockfile name | `go.sum`, `package-lock.json`, `yarn.lock`, `pnpm-lock.yaml`, `Cargo.lock`, `poetry.lock`, `Gemfile.lock` |
| Xcode project file | `*.pbxproj` |
| Vendored directory | anything under `vendor/` or `node_modules/` |
| Minified bundle | `*.min.*` (e.g. `*.min.js`, `*.min.css`) |
| Generated-file header | the file's current content starts with a marker: `DO NOT EDIT`, `@generated`, `Code generated`, `AUTO-GENERATED`, `@automatically generated` |

This mirrors cloud-stack's `internal/analytics.IsGeneratedFile` so the two systems
agree on a shared repository (`core/.../stats/delivery/GeneratedFileFilter.java`). The
header sniff reads each changed file's **current** content on disk rather than the
historical blob at the commit that changed it — close enough to catch generated files
that slip past the by-name rules, without a `git cat-file` round trip per changed file
per commit.

### Pull requests merged

- **With a GitHub token configured** (`delivery.githubTokenEnv`, default `GITHUB_TOKEN`)
  **and** the repo's remote is `github.com`: counted from the GitHub search API
  (`is:pr is:merged merged:{from}..{to}`), with a follow-up call per PR for its own
  additions/deletions.
- **Otherwise:** counted from commit subjects on the same `git log` pass (this time
  including merge commits): a real merge commit (`Merge pull request #123 from
  owner/branch`) or a squash-merge commit whose subject ends `(#123)`.

Either way, the result says which method counted it (`prCountingMethod`:
`github-api` or `merge-commits`), per repo. The lines-changed total never depends on
which method counted PRs — it always comes from `git log`, which already includes a
PR's constituent commits as ancestors regardless of merge strategy.

When the `github-api` method is used, each PR's own additions/deletions (as GitHub
reports them) are also summed into `githubReportedLines`, alongside (never instead of)
the git-log-derived `lines`. It's `null` under the merge-commit fallback, where no such
per-PR figure exists. At the rollup level, `githubReportedLines` is only non-null when
*every* contributing repo used the GitHub API — a partial sum across a mix of counting
methods would be misleading, so it's left out entirely rather than shown incomplete.

### Commits and active authors

Also from the `--no-merges` log, so commits, active authors and lines changed all agree
with each other (merge commits contribute to none of the three).

## Comparing with an industry-median engineer

For the whole requested period (not per bucket), delivery stats report the period's
total next to what one average engineer produces in the same period, and the
equivalent in engineers — **by PRs and by lines, kept separate, never blended**:

```
baselineForPeriod   = baselinePerWeek * periodWeeks
equivalentEngineers = periodValue / baselineForPeriod
```

`periodWeeks` is the period's *exact* fractional number of weeks (`(to - from)` in
days, divided by 7) — not rounded to the bucket granularity, so a 10-day query divides
by `10/7` weeks even when bucketed by month.

The defaults, both configurable:

| Measure | Default | Source |
|---|---|---|
| PRs merged | 2 per week | [Graphite, Commit Frequency](https://graphite.com/research/commit-frequency); [LinearB 2026 Engineering Benchmarks Report](https://linearb.io/resources/ai-engineering-productivity-gap) (Good 1.9, Elite 2.6 PRs/week) |
| Lines changed | ~100 per week | 2 PRs/week × the median PR of 47–53 lines ([Graphite, Median PR Size](https://graphite.dev/research/median-pr_size)) |

Override them in `config.yaml`:

```yaml
delivery:
  enabled: true
  baselinePrsPerWeek: 2.0
  baselineLinesPerWeek: 100.0
  baselinePrsSource: "Graphite, Commit Frequency; LinearB 2026 Engineering Benchmarks Report"
  baselineLinesSource: "2 PRs/week x the median PR of 47-53 lines (Graphite, Median PR Size)"
  githubTokenEnv: GITHUB_TOKEN
  gitTimeoutSeconds: 300
```

The lines-changed comparison uses the **filtered** total (generated and vendored files
excluded), since that's the more meaningful measure of real work.

## REST

```
GET /api/stats/delivery?repo=&from=&to=&bucket=day|week|month
```

- `repo`: one repository id. Omit for every repo the caller can see, with a per-repo
  breakdown in `byRepo`.
- `from`, `to`: ISO-8601 (`2026-01-01` or `2026-01-01T00:00:00Z`). Default: `to` = now,
  `from` = 90 days before `to`.
- `bucket`: `day`, `week` or `month`. Default: `week`.

```sh
curl -s -H "Authorization: Bearer $T" \
  'http://localhost:8080/api/stats/delivery?from=2026-01-01&to=2026-04-01&bucket=week'
```

Response:

```json
{
  "query": {"repoId": null, "from": "2026-01-01T00:00:00Z", "to": "2026-04-01T00:00:00Z", "bucket": "week"},
  "lines": {"raw": {"additions": 0, "deletions": 0}, "filtered": {"additions": 0, "deletions": 0}},
  "prsMerged": 339, "commits": 0, "activeAuthorEmails": [], "activeAuthors": 0,
  "buckets": [{"start": "...", "end": "...", "lines": {...}, "prsMerged": 0, "commits": 0}],
  "byPrs": {"periodValue": 339, "baselinePerWeek": 2.0, "periodWeeks": 12.86,
            "baselineForPeriod": 25.7, "equivalentEngineers": 13.19, "source": "..."},
  "byLines": {"periodValue": 0, "baselinePerWeek": 100.0, "periodWeeks": 12.86,
              "baselineForPeriod": 1286.0, "equivalentEngineers": 0.0, "source": "..."},
  "githubReportedLines": {"additions": 0, "deletions": 0},
  "byRepo": [{"repoId": "widgets", "branch": "main", "lines": {...}, "prsMerged": 12,
              "prCountingMethod": "github-api", "githubReportedLines": {"additions": 0, "deletions": 0},
              "commits": 0, "activeAuthorEmails": [], "activeAuthors": 0, "buckets": [...]}],
  "reposSkipped": [{"repoId": "no-checkout", "reason": "no usable git checkout"}]
}
```

`githubReportedLines` is `null` wherever the merge-commit fallback was used (per repo,
and at the top level whenever any contributing repo fell back).

A repo with no usable checkout, or one the caller can't see, is left out of `byRepo`
and listed in `reposSkipped` with a reason — never silently dropped (indistinguishable
from zero activity) or silently counted as zero.

`GET /api/stats/delivery` without `delivery.enabled: true` (or when nothing has been
indexed yet) returns `503`; a bad `bucket` or `from`/`to` returns `400`.

## MCP

`delivery_stats` takes the same `repo`/`from`/`to`/`bucket` arguments and returns the
same JSON shape as the REST endpoint, so an agent can ask "how much changed in X last
month, and what is that in engineers" and read the answer straight off `byLines` /
`byPrs` without reformatting.

## Changing the rules

Edit `GeneratedFileFilter` (the filter table above), `PrCommitMatcher` (merge/squash
subject patterns) or `Bucketer` (bucket truncation), all in
`core/src/main/java/com/codegraph/core/stats/delivery/`. Unlike project stats, there's
no revision number to bump — results are cached in memory only, so a restart picks up
the new rules on the next request.
