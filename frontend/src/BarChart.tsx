import { useState } from 'react'

export interface Bar { key: string; label: string; value: number }

// Single-series column chart: one hue (palette slot 1), no legend, recessive axis,
// 4px rounded data-ends on the baseline, 2px gaps, per-bar hover/focus tooltip,
// and a table view so no value is hover-only.
export default function BarChart({ bars, valueLabel, height = 220 }: { bars: Bar[]; valueLabel: string; height?: number }) {
  const [hover, setHover] = useState<number | null>(null)
  const [showTable, setShowTable] = useState(false)
  const max = Math.max(1, ...bars.map((b) => b.value))
  const W = 720, H = height, padL = 36, padB = 24, padT = 8
  const plotW = W - padL, plotH = H - padB - padT
  const slot = plotW / Math.max(1, bars.length)
  const barW = Math.max(1, slot - 2)
  const ticks = niceTicks(max)
  const top = ticks[ticks.length - 1]
  const y = (v: number) => padT + plotH - (v / top) * plotH
  const labelEvery = Math.ceil(bars.length / 8)

  return (
    <div className="chart">
      <div className="chart-plot">
        <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-label={`${valueLabel} bar chart`}>
          {ticks.map((t) => (
            <g key={t}>
              <line x1={padL} x2={W} y1={y(t)} y2={y(t)} className="grid" />
              <text x={padL - 6} y={y(t)} className="axis" textAnchor="end" dominantBaseline="middle">{t}</text>
            </g>
          ))}
          {bars.map((b, i) => {
            const x = padL + i * slot + 1
            const h = Math.max(0, y(0) - y(b.value))
            return (
              <g key={b.key}>
                {h > 0 && <path d={roundedTop(x, y(b.value), barW, h, Math.min(4, barW / 2))}
                  className={hover === i ? 'bar bar-hover' : 'bar'} />}
                {/* hit target spans the full slot height, larger than the painted mark */}
                <rect x={padL + i * slot} y={padT} width={slot} height={plotH} fill="transparent" tabIndex={0}
                  aria-label={`${b.label}: ${b.value} ${valueLabel}`}
                  onPointerEnter={() => setHover(i)} onPointerLeave={() => setHover(null)}
                  onFocus={() => setHover(i)} onBlur={() => setHover(null)} />
                {i % labelEvery === 0 && <text x={x + barW / 2} y={H - 6} className="axis" textAnchor="middle">{b.label}</text>}
              </g>
            )
          })}
        </svg>
        {hover !== null && bars[hover] && (
          <div className="tooltip" style={{ left: `${((padL + (hover + 0.5) * slot) / W) * 100}%` }}>
            <strong>{bars[hover].value}</strong> <span className="muted">{valueLabel}</span>
            <div className="muted">{bars[hover].label}</div>
          </div>
        )}
      </div>
      <button className="ghost small" onClick={() => setShowTable(!showTable)}>{showTable ? 'Hide table' : 'Show table'}</button>
      {showTable && (
        <div className="table-wrap"><table><thead><tr><th>Period</th><th>{valueLabel}</th></tr></thead>
          <tbody>{bars.map((b) => <tr key={b.key}><td>{b.label}</td><td>{b.value}</td></tr>)}</tbody></table></div>
      )}
    </div>
  )
}

function roundedTop(x: number, y: number, w: number, h: number, r: number) {
  const rr = Math.min(r, h)
  return `M${x},${y + h} V${y + rr} Q${x},${y} ${x + rr},${y} H${x + w - rr} Q${x + w},${y} ${x + w},${y + rr} V${y + h} Z`
}

function niceTicks(max: number): number[] {
  const step = Math.pow(10, Math.floor(Math.log10(max)))
  const unit = [1, 2, 5, 10].map((m) => m * step).find((s) => max / s <= 4) ?? step * 10
  const unitInt = Math.max(1, Math.round(unit))
  const out: number[] = []
  for (let t = 0; t <= max + unitInt - 1; t += unitInt) out.push(t)
  if (out[out.length - 1] < max) out.push(out[out.length - 1] + unitInt)
  return out
}
