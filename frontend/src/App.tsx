import { useEffect, useState } from 'react'
import { session, setUnauthorizedHandler, type Link, type TokenResponse } from './api'
import AuthForm from './AuthForm'
import LinksPage from './LinksPage'
import AnalyticsPage from './AnalyticsPage'

export default function App() {
  const [auth, setAuth] = useState<TokenResponse | null>(session.get())
  const [selected, setSelected] = useState<Link | null>(null)

  const logout = () => { session.clear(); setAuth(null); setSelected(null) }
  useEffect(() => setUnauthorizedHandler(logout), [])

  if (!auth) return <AuthForm onAuthenticated={(t) => { session.set(t); setAuth(t) }} />

  return (
    <div className="shell">
      <header className="topbar">
        <button className="brand" onClick={() => setSelected(null)}>RedirectX</button>
        <span className="muted">{auth.user.email}</span>
        <button className="ghost" onClick={logout}>Log out</button>
      </header>
      <main>
        {selected
          ? <AnalyticsPage link={selected} onBack={() => setSelected(null)} />
          : <LinksPage onOpenAnalytics={setSelected} />}
      </main>
    </div>
  )
}
