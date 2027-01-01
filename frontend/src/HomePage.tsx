import { useCallback, useEffect, useState } from 'react'
import { api, type Link } from './api'
import CopyButton from './CopyButton'
import CreateLinkForm from './CreateLinkForm'
import Icon from './Icon'

const RECENT = 5

export default function HomePage({ onOpenAnalytics, onSeeAll }: { onOpenAnalytics: (l: Link) => void; onSeeAll: () => void }) {
  const [links, setLinks] = useState<Link[] | null>(null)
  const [created, setCreated] = useState<Link | null>(null)
  const [error, setError] = useState('')

  const load = useCallback(async () => {
    setError('')
    try { setLinks((await api.listLinks(0)).items.slice(0, RECENT)) } // the API returns newest first
    catch (e) { setError((e as Error).message) }
  }, [])
  useEffect(() => { load() }, [load])

  return (
    <div className="home">
      <h1 className="headline">Shorten your links, amplify your <span>reach.</span></h1>
      <CreateLinkForm onCreated={(l) => { setCreated(l); load() }} />
      {created && (
        <p className="created" role="status">Your short link is ready: <a href={created.shortUrl} target="_blank" rel="noreferrer">{created.shortUrl}</a> <CopyButton text={created.shortUrl} /></p>
      )}
      <section>
        <div className="row between">
          <h2>Recent links</h2>
          {links && links.length > 0 && <button className="ghost small" onClick={onSeeAll}>See all</button>}
        </div>
        {error && <p className="error">{error} <button className="ghost" onClick={load}>Retry</button></p>}
        {!error && links === null && <p className="muted">Loading links…</p>}
        {links?.length === 0 && <p className="muted">No links yet. Paste a URL above to create your first one.</p>}
        <ul className="recent">
          {links?.map((l) => (
            <li key={l.id} className="card">
              <span className="recent-icon"><Icon name="link" /></span>
              <div className="recent-text">
                <a href={l.shortUrl} target="_blank" rel="noreferrer">/r/{l.shortCode}</a>
                <span className="truncate muted" title={l.destinationUrl}>{l.destinationUrl}</span>
              </div>
              {l.effectiveStatus !== 'ACTIVE' && <span className={`badge ${l.effectiveStatus.toLowerCase()}`}>{l.effectiveStatus}</span>}
              <div className="recent-actions">
                <CopyButton text={l.shortUrl} />
                <button className="ghost small" onClick={() => onOpenAnalytics(l)}>Analytics</button>
              </div>
            </li>
          ))}
        </ul>
      </section>
    </div>
  )
}
