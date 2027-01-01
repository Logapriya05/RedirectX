import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import '@fontsource-variable/manrope'
import './styles.css'
import App from './App'
import { applyTheme, savedTheme } from './theme'

applyTheme(savedTheme()) // before the first render, so the page does not change colour after it appears

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
