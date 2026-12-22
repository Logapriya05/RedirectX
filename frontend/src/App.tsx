import { useEffect, useState } from 'react'
import { session, setUnauthorizedHandler, type Link, type TokenResponse } from './api'
import AuthForm from './AuthForm'
import LinksPage from './LinksPage'
import AnalyticsPage from './AnalyticsPage'
import ModerationPage from './ModerationPage'
import logoMark from './assets/logo-mark.webp'
import logoWordmark from './assets/logo-wordmark.webp'

export default function App() {
  const [auth, setAuth] = useState<TokenResponse | null>(session.get())
  const [selected, setSelected] = useState<Link | null>(null)
  const [view, setView] = useState<'links' | 'moderation'>('links')

  const logout = () => { session.clear(); setAuth(null); setSelected(null) }
  useEffect(() => setUnauthorizedHandler(logout), [])

  if (!auth) return <AuthForm onAuthenticated={(t) => { session.set(t); setAuth(t) }} />

  return (
    <div className="shell">
      <header className="topbar on-cream">
        <button className="brand" onClick={() => { setSelected(null); setView('links') }}>
          <img className="brand-mark" src={logoMark} alt="" width={260} height={161} />
          <img className="brand-word" src={logoWordmark} alt="RedirectX" width={420} height={78} />
        </button>
        {auth.user.role === 'ADMIN' && (
          <button className="ghost" onClick={() => { setSelected(null); setView(view === 'links' ? 'moderation' : 'links') }}>
            {view === 'links' ? 'Moderation' : 'My links'}
          </button>
        )}
        <span className="muted email">{auth.user.email}</span>
        <button className="ghost" onClick={logout}>Log out</button>
      </header>
      <main>
        {view === 'moderation' && auth.user.role === 'ADMIN'
          ? <ModerationPage />
          : selected
            ? <AnalyticsPage link={selected} onBack={() => setSelected(null)} />
            : <LinksPage onOpenAnalytics={setSelected} />}
      </main>
    </div>
  )
}
