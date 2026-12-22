import { useState, type FormEvent } from 'react'
import { api, ApiError, type ReportReason } from './api'

const REASONS: { value: ReportReason; label: string }[] = [
  { value: 'PHISHING', label: 'Phishing or scam' },
  { value: 'MALWARE', label: 'Malware or harmful download' },
  { value: 'SPAM', label: 'Spam' },
  { value: 'ILLEGAL', label: 'Illegal content' },
  { value: 'OTHER', label: 'Something else' },
]

// Accepts a bare code, "/r/code" or a full short URL, so people can paste whatever they were sent.
export const toShortCode = (input: string) => input.trim().replace(/[?#].*$/, '').replace(/\/+$/, '').split('/').pop() ?? ''

/** Public form, no account needed. Rate-limited per IP on the server. */
export default function ReportForm({ onDone }: { onDone: () => void }) {
  const [link, setLink] = useState('')
  const [reason, setReason] = useState<ReportReason>('PHISHING')
  const [details, setDetails] = useState('')
  const [state, setState] = useState<'idle' | 'busy' | 'sent'>('idle')
  const [error, setError] = useState('')

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const shortCode = toShortCode(link)
    if (!shortCode) { setError('Paste the short link you want to report'); return }
    setState('busy'); setError('')
    try {
      await api.reportLink({ shortCode, reason, details: details.trim() || undefined })
      setState('sent')
    } catch (err) {
      const msg = err instanceof ApiError && err.status === 429 ? 'Too many reports from your network. Please try again later.' : (err as Error).message
      setError(msg); setState('idle')
    }
  }

  if (state === 'sent') {
    return (
      <div className="card">
        <h2>Thanks, report received</h2>
        <p className="muted">A moderator will review it. Links found to be harmful are disabled for everyone.</p>
        <button type="button" onClick={onDone}>Back to sign in</button>
      </div>
    )
  }

  return (
    <form className="card" onSubmit={submit}>
      <h2>Report a link</h2>
      <p className="muted">Seen a RedirectX short link used for phishing, malware or spam? Tell us. No account needed.</p>
      <label>Short link<input required value={link} onChange={(e) => setLink(e.target.value)} placeholder="https://…/r/abc1234" /></label>
      <label>Reason
        <select value={reason} onChange={(e) => setReason(e.target.value as ReportReason)}>
          {REASONS.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}
        </select>
      </label>
      <label>Details (optional)<textarea maxLength={1000} rows={3} value={details} onChange={(e) => setDetails(e.target.value)} /></label>
      {error && <p className="error" role="alert">{error}</p>}
      <button type="submit" disabled={state === 'busy'}>{state === 'busy' ? 'Sending…' : 'Send report'}</button>
      <button type="button" className="ghost" onClick={onDone}>Cancel</button>
    </form>
  )
}
