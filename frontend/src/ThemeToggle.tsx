import { useState } from 'react'
import Icon from './Icon'
import { savedTheme, saveTheme } from './theme'

export default function ThemeToggle() {
  const [theme, setTheme] = useState(savedTheme)
  const next = theme === 'dark' ? 'light' : 'dark'
  return (
    <button type="button" className="quiet" aria-label={`Switch to ${next} theme`} onClick={() => { saveTheme(next); setTheme(next) }}>
      <Icon name={next === 'light' ? 'sun' : 'moon'} /><span className="btn-text">{next === 'light' ? 'Light theme' : 'Dark theme'}</span>
    </button>
  )
}
