import { useState, type FormEvent } from 'react'
import { api, ApiError, type TokenResponse } from './api'

export default function AuthForm({ onAuthenticated }: { onAuthenticated: (t: TokenResponse) => void }) {
  const [mode, setMode] = useState<'login' | 'register'>('login')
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
      <form className="card" onSubmit={submit}>
        <h1>RedirectX</h1>
        <p className="muted">{mode === 'login' ? 'Sign in to manage your links' : 'Create an account'}</p>
        <label>Email<input type="email" required value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="email" /></label>
        <label>Password<input type="password" required value={password} onChange={(e) => setPassword(e.target.value)}
          autoComplete={mode === 'login' ? 'current-password' : 'new-password'} /></label>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" disabled={busy}>{busy ? 'Please wait…' : mode === 'login' ? 'Sign in' : 'Create account'}</button>
        <button type="button" className="ghost" onClick={() => { setMode(mode === 'login' ? 'register' : 'login'); setError('') }}>
          {mode === 'login' ? 'No account? Register' : 'Have an account? Sign in'}
        </button>
      </form>
    </div>
  )
}
