// Dark is the default look. A visitor's choice is remembered on their device.
export type Theme = 'dark' | 'light'

const KEY = 'redirectx.theme'
const BROWSER_BAR: Record<Theme, string> = { dark: '#101713', light: '#F7F8F5' }

export const savedTheme = (): Theme => (localStorage.getItem(KEY) === 'light' ? 'light' : 'dark')

export function applyTheme(theme: Theme) {
  document.documentElement.dataset.theme = theme
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', BROWSER_BAR[theme])
}

export function saveTheme(theme: Theme) {
  localStorage.setItem(KEY, theme)
  applyTheme(theme)
}
