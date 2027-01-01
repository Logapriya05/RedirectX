import { useEffect, useState } from 'react'
import { api, type Devices, type Link, type ReferrerCount, type Summary, type TimeSeries } from './api'
import BarChart from './BarChart'
import BreakdownList from './BreakdownList'

const isoDay = (d: Date) => d.toISOString().slice(0, 10)
const daysAgo = (n: number) => isoDay(new Date(Date.now() - n * 86400000))

const RANGES = [
  { id: '24h', label: 'Last 24 hours', from: () => daysAgo(1), interval: 'hour' },
  { id: '7d', label: 'Last 7 days', from: () => daysAgo(6), interval: 'day' },
  { id: '30d', label: 'Last 30 days', from: () => daysAgo(29), interval: 'day' },
  { id: '90d', label: 'Last 90 days', from: () => daysAgo(89), interval: 'day' },
] as const

interface Data { summary: Summary; series: TimeSeries; referrers: ReferrerCount[]; devices: Devices }

// The three fields this page needs, so both a full link and a "top links" row can open it
export type AnalyticsTarget = Pick<Link, 'id' | 'shortCode' | 'destinationUrl'>

export default function AnalyticsPage({ link, onBack }: { link: AnalyticsTarget; onBack: () => void }) {
  const [rangeId, setRangeId] = useState<(typeof RANGES)[number]['id']>('30d')
  const [data, setData] = useState<Data | null>(null)
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(true)
  const [reload, setReload] = useState(0)

  useEffect(() => {
    const r = RANGES.find((x) => x.id === rangeId)!
    const from = r.from(), to = isoDay(new Date())
    let cancelled = false
    setLoading(true); setError('')
    Promise.all([
      api.summary(link.id, from, to), api.timeseries(link.id, from, to, r.interval),
      api.referrers(link.id, from, to), api.devices(link.id, from, to),
    ]).then(([summary, series, referrers, devices]) => { if (!cancelled) setData({ summary, series, referrers, devices }) })
      .catch((e) => { if (!cancelled) setError(e.message) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [link.id, rangeId, reload])

  const bars = data?.series.points.map((p) => {
    const d = new Date(p.bucketStart)
    const label = data.series.interval === 'hour'
      ? d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', timeZone: 'UTC' }) + ' UTC'
      : d.toLocaleDateString([], { month: 'short', day: 'numeric', timeZone: 'UTC' })
    return { key: p.bucketStart, label, value: p.clicks }
  }) ?? []

  return (
    <>
      <div className="row between analytics-head">
        <div>
          <button className="ghost" onClick={onBack}>← Back</button>
          <h1 className="inline-title">/r/{link.shortCode}</h1>
          <div className="muted truncate">{link.destinationUrl}</div>
        </div>
        <div className="row">
          <label className="inline">Range
            <select value={rangeId} onChange={(e) => setRangeId(e.target.value as typeof rangeId)}>
              {RANGES.map((r) => <option key={r.id} value={r.id}>{r.label}</option>)}
            </select>
          </label>
          <button className="ghost" onClick={() => setReload((n) => n + 1)}>Refresh</button>
        </div>
      </div>
      <p className="muted small-note">Analytics are processed asynchronously, so new clicks can take a few seconds to appear. Times are UTC.</p>
      {loading && !data && <p className="muted">Loading analytics…</p>}
      {error && <p className="error">{error}</p>}
      {data && (
        <>
          <p className="muted small-note" aria-live="polite">
            Updated {new Date(data.summary.generatedAt).toLocaleTimeString()}
            {data.summary.pendingEvents > 0 && ` · ${data.summary.pendingEvents} new click${data.summary.pendingEvents === 1 ? '' : 's'} still being processed, refresh in a few seconds`}
          </p>
          <div className="tiles">
            <div className="card tile"><div className="muted">Total clicks</div><div className="hero">{data.summary.totalClicks}</div></div>
            <div className="card tile"><div className="muted">Unique visitors (daily, summed)</div><div className="hero">{data.summary.uniqueVisitors}</div></div>
          </div>
          <section className="card">
            <h3>Clicks over time</h3>
            {data.summary.totalClicks === 0
              ? <p className="muted">No clicks in this range yet. Open the short link to generate one.</p>
              : <BarChart bars={bars} valueLabel="clicks" />}
          </section>
          <div className="two-col">
            <section className="card"><h3>Top referrers</h3>
              <BreakdownList rows={data.referrers.map((r) => ({ label: r.referrer, value: r.clicks }))} empty="No referrer data yet." />
            </section>
            <section className="card"><h3>Devices</h3>
              <BreakdownList rows={(['desktop', 'mobile', 'tablet', 'bot', 'other'] as const).map((k) => ({ label: k, value: data.devices[k] }))} empty="No device data yet." />
            </section>
          </div>
        </>
      )}
    </>
  )
}
