const LEG = 'M24 35 32.5 44Q36 47.5 41 47.5H57'

// The R's leg turns into the redirect arrow. Colours come from CSS so one drawing serves both themes.
// Same geometry as docs/brand/*.svg and assets/favicon.svg.
export function LogoMark({ size }: { size: number }) {
  return (
    <svg className="logo-mark" width={size} height={size} viewBox="3 1 64 64" fill="none" strokeWidth="8.5" strokeLinejoin="round" aria-hidden="true">
      <mask id="logo-gap" maskUnits="userSpaceOnUse" x="0" y="0" width="70" height="70">
        <path fill="#fff" d="M0 0h70v70H0z" /><path d={LEG} stroke="#000" strokeWidth="13.5" />
      </mask>
      <path className="logo-ink" mask="url(#logo-gap)" d="M10 58V8H31a13.5 13.5 0 0 1 0 27H10" />
      <path className="logo-arrow" d={LEG} />
      <path className="logo-arrow" strokeLinecap="round" d="M49 36 60.5 47.5 49 59" />
    </svg>
  )
}

export const Wordmark = () => <span className="wordmark">Redirect<span>X</span></span>
