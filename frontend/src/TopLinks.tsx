import { useEffect, useState } from 'react'
import { api, type TopLink } from './api'

const isoDay = (d: Date) => d.toISOString().slice(0, 10)

export default function TopLinks({ refreshKey }: { refreshKey: number }) {
  const [rows, setRows] = useState<TopLink[] | null>(null)
  const [error, setError] = useState('')
  useEffect(() => {
    api.topLinks(isoDay(new Date(Date.now() - 29 * 86400000)), isoDay(new Date()))
      .then(setRows).catch((e) => setError(e.message))
  }, [refreshKey])
  return (
    <section className="card">
      <h2>Top links <span className="muted small-note">last 30 days</span></h2>
      {error && <p className="error">{error}</p>}
      {!error && rows === null && <p className="muted">Loading…</p>}
      {rows?.length === 0 && <p className="muted">No clicks recorded yet.</p>}
      {rows && rows.length > 0 && (
        <ol className="top-links">
          {rows.map((r) => <li key={r.linkId}><code>/r/{r.shortCode}</code> <span className="truncate muted">{r.destinationUrl}</span> <strong>{r.clicks}</strong></li>)}
        </ol>
      )}
    </section>
  )
}
