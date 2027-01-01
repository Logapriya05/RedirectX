import { useState, type FormEvent } from 'react'
import { api, ApiError, type TokenResponse } from './api'
import { LogoMark, Wordmark } from './Brand'
import ReportForm from './ReportForm'
import ThemeToggle from './ThemeToggle'

export default function AuthForm({ onAuthenticated }: { onAuthenticated: (t: TokenResponse) => void }) {
  const [mode, setMode] = useState<'login' | 'register' | 'report'>(window.location.hash === '#report' ? 'report' : 'login')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (mode === 'register' && password.length < 8) { setError('Password must be at least 8 characters'); return }
    setBusy(true); setError('')
    try {
      onAuthenticated(mode === 'login' ? await api.login(email, password) : await api.register(email, password))
    } catch (err) {
      const fe = err instanceof ApiError ? Object.values(err.fieldErrors)[0] : undefined
      setError(fe ?? (err as Error).message)
    } finally { setBusy(false) }
  }

  return (
    <div className="auth">
      <div className="auth-brand">
        <LogoMark size={132} />
        <h1><Wordmark /></h1>
        <p className="tagline">Shorten. Share. Connect.</p>
      </div>
      <div className="auth-panel">
        <div className="auth-theme"><ThemeToggle /></div>
        {mode === 'report' ? <ReportForm onDone={() => { setMode('login'); window.location.hash = '' }} /> : <>
        <form className="card" onSubmit={submit}>
          <h2>{mode === 'login' ? 'Sign in' : 'Create an account'}</h2>
          <p className="muted">{mode === 'login' ? 'Manage your short links and see their clicks.' : 'Use a password of at least 8 characters.'}</p>
          <label>Email<input type="email" required value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" /></label>
          <label>Password<input type="password" required value={password} onChange={(e) => setPassword(e.target.value)}
            autoComplete={mode === 'login' ? 'current-password' : 'new-password'} /></label>
          {error && <p className="error" role="alert">{error}</p>}
          <button type="submit" disabled={busy}>{busy ? 'Please wait…' : mode === 'login' ? 'Sign in' : 'Create account'}</button>
          <button type="button" className="ghost" onClick={() => { setMode(mode === 'login' ? 'register' : 'login'); setError('') }}>
            {mode === 'login' ? 'No account? Register' : 'Have an account? Sign in'}
          </button>
        </form>
        <button type="button" className="ghost small" onClick={() => { setMode('report'); setError('') }}>Report an abusive link</button>
        </>}
      </div>
    </div>
  )
}
