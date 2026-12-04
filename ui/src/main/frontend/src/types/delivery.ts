// Delivery stats (docs/DELIVERY.md): lines changed and PRs merged per period,
// compared with an industry-median engineer.

export interface LineCounts { additions: number; deletions: number }

export interface LineChangeSummary { raw: LineCounts; filtered: LineCounts }

export type BucketGranularity = 'day' | 'week' | 'month'

export interface DeliveryBucket {
  start: string
  end: string
  lines: LineChangeSummary
  prsMerged: number
  commits: number
}

export interface EngineerComparison {
  periodValue: number
  baselinePerWeek: number
  periodWeeks: number
  baselineForPeriod: number
  equivalentEngineers: number
  source: string
}

export interface DeliveryQuery {
  repoId: string | null
  from: string
  to: string
  bucket: BucketGranularity
}

export interface DeliveryRepoStats {
  repoId: string
  branch: string
  lines: LineChangeSummary
  prsMerged: number
  prCountingMethod: string
  /** Sum of each merged PR's own additions/deletions as GitHub reports them. Only present when prCountingMethod is 'github-api'. */
  githubReportedLines: LineCounts | null
  commits: number
  activeAuthorEmails: string[]
  activeAuthors: number
  buckets: DeliveryBucket[]
}

export interface RepoSkipped { repoId: string; reason: string }

/** GET /api/stats/delivery */
export interface DeliveryRollup {
  query: DeliveryQuery
  lines: LineChangeSummary
  prsMerged: number
  commits: number
  activeAuthorEmails: string[]
  activeAuthors: number
  buckets: DeliveryBucket[]
  byPrs: EngineerComparison
  byLines: EngineerComparison
  /** Sum of githubReportedLines across repos; only present when every contributing repo used the GitHub API to count PRs. */
  githubReportedLines: LineCounts | null
  byRepo: DeliveryRepoStats[]
  reposSkipped: RepoSkipped[]
}

export interface DeliveryStatsParams {
  repo?: string
  from?: string
  to?: string
  bucket?: BucketGranularity
}
