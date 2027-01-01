import { useCallback, useEffect, useState } from 'react'
import { api, type AbuseReport } from './api'

// Admin-only queue of abuse reports. Destinations are shown as text, never as clickable links,
// so a moderator does not open a phishing page by accident.
export default function ModerationPage() {
  const [status, setStatus] = useState<'OPEN' | 'RESOLVED'>('OPEN')
  const [reports, setReports] = useState<AbuseReport[] | null>(null)
  const [total, setTotal] = useState(0)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')

  const load = useCallback(async () => {
    setError('')
    try { const r = await api.abuseReports(status, 0); setReports(r.items); setTotal(r.totalItems) }
    catch (e) { setError((e as Error).message) }
  }, [status])
  useEffect(() => { setReports(null); load() }, [load])

  const resolve = async (r: AbuseReport, action: 'DISABLE_LINK' | 'DISMISS') => {
    setNotice('')
    try {
      await api.resolveReport(r.id, action)
      setNotice(action === 'DISABLE_LINK' ? `Disabled /r/${r.shortCode} and closed its reports` : `Dismissed report #${r.id}`)
      load()
    } catch (e) { setNotice(`Error: ${(e as Error).message}`) }
  }

  return (
    <section className="card">
      <div className="row between">
        <h1>Abuse reports <span className="muted small-note">{total} {status.toLowerCase()}</span></h1>
        <label className="inline">Status
          <select value={status} onChange={(e) => setStatus(e.target.value as 'OPEN' | 'RESOLVED')}>
            <option>OPEN</option><option>RESOLVED</option>
          </select>
        </label>
      </div>
      {notice && <p className={notice.startsWith('Error') ? 'error' : 'success'} role="status">{notice}</p>}
      {error && <p className="error">{error}</p>}
      {!error && reports === null && <p className="muted">Loading reports…</p>}
      {reports?.length === 0 && <p className="muted">No {status.toLowerCase()} reports.</p>}
      {reports && reports.length > 0 && (
        <div className="table-wrap">
          <table className="stack">
            <thead><tr><th>Reported</th><th>Short link</th><th>Destination (not clickable)</th><th>Reason</th><th>Details</th><th>Link</th><th /></tr></thead>
            <tbody>
              {reports.map((r) => (
                <tr key={r.id}>
                  <td data-label="Reported">{new Date(r.createdAt).toLocaleString([], { dateStyle: 'short', timeStyle: 'short' })}</td>
                  <td><code>/r/{r.shortCode}</code>{r.openReportsForLink > 1 && <span className="muted"> ({r.openReportsForLink} open)</span>}</td>
                  <td className="truncate" title={r.destinationUrl}>{r.destinationUrl}</td>
                  <td data-label="Reason">{r.reason}</td>
                  <td className="truncate" title={r.details ?? ''}>{r.details ?? '—'}</td>
                  <td><span className={`badge ${r.linkStatus.toLowerCase()}`}>{r.linkStatus}</span></td>
                  <td className="actions">
                    {r.status === 'OPEN' ? (
                      <>
                        <button className="ghost small danger" onClick={() => resolve(r, 'DISABLE_LINK')}>Disable link</button>
                        <button className="ghost small" onClick={() => resolve(r, 'DISMISS')}>Dismiss</button>
                      </>
                    ) : <span className="muted">{r.resolution}</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  )
}
