import React, { useEffect, useMemo, useRef, useState } from 'react'

export type Pt = { date: string; value: number | null }

function useWidth<T extends HTMLElement>(): [React.RefObject<T>, number] {
  const ref = useRef<T>(null)
  const [w, setW] = useState(600)
  useEffect(() => {
    if (!ref.current) return
    const el = ref.current
    const update = () => setW(Math.max(220, el.clientWidth))
    update()
    const ro = new ResizeObserver(update)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])
  return [ref, w]
}

export function Sparkline({ values, color = '#0b7a75', height = 40 }: { values: number[]; color?: string; height?: number }) {
  const w = 120
  const clean = values.filter((v) => v !== null && v !== undefined && !Number.isNaN(v))
  if (clean.length < 2) return <div className="spark-empty" style={{ height }} />
  const min = Math.min(...clean)
  const max = Math.max(...clean)
  const span = max - min || 1
  const stepX = w / (clean.length - 1)
  const pts = clean.map((v, i) => [i * stepX, height - 4 - ((v - min) / span) * (height - 8)] as const)
  const d = pts.map((p, i) => `${i === 0 ? 'M' : 'L'}${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(' ')
  const area = `${d} L${w},${height} L0,${height} Z`
  const id = useMemo(() => 'sp' + Math.random().toString(36).slice(2, 8), [])
  return (
    <svg className="spark" viewBox={`0 0 ${w} ${height}`} preserveAspectRatio="none" style={{ height, width: '100%' }}>
      <defs>
        <linearGradient id={id} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={color} stopOpacity="0.22" />
          <stop offset="100%" stopColor={color} stopOpacity="0" />
        </linearGradient>
      </defs>
      <path d={area} fill={`url(#${id})`} />
      <path d={d} fill="none" stroke={color} strokeWidth="2" strokeLinejoin="round" strokeLinecap="round" />
    </svg>
  )
}

export function LineChart({
  points,
  height = 260,
  color = '#0b7a75',
  unit = '',
  precision = 0,
  target,
  targetLabel,
  baseline
}: {
  points: Pt[]
  height?: number
  color?: string
  unit?: string
  precision?: number
  target?: number | null
  targetLabel?: string
  baseline?: number | null
}) {
  const [boxRef, width] = useWidth<HTMLDivElement>()
  const [hover, setHover] = useState<number | null>(null)

  const clean = points.filter((p) => p.value !== null && p.value !== undefined && !Number.isNaN(p.value as number)) as { date: string; value: number }[]
  const padL = 46, padR = 14, padT = 14, padB = 26
  const innerW = Math.max(10, width - padL - padR)
  const innerH = height - padT - padB

  if (clean.length === 0) {
    return (
      <div ref={boxRef} className="chart-empty" style={{ height }}>
        暂无数据
      </div>
    )
  }

  const vals = clean.map((p) => p.value)
  if (target !== null && target !== undefined) vals.push(target)
  if (baseline !== null && baseline !== undefined) vals.push(baseline)
  let min = Math.min(...vals)
  let max = Math.max(...vals)
  if (min === max) { min -= 1; max += 1 }
  const pad = (max - min) * 0.12
  min -= pad
  max += pad

  const x = (i: number) => padL + (clean.length === 1 ? innerW / 2 : (i / (clean.length - 1)) * innerW)
  const y = (v: number) => padT + innerH - ((v - min) / (max - min)) * innerH

  const line = clean.map((p, i) => `${i === 0 ? 'M' : 'L'}${x(i).toFixed(1)},${y(p.value).toFixed(1)}`).join(' ')
  const area = `${line} L${x(clean.length - 1).toFixed(1)},${padT + innerH} L${x(0).toFixed(1)},${padT + innerH} Z`
  const gid = useMemo(() => 'lg' + Math.random().toString(36).slice(2, 8), [])

  const ticks = 4
  const yTicks = Array.from({ length: ticks + 1 }, (_, i) => min + ((max - min) * i) / ticks)
  const xIdx = clean.length <= 1 ? [0] : [0, Math.floor((clean.length - 1) / 2), clean.length - 1]

  const onMove = (e: React.MouseEvent<SVGSVGElement>) => {
    const rect = e.currentTarget.getBoundingClientRect()
    const rx = ((e.clientX - rect.left) / rect.width) * width
    const rel = (rx - padL) / innerW
    const idx = Math.max(0, Math.min(clean.length - 1, Math.round(rel * (clean.length - 1))))
    setHover(idx)
  }

  const hv = hover !== null ? clean[hover] : null

  return (
    <div className="chart-wrap" ref={boxRef} style={{ height }}>
      <svg width={width} height={height} onMouseMove={onMove} onMouseLeave={() => setHover(null)} style={{ display: 'block' }}>
        <defs>
          <linearGradient id={gid} x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor={color} stopOpacity="0.20" />
            <stop offset="100%" stopColor={color} stopOpacity="0" />
          </linearGradient>
        </defs>
        {yTicks.map((t, i) => (
          <g key={i}>
            <line x1={padL} x2={padL + innerW} y1={y(t)} y2={y(t)} stroke="#e9eef2" strokeDasharray={i === 0 ? '' : '3 4'} />
            <text x={padL - 8} y={y(t) + 4} textAnchor="end" className="axis-text">{Number(t).toFixed(precision > 0 ? Math.min(precision, 1) : 0)}</text>
          </g>
        ))}
        {baseline !== null && baseline !== undefined && (
          <g>
            <line x1={padL} x2={padL + innerW} y1={y(baseline)} y2={y(baseline)} stroke="#8b98a5" strokeDasharray="5 5" strokeWidth="1" />
            <text x={padL + 4} y={y(baseline) - 5} className="axis-text">{targetLabel ? '' : '基线 '}{''}</text>
          </g>
        )}
        {target !== null && target !== undefined && (
          <g>
            <line x1={padL} x2={padL + innerW} y1={y(target)} y2={y(target)} stroke="#d93025" strokeDasharray="6 4" strokeWidth="1.2" />
            <text x={padL + innerW - 4} y={y(target) - 6} textAnchor="end" className="axis-text target-text">{targetLabel || '目标'}</text>
          </g>
        )}
        <path d={area} fill={`url(#${gid})`} />
        <path d={line} fill="none" stroke={color} strokeWidth="2.2" strokeLinejoin="round" strokeLinecap="round" />
        {clean.length <= 40 && clean.map((p, i) => (
          <circle key={i} cx={x(i)} cy={y(p.value)} r={hover === i ? 4.5 : 2.4} fill="#fff" stroke={color} strokeWidth="2" />
        ))}
        {xIdx.map((i) => (
          <text key={i} x={x(i)} y={height - 6} textAnchor={i === 0 ? 'start' : i === clean.length - 1 ? 'end' : 'middle'} className="axis-text">
            {clean[i].date.slice(5)}
          </text>
        ))}
        {hv && hover !== null && (
          <g>
            <line x1={x(hover)} x2={x(hover)} y1={padT} y2={padT + innerH} stroke="#b8c4ce" strokeDasharray="3 3" />
            <circle cx={x(hover)} cy={y(hv.value)} r="5" fill={color} stroke="#fff" strokeWidth="2" />
          </g>
        )}
      </svg>
      {hv && hover !== null && (
        <div className="chart-tip" style={{ left: Math.min(Math.max(x(hover) - 60, 4), Math.max(4, width - 130)), top: 4 }}>
          <div className="tip-date">{hv.date}</div>
          <div className="tip-val">{Number(hv.value).toFixed(precision)} {unit}</div>
        </div>
      )}
    </div>
  )
}

export function Bars({ items, color = '#0b7a75', height = 120, unit = '' }: { items: { label: string; value: number }[]; color?: string; height?: number; unit?: string }) {
  if (!items.length) return <div className="chart-empty" style={{ height }}>暂无数据</div>
  const max = Math.max(...items.map((i) => i.value), 1)
  return (
    <div className="bars" style={{ height }}>
      {items.map((it, i) => (
        <div className="bar-col" key={i} title={`${it.label}: ${it.value}${unit}`}>
          <div className="bar-track">
            <div className="bar-fill" style={{ height: `${Math.max(2, (it.value / max) * 100)}%`, background: color }} />
          </div>
          <div className="bar-label">{it.label}</div>
        </div>
      ))}
    </div>
  )
}

/** Horizontal progress bar */
export function Progress({ value, color = '#0b7a75' }: { value: number; color?: string }) {
  const v = Math.max(0, Math.min(1, value || 0))
  return (
    <div className="progress">
      <div className="progress-fill" style={{ width: `${v * 100}%`, background: color }} />
    </div>
  )
}
