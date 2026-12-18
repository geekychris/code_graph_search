# Branch overlays, freshness and scoped access

For agents that work on a branch the default-branch index is not enough: it does not contain the
code they just wrote. This page covers how to query a branch, how to tell whether an index is
current, and how to give a run a read-only token limited to the repos it needs.

## Querying a branch or commit

Add `branch=<name>` or `commit=<sha>` (the commit wins when both are given) next to `repo=`:

```
GET /api/search?q=parseConfig&repo=my-service&branch=feature/x
GET /api/repos/my-service/files?commit=3f2a9c1
```

MCP tools `search_code`, `search_by_name` and `get_file_outline` take optional `branch` and
`commit` arguments. The ref needs a repo to apply to (`repo`/`repos`/`repo_id`).

The answer is the **base index plus an overlay**: the files that differ between the repo's
indexed commit and the ref. Hits in changed or deleted files come from the overlay (or are
dropped, for deleted files); everything else comes from the base. A query without `branch` or
`commit` is unchanged.

How it works:

- The ref is fetched into the repo's mirror and checked out in a detached worktree under
  `<dataDir>/overlays/`. Only the changed files are parsed and indexed, as the hidden pseudo-repo
  `<repo>@<slug>`. Pseudo-repos do not appear in `/api/repos` or `list_repos`, and are visible to
  exactly the callers who can see the base repo. `@` is therefore not allowed in repo ids.
- It is built on the first query (a large branch takes a moment) and then cached. A branch is
  re-checked against the remote at most every `overlays.refreshSeconds` (default 30), so a
  commit pushed to the branch shows up on the next query after that. A commit never changes and is
  built once. If the base index moves (a merge to main), overlays are rebuilt against the new base.
- At most `overlays.maxOverlays` (default 20) overlays are kept; the least recently used is deleted.
- An unknown branch or commit, or a repo that is not git-tracked, is `404` (MCP: an error message).
  Overlays need portfolio mode (`portfolio.enabled`), because that is where the mirrors are.

Limitations: the overlay covers search, file listings, file outlines and qualified-name lookups, and
elements of the overlay can be fetched by id and walked with the structure tools. Call graphs,
usages and type hierarchies do not cross from overlay elements into base elements. Result counts
and the relative order of overlay and base hits in a search are approximate (overlay hits first).
Branches that are not pushed to the remote cannot be queried.

Rolling deploys: overlay pseudo-repos live in the shared index, which older instances list as
ordinary repos. **Operators should set `overlays.enabled: false` (or `CGS_OVERLAYS=0`) until every instance sharing a
data directory is upgraded**; the default is enabled. Unscoped searches and `GET /api/repos/{id}` never expose
overlay pseudo-repos on upgraded instances.

## Is the index current?

`GET /api/index/status?repo=<id>[&commit=<sha>]` (also `GET /index/status`; MCP `get_index_status`):

```json
{"repoId":"my-service","state":"fresh","stale":false,"indexedCommit":"3f2a9c1...","lastIndexed":"...",
 "ageSeconds":41,"jobState":"idle","lastError":null,"lastErrorAt":null,"lagSeconds":0,
 "remoteHead":null,"commitIndexed":true}
```

See [PORTFOLIO_SERVICE.md](PORTFOLIO_SERVICE.md#keeping-the-index-fresh-after-merges) for the field
meanings. A push to the default branch (webhook) is debounced and then indexed incrementally, usually
within the debounce window (default 10 s) plus the time to fetch and parse the changed files.
`POST /api/repos/{id}/reindex` and MCP `reindex_repo` are incremental too; `full=true` re-parses all.

## Scoping and read-only access

Tokens in `auth.tokens` take two extra optional settings:

```yaml
- name: sdlc-run
  tokenEnv: CODEGRAPH_RUN_TOKEN
  scope: all
  readOnly: true                 # no mutating MCP tools; REST POST/PUT/DELETE get 403
  repos: [my-service, cloud-stack]   # the only repos this token can see
```

- `repos` is an allow-list **intersected** with `scope`: a `public` token listing a private repo still
  does not see it. It applies to REST and MCP alike: repo lists, search, element lookups, file
  listings, freshness, and branch overlays (an overlay is checked against its base repo).
- `readOnly` removes `reindex_repo`, `refresh_repo`, `add_repo`, `remove_repo`, `start_watching`,
  `stop_watching`, `claim_concept_work` and `submit_concepts` from `tools/list`, refuses them if
  called, and forces `admin` off even if the token says `admin: true`.
- `GET /api/whoami` shows `readOnly` and `repos` for the calling token.
- MCP over stdio (`--mcp-stdio`) has no tokens, so the launching process scopes it with environment
  variables: `CGS_MCP_REPOS=repo-a,repo-b` and `CGS_MCP_READ_ONLY=1`.
