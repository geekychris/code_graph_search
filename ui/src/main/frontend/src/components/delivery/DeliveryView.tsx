// Delivery stats (docs/DELIVERY.md): lines changed and PRs merged per period,
// compared with an industry-median engineer. Hand-rolled SVG timeline, matching
// StatsView.tsx's own hand-rolled StackBar rather than pulling in a chart library.

import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { getDeliveryStats } from '../../api/client'
import type { BucketGranularity, DeliveryBucket, EngineerComparison } from '../../types/delivery'

const fmt = (n: number) => Math.round(n).toLocaleString()
const fmt1 = (n: number) => n.toLocaleString(undefined, { maximumFractionDigits: 1 })
const dateStr = (d: Date) => d.toISOString().slice(0, 10)
const fmtDate = (iso: string) => new Date(iso).toLocaleDateString()

function defaultRange() {
  const to = new Date()
  const from = new Date(to.getTime() - 90 * 24 * 60 * 60 * 1000)
  return { from: dateStr(from), to: dateStr(to) }
}

const CHART_W = 960
const LINES_H = 220
const PRS_H = 100
const PAD = 28

function LinesTimelineChart({ buckets }: { buckets: DeliveryBucket[] }) {
  const n = buckets.length
  const maxVal = Math.max(1, ...buckets.flatMap((b) => [b.lines.filtered.additions, b.lines.filtered.deletions]))
  const midY = LINES_H / 2
  const halfH = midY - PAD
  const barW = n ? (CHART_W - PAD * 2) / n : 0
  const gap = Math.min(6, barW * 0.2)

  return (
    <svg viewBox={`0 0 ${CHART_W} ${LINES_H}`} className="w-full" style={{ height: LINES_H }}>
      <line x1={PAD} y1={midY} x2={CHART_W - PAD} y2={midY} stroke="#334155" strokeWidth={1} />
      {buckets.map((b, i) => {
        const x = PAD + i * barW + gap / 2
        const w = Math.max(1, barW - gap)
        const add = b.lines.filtered.additions
        const del = b.lines.filtered.deletions
        const addH = (add / maxVal) * halfH
        const delH = (del / maxVal) * halfH
        const title = `${fmtDate(b.start)}\n+${fmt(add)} / -${fmt(del)} (filtered)\n+${fmt(b.lines.raw.additions)} / -${fmt(b.lines.raw.deletions)} (raw)`
        return (
          <g key={b.start}>
            <rect x={x} y={midY - addH} width={w} height={addH} fill="#22c55e" rx={1}><title>{title}</title></rect>
            <rect x={x} y={midY} width={w} height={delH} fill="#ef4444" rx={1}><title>{title}</title></rect>
          </g>
        )
      })}
    </svg>
  )
}

function PrsTimelineChart({ buckets }: { buckets: DeliveryBucket[] }) {
  const n = buckets.length
  const maxVal = Math.max(1, ...buckets.map((b) => b.prsMerged))
  const barW = n ? (CHART_W - PAD * 2) / n : 0
  const gap = Math.min(6, barW * 0.2)

  return (
    <svg viewBox={`0 0 ${CHART_W} ${PRS_H}`} className="w-full" style={{ height: PRS_H }}>
      {buckets.map((b, i) => {
        const x = PAD + i * barW + gap / 2
        const w = Math.max(1, barW - gap)
        const h = (b.prsMerged / maxVal) * (PRS_H - 14)
        return (
          <rect key={b.start} x={x} y={PRS_H - 10 - h} width={w} height={Math.max(h, b.prsMerged ? 1 : 0)} fill="#3b82f6" rx={1}>
            <title>{`${fmtDate(b.start)}: ${b.prsMerged} PR(s) merged`}</title>
          </rect>
        )
      })}
    </svg>
  )
}

function Stat({ label, value, sub }: { label: string; value: string; sub?: string }) {
  return (
    <div className="bg-slate-800/60 border border-slate-700/60 rounded-lg px-4 py-3 min-w-[130px]">
      <div className="text-xl font-semibold text-white tabular-nums">{value}</div>
      <div className="text-xs text-slate-400">{label}</div>
      {sub && <div className="text-[11px] text-slate-500 mt-0.5">{sub}</div>}
    </div>
  )
}

function EngineerCard({ label, cmp }: { label: string; cmp: EngineerComparison }) {
  return (
    <div className="bg-slate-800/60 border border-slate-700/60 rounded-lg px-4 py-3 flex-1 min-w-[260px]">
      <div className="text-xs text-slate-400 mb-1">{label}</div>
      <div className="text-lg font-semibold text-white tabular-nums">
        {fmt(cmp.periodValue)} <span className="text-slate-500 text-sm font-normal">vs {fmt1(cmp.baselineForPeriod)} for an average engineer</span>
      </div>
      <div className="text-sm text-blue-300 tabular-nums">≈ {fmt1(cmp.equivalentEngineers)} engineer{cmp.equivalentEngineers === 1 ? '' : 's'}</div>
      <div className="text-[11px] text-slate-500 mt-1">{fmt1(cmp.baselinePerWeek)}/week baseline over {fmt1(cmp.periodWeeks)} weeks · {cmp.source}</div>
    </div>
  )
}

export default function DeliveryView() {
  const [range, setRange] = useState(defaultRange)
  const [bucket, setBucket] = useState<BucketGranularity>('week')
  const [repo, setRepo] = useState<string>('')

  const { data, error, isLoading } = useQuery({
    queryKey: ['delivery-stats', range, bucket, repo],
    queryFn: () => getDeliveryStats({
      repo: repo || undefined,
      from: `${range.from}T00:00:00Z`,
      to: `${range.to}T00:00:00Z`,
      bucket,
    }),
    staleTime: 60_000,
    placeholderData: (p) => p,
  })

  const repoOptions = useMemo(() => (data?.byRepo ?? []).map((r) => r.repoId).sort(), [data])

  return (
    <div className="h-full overflow-y-auto p-6 space-y-5">
      <div>
        <h2 className="text-xl font-semibold text-white">Delivery stats</h2>
        <p className="text-sm text-slate-400">
          Lines of code changed and pull requests merged, compared with an industry-median engineer.
        </p>
      </div>

      <div className="flex flex-wrap items-center gap-3 text-sm">
        <label className="flex items-center gap-2 text-slate-400">
          From
          <input type="date" value={range.from} max={range.to}
            onChange={(e) => setRange((r) => ({ ...r, from: e.target.value }))}
            className="bg-slate-800 border border-slate-700 rounded px-2 py-1 text-slate-200" />
        </label>
        <label className="flex items-center gap-2 text-slate-400">
          To
          <input type="date" value={range.to} min={range.from}
            onChange={(e) => setRange((r) => ({ ...r, to: e.target.value }))}
            className="bg-slate-800 border border-slate-700 rounded px-2 py-1 text-slate-200" />
        </label>
        <label className="flex items-center gap-2 text-slate-400">
          Bucket
          <select value={bucket} onChange={(e) => setBucket(e.target.value as BucketGranularity)}
            className="bg-slate-800 border border-slate-700 rounded px-2 py-1 text-slate-200">
            <option value="day">Day</option>
            <option value="week">Week</option>
            <option value="month">Month</option>
          </select>
        </label>
        <label className="flex items-center gap-2 text-slate-400">
          Repo
          <select value={repo} onChange={(e) => setRepo(e.target.value)}
            className="bg-slate-800 border border-slate-700 rounded px-2 py-1 text-slate-200">
            <option value="">All repos</option>
            {repoOptions.map((id) => <option key={id} value={id}>{id}</option>)}
          </select>
        </label>
      </div>

      {error && <div className="text-sm text-red-400">{String(error)}</div>}
      {isLoading && !data && <div className="text-slate-400">Loading…</div>}

      {data && (
        <>
          <div className="flex flex-wrap gap-3">
            <Stat label="lines changed (raw)" value={fmt(data.lines.raw.additions + data.lines.raw.deletions)}
              sub={`+${fmt(data.lines.raw.additions)} / -${fmt(data.lines.raw.deletions)}`} />
            <Stat label="lines changed (filtered)" value={fmt(data.lines.filtered.additions + data.lines.filtered.deletions)}
              sub={`+${fmt(data.lines.filtered.additions)} / -${fmt(data.lines.filtered.deletions)}`} />
            <Stat label="PRs merged" value={fmt(data.prsMerged)} />
            {data.githubReportedLines && (
              <Stat label="PR lines (GitHub-reported)" value={fmt(data.githubReportedLines.additions + data.githubReportedLines.deletions)}
                sub={`+${fmt(data.githubReportedLines.additions)} / -${fmt(data.githubReportedLines.deletions)}`} />
            )}
            <Stat label="commits" value={fmt(data.commits)} />
            <Stat label="active authors" value={fmt(data.activeAuthors)} />
          </div>

          <div className="flex flex-wrap gap-3">
            <EngineerCard label="By pull requests" cmp={data.byPrs} />
            <EngineerCard label="By lines changed (filtered)" cmp={data.byLines} />
          </div>

          <section className="space-y-2">
            <h3 className="text-sm font-semibold text-white">
              Lines changed per {bucket} <span className="text-slate-500 font-normal">filtered: additions up, deletions down</span>
            </h3>
            <div className="bg-slate-800/40 border border-slate-700/60 rounded-lg p-3 overflow-x-auto">
              <LinesTimelineChart buckets={data.buckets} />
            </div>
          </section>

          <section className="space-y-2">
            <h3 className="text-sm font-semibold text-white">PRs merged per {bucket}</h3>
            <div className="bg-slate-800/40 border border-slate-700/60 rounded-lg p-3 overflow-x-auto">
              <PrsTimelineChart buckets={data.buckets} />
            </div>
          </section>

          {data.reposSkipped.length > 0 && (
            <p className="text-xs text-slate-500">
              Skipped: {data.reposSkipped.map((s) => `${s.repoId} (${s.reason})`).join(', ')}
            </p>
          )}

          <section className="pt-2 space-y-2">
            <h3 className="text-sm font-semibold text-white">By repo</h3>
            <table className="w-full text-sm">
              <thead>
                <tr className="text-xs text-slate-400 border-b border-slate-700">
                  <th className="text-left py-1.5 pr-3 font-medium">repo</th>
                  <th className="text-left px-2 font-medium">branch</th>
                  <th className="text-right px-2 font-medium">lines (raw)</th>
                  <th className="text-right px-2 font-medium">lines (filtered)</th>
                  <th className="text-right px-2 font-medium">PRs</th>
                  <th className="text-left px-2 font-medium">PR method</th>
                  <th className="text-right px-2 font-medium">commits</th>
                  <th className="text-right pl-2 font-medium">authors</th>
                </tr>
              </thead>
              <tbody>
                {data.byRepo.map((r) => (
                  <tr key={r.repoId} className="border-b border-slate-800">
                    <td className="py-1.5 pr-3 text-slate-200">{r.repoId}</td>
                    <td className="px-2 text-slate-400 font-mono text-xs">{r.branch}</td>
                    <td className="text-right px-2 tabular-nums">{fmt(r.lines.raw.additions + r.lines.raw.deletions)}</td>
                    <td className="text-right px-2 tabular-nums text-white">{fmt(r.lines.filtered.additions + r.lines.filtered.deletions)}</td>
                    <td className="text-right px-2 tabular-nums">{fmt(r.prsMerged)}</td>
                    <td className="px-2 text-slate-500 text-xs" title={r.githubReportedLines
                      ? `GitHub-reported PR lines: +${fmt(r.githubReportedLines.additions)} / -${fmt(r.githubReportedLines.deletions)}`
                      : undefined}>{r.prCountingMethod}</td>
                    <td className="text-right px-2 tabular-nums">{fmt(r.commits)}</td>
                    <td className="text-right pl-2 tabular-nums text-slate-400">{fmt(r.activeAuthors)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
        </>
      )}
    </div>
  )
}
