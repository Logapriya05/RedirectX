// Horizontal single-hue bars with direct value labels: magnitude by length, the numbers stay readable without hover.
export default function BreakdownList({ rows, empty }: { rows: { label: string; value: number }[]; empty: string }) {
  const total = rows.reduce((s, r) => s + r.value, 0)
  if (total === 0) return <p className="muted">{empty}</p>
  const max = Math.max(...rows.map((r) => r.value))
  return (
    <ul className="breakdown">
      {rows.map((r) => (
        <li key={r.label}>
          <span className="bd-label" title={r.label}>{r.label}</span>
          <span className="bd-track"><span className="bd-bar" style={{ width: `${(r.value / max) * 100}%` }} /></span>
          <span className="bd-value">{r.value} <span className="muted">({Math.round((r.value / total) * 100)}%)</span></span>
        </li>
      ))}
    </ul>
  )
}
