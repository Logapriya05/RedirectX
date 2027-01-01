import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { api, type Link, type Page } from './api'
import CopyButton from './CopyButton'
import { toIso } from './dates'

const fmt = (iso: string | null) => (iso ? new Date(iso).toLocaleString([], { dateStyle: 'short', timeStyle: 'short' }) : '—')

export default function LinksPage({ onOpenAnalytics, onCreate }: { onOpenAnalytics: (l: Link) => void; onCreate: () => void }) {
  const [data, setData] = useState<Page<Link> | null>(null)
  const [page, setPage] = useState(0)
  const [status, setStatus] = useState('')
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState('')
  const [notice, setNotice] = useState('')
  const [editing, setEditing] = useState<Link | null>(null)

  const load = useCallback(async () => {
    setLoading(true); setLoadError('')
    try { setData(await api.listLinks(page, status || undefined)) }
    catch (e) { setLoadError((e as Error).message) }
    finally { setLoading(false) }
  }, [page, status])
  useEffect(() => { load() }, [load])

  const act = async (fn: () => Promise<unknown>, msg: string) => {
    setNotice('')
    try { await fn(); setNotice(msg); await load() }
    catch (e) { setNotice(`Error: ${(e as Error).message}`) }
  }

  return (
    <>
      <div className="row between">
        <h1>My links</h1>
        <button onClick={onCreate}>New link</button>
      </div>
      <section className="card">
        <div className="row between">
          <h2>All links</h2>
          <label className="inline">Status
            <select value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}>
              <option value="">All</option><option>ACTIVE</option><option>EXPIRED</option><option>DISABLED</option>
            </select>
          </label>
        </div>
        {notice && <p className={notice.startsWith('Error') ? 'error' : 'success'} role="status">{notice}</p>}
        {loading && <p className="muted">Loading links…</p>}
        {loadError && <p className="error">{loadError} <button className="ghost" onClick={load}>Retry</button></p>}
        {!loading && !loadError && data?.items.length === 0 && <p className="muted">{status ? 'No links with this status.' : 'No links yet. Choose New link to create your first one.'}</p>}
        {!loading && !loadError && data && data.items.length > 0 && (
          <div className="table-wrap">
            <table className="stack">
              <thead><tr><th>Short link</th><th>Destination</th><th>Status</th><th>Expires</th><th>Created</th><th /></tr></thead>
              <tbody>
                {data.items.map((l) => (
                  <tr key={l.id}>
                    <td><a href={l.shortUrl} target="_blank" rel="noreferrer">/r/{l.shortCode}</a>
                      <CopyButton text={l.shortUrl} /></td>
                    <td className="truncate" title={l.destinationUrl}>{l.destinationUrl}</td>
                    <td><span className={`badge ${l.effectiveStatus.toLowerCase()}`}>{l.effectiveStatus}</span></td>
                    <td data-label="Expires">{fmt(l.expiresAt)}</td>
                    <td data-label="Created">{fmt(l.createdAt)}</td>
                    <td className="actions">
                      <button className="ghost small" onClick={() => onOpenAnalytics(l)}>Analytics</button>
                      <button className="ghost small" onClick={() => setEditing(l)}>Edit</button>
                      {l.status === 'ACTIVE' && <button className="ghost small" onClick={() => act(() => api.disableLink(l.id), 'Link disabled')}>Disable</button>}
                      <button className="ghost small danger" onClick={() => { if (confirmDelete(l)) act(() => api.deleteLink(l.id), 'Link deleted') }}>Delete</button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {data && data.totalPages > 1 && (
          <div className="row pager">
            <button className="ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
            <span className="muted">Page {page + 1} of {data.totalPages}</span>
            <button className="ghost" disabled={page + 1 >= data.totalPages} onClick={() => setPage(page + 1)}>Next</button>
          </div>
        )}
      </section>
      {editing && <EditDialog link={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); setNotice('Link updated'); load() }} />}
    </>
  )
}

// Native confirm is fine for a destructive action in a modest MVP UI
const confirmDelete = (l: Link) => window.confirm(`Delete /r/${l.shortCode}? The code will not be reusable.`)

function EditDialog({ link, onClose, onSaved }: { link: Link; onClose: () => void; onSaved: () => void }) {
  const [url, setUrl] = useState(link.destinationUrl)
  const [expires, setExpires] = useState('')
  const [clearExpiry, setClearExpiry] = useState(false)
  const [error, setError] = useState('')

  const save = async (e: FormEvent) => {
    e.preventDefault(); setError('')
    try {
      await api.updateLink(link.id, {
        destinationUrl: url !== link.destinationUrl ? url.trim() : undefined,
        expiresAt: clearExpiry ? undefined : toIso(expires),
        clearExpiry: clearExpiry || undefined,
      })
      onSaved()
    } catch (err) { setError((err as Error).message) }
  }

  return (
    <div className="backdrop" onClick={onClose}>
      <form className="card dialog" onClick={(e) => e.stopPropagation()} onSubmit={save}>
        <h2>Edit /r/{link.shortCode}</h2>
        <label>Destination URL<input required value={url} onChange={(e) => setUrl(e.target.value)} /></label>
        <label>New expiry<input type="datetime-local" value={expires} disabled={clearExpiry} onChange={(e) => setExpires(e.target.value)} /></label>
        <label className="check"><input type="checkbox" checked={clearExpiry} onChange={(e) => setClearExpiry(e.target.checked)} /> Remove expiry</label>
        <p className="muted">Current expiry: {fmt(link.expiresAt)}</p>
        {error && <p className="error" role="alert">{error}</p>}
        <div className="row"><button type="submit">Save</button><button type="button" className="ghost" onClick={onClose}>Cancel</button></div>
      </form>
    </div>
  )
}
