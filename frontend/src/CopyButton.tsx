import { useState } from 'react'

export default function CopyButton({ text }: { text: string }) {
  const [copied, setCopied] = useState(false)
  const copy = async () => {
    try { await navigator.clipboard.writeText(text) } catch { return } // blocked, or not HTTPS: never claim it was copied
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }
  return <button type="button" className="ghost small" aria-live="polite" onClick={copy}>{copied ? 'Copied' : 'Copy'}</button>
}
