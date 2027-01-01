import { useState, type FormEvent } from 'react'
import { api, ApiError, type Link } from './api'
import { toIso } from './dates'

export default function CreateLinkForm({ onCreated }: { onCreated: (l: Link) => void }) {
  const [url, setUrl] = useState('')
  const [alias, setAlias] = useState('')
  const [expires, setExpires] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!/^https?:\/\//i.test(url.trim())) { setError('URL must start with http:// or https://'); return }
    setBusy(true); setError('')
    try {
      const l = await api.createLink({ destinationUrl: url.trim(), customAlias: alias.trim() || undefined, expiresAt: toIso(expires) })
      setUrl(''); setAlias(''); setExpires(''); onCreated(l)
    } catch (err) {
      const fe = err instanceof ApiError ? Object.values(err.fieldErrors)[0] : undefined
      setError(fe ?? (err as Error).message)
    } finally { setBusy(false) }
  }

  return (
    <form className="create" onSubmit={submit}>
      <div className="create-bar">
        <input required aria-label="Destination URL" placeholder="Paste your long URL here" value={url} onChange={(e) => setUrl(e.target.value)} />
        <button type="submit" disabled={busy}>{busy ? 'Shortening…' : 'Shorten →'}</button>
      </div>
      <div className="create-options">
        <label>Custom alias (optional)<input placeholder="my-promo" value={alias} onChange={(e) => setAlias(e.target.value)} pattern="[A-Za-z0-9_\-]{3,32}" title="3-32 letters, digits, - or _" /></label>
        <label>Expires (optional)<input type="datetime-local" value={expires} onChange={(e) => setExpires(e.target.value)} /></label>
      </div>
      {error && <p className="error" role="alert">{error}</p>}
    </form>
  )
}
