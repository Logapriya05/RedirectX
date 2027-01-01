import { useEffect, useState } from 'react'
import { session, setUnauthorizedHandler, type TokenResponse } from './api'
import AnalyticsPage, { type AnalyticsTarget } from './AnalyticsPage'
import AuthForm from './AuthForm'
import { LogoMark, Wordmark } from './Brand'
import HomePage from './HomePage'
import Icon from './Icon'
import LinksPage from './LinksPage'
import ModerationPage from './ModerationPage'
import ThemeToggle from './ThemeToggle'
import TopLinks from './TopLinks'

type View = 'home' | 'links' | 'analytics' | 'moderation'

const NAV = [
  { view: 'home', label: 'Home', icon: 'home' },
  { view: 'links', label: 'My links', icon: 'link' },
  { view: 'analytics', label: 'Analytics', icon: 'chart' },
  { view: 'moderation', label: 'Moderation', icon: 'shield' },
] as const

export default function App() {
  const [auth, setAuth] = useState<TokenResponse | null>(session.get())
  const [view, setView] = useState<View>('home')
  const [selected, setSelected] = useState<AnalyticsTarget | null>(null) // open link; its analytics cover the current view

  const go = (v: View) => { setSelected(null); setView(v) }
  const logout = () => { session.clear(); setAuth(null); setSelected(null); setView('home') }
  useEffect(() => setUnauthorizedHandler(logout), [])

  if (!auth) return <AuthForm onAuthenticated={(t) => { session.set(t); setAuth(t) }} />

  // Hiding the tab is only for tidiness: the server checks the ADMIN role on every moderation call
  const nav = NAV.filter((n) => n.view !== 'moderation' || auth.user.role === 'ADMIN')
  const current = selected ? 'analytics' : view

  return (
    <div className="shell">
      <header className="sidebar">
        <button className="brand" aria-label="RedirectX home" onClick={() => go('home')}><LogoMark size={34} /><Wordmark /></button>
        <nav aria-label="Main">
          {nav.map((n) => (
            <button key={n.view} className="nav-item" aria-current={current === n.view ? 'page' : undefined} onClick={() => go(n.view)}>
              <Icon name={n.icon} />{n.label}
            </button>
          ))}
        </nav>
        <div className="sidebar-foot">
          <span className="muted email" title={auth.user.email}>{auth.user.email}</span>
          <ThemeToggle />
          <button className="quiet" aria-label="Log out" onClick={logout}><Icon name="logout" /><span className="btn-text">Log out</span></button>
        </div>
      </header>
      <main>
        {selected ? <AnalyticsPage link={selected} onBack={() => setSelected(null)} />
          : view === 'home' ? <HomePage onOpenAnalytics={setSelected} onSeeAll={() => go('links')} />
          : view === 'links' ? <LinksPage onOpenAnalytics={setSelected} onCreate={() => go('home')} />
          : view === 'analytics' ? <><h1>Analytics</h1><TopLinks onOpen={setSelected} /></>
          : <ModerationPage />}
      </main>
    </div>
  )
}
