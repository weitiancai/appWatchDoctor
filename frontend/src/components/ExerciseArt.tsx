import React from 'react'

/**
 * Hand-drawn stick-figure illustrations for each exercise (no external images).
 * Backend sends an "image" key per workout item; unknown keys fall back to "walk".
 */
const F = {
  fill: 'none',
  stroke: '#0b7a75',
  strokeWidth: 5,
  strokeLinecap: 'round' as const,
  strokeLinejoin: 'round' as const
}
const G = { ...F, stroke: '#b9c8d0', strokeWidth: 4.5 }
const A = { fill: 'none', stroke: '#e8641a', strokeWidth: 3, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const }

function Head({ x, y, ghost }: { x: number; y: number; ghost?: boolean }) {
  const c = ghost ? '#b9c8d0' : '#0b7a75'
  return <circle cx={x} cy={y} r={8} fill="#fff" stroke={c} strokeWidth={5} />
}

function Art({ id, children }: { id: string; children: React.ReactNode }) {
  return (
    <svg className="ex-art" viewBox="0 0 200 120" aria-label={id} role="img">
      <defs>
        <marker id={`m-${id}`} markerWidth="9" markerHeight="9" refX="5.5" refY="3" orient="auto">
          <path d="M0,0 L7,3 L0,6 Z" fill="#e8641a" />
        </marker>
      </defs>
      <line x1="12" y1="102" x2="188" y2="102" stroke="#e3eaef" strokeWidth="3" strokeLinecap="round" />
      {children}
    </svg>
  )
}

/** arrow path with marker referencing the art id */
const arr = (id: string, d: string) => <path d={d} {...A} markerEnd={`url(#m-${id})`} />

const ART: Record<string, (id: string) => React.ReactNode> = {
  dead_bug: (id) => (
    <>
      <Head x={42} y={84} />
      <path d="M52 88 L106 92" {...F} />
      <path d="M54 88 L62 52" {...F} />
      <path d="M106 92 L130 58 L150 72" {...F} />
      <path d="M50 88 L24 74" {...G} />
      <path d="M106 92 L132 66 L118 96" {...G} />
      {arr(id, 'M158 28 Q176 44 164 62')}
    </>
  ),
  plank: (id) => (
    <>
      <Head x={40} y={62} />
      <path d="M52 70 L116 78 L166 98" {...F} />
      <path d="M52 70 L66 98 L84 98" {...F} />
      {arr(id, 'M84 50 L150 60')}
    </>
  ),
  glute_bridge: (id) => (
    <>
      <Head x={30} y={86} />
      <path d="M40 92 L92 66 L128 58 L140 98" {...F} />
      <path d="M40 92 L100 94 L128 72 L140 98" {...G} />
      {arr(id, 'M90 86 L88 60')}
    </>
  ),
  bird_dog: (id) => (
    <>
      <Head x={40} y={62} />
      <path d="M50 72 L100 76" {...F} />
      <path d="M58 74 L62 100" {...F} />
      <path d="M98 78 L96 100" {...F} />
      <path d="M50 72 L22 62" {...F} />
      <path d="M102 76 L148 64" {...F} />
      <path d="M50 72 L28 86" {...G} />
      <path d="M102 76 L132 94" {...G} />
    </>
  ),
  walk: (id) => (
    <>
      <Head x={96} y={26} />
      <path d="M96 36 L94 64" {...F} />
      <path d="M94 64 L116 82 L124 100" {...F} />
      <path d="M94 64 L72 84 L62 100" {...F} />
      <path d="M96 42 L116 56 L120 70" {...F} />
      <path d="M96 42 L76 56 L72 70" {...F} />
      {arr(id, 'M138 42 L172 42')}
    </>
  ),
  squat: (id) => (
    <>
      <Head x={70} y={24} ghost />
      <path d="M70 34 L70 62 L68 100" {...G} />
      <Head x={86} y={44} />
      <path d="M86 54 L84 78" {...F} />
      <path d="M84 78 L110 80 L106 100" {...F} />
      <path d="M86 58 L112 60" {...F} />
      {arr(id, 'M130 40 L118 64')}
    </>
  ),
  pushup: (id) => (
    <>
      <Head x={40} y={64} />
      <path d="M52 72 L112 80 L164 98" {...F} />
      <path d="M52 72 L56 98" {...F} />
      <path d="M52 72 L68 96" {...G} />
      {arr(id, 'M78 46 L72 72')}
    </>
  ),
  row: (id) => (
    <>
      <Head x={52} y={32} />
      <path d="M60 42 L104 62" {...F} />
      <path d="M104 62 L118 84 L112 100" {...F} />
      <path d="M66 48 L80 86" {...F} />
      <path d="M80 86 L96 100" {...F} />
      {arr(id, 'M84 88 L102 68')}
    </>
  ),
  walk_bike: (id) => (
    <>
      <circle cx={56} cy={86} r={16} {...F} />
      <circle cx={144} cy={86} r={16} {...F} />
      <path d="M56 86 L84 60 L120 60 L144 86" {...F} />
      <path d="M120 60 L124 44" {...F} />
      <path d="M84 60 L78 46 L94 46" {...F} />
      <Head x={100} y={26} />
      <path d="M98 36 L86 56" {...F} />
      <path d="M98 38 L122 44" {...F} />
      <path d="M86 58 L106 74 L100 88" {...F} />
    </>
  ),
  stretch: (id) => (
    <>
      <Head x={52} y={56} />
      <path d="M58 64 L86 92" {...F} />
      <path d="M86 92 L158 94" {...F} />
      <path d="M62 68 L140 90" {...F} />
      <path d="M60 62 L58 94" {...G} />
      {arr(id, 'M108 62 L124 82')}
    </>
  ),
  side_plank: (id) => (
    <>
      <Head x={42} y={52} />
      <path d="M52 62 L112 78 L160 96" {...F} />
      <path d="M52 62 L64 96 L80 98" {...F} />
      <path d="M54 60 L50 28" {...F} />
      {arr(id, 'M86 46 L142 58')}
    </>
  ),
  crunch: (id) => (
    <>
      <Head x={52} y={62} />
      <path d="M60 68 L96 94" {...F} />
      <path d="M96 94 L130 58 L146 96" {...F} />
      <path d="M64 70 L112 62" {...F} />
      <Head x={36} y={92} ghost />
      <path d="M44 94 L96 94" {...G} />
      {arr(id, 'M40 80 L50 58')}
    </>
  ),
  leg_raise: (id) => (
    <>
      <Head x={32} y={84} />
      <path d="M40 90 L92 92" {...F} />
      <path d="M92 92 L92 54 L124 54" {...F} />
      <path d="M92 92 L126 80 L150 84" {...G} />
      {arr(id, 'M148 40 Q162 58 152 74')}
    </>
  ),
  split_squat: (id) => (
    <>
      <Head x={86} y={24} />
      <path d="M86 34 L86 64" {...F} />
      <path d="M86 64 L116 66 L118 100" {...F} />
      <path d="M86 64 L62 82 L44 98" {...F} />
      {arr(id, 'M112 36 L108 56')}
    </>
  ),
  single_leg_bridge: (id) => (
    <>
      <Head x={28} y={86} />
      <path d="M38 92 L90 68 L122 62 L134 98" {...F} />
      <path d="M90 68 L142 40" {...F} />
      {arr(id, 'M82 86 L80 70')}
    </>
  ),
  walk_run: (id) => (
    <>
      <Head x={94} y={24} />
      <path d="M96 34 L88 62" {...F} />
      <path d="M88 62 L112 76 L118 96" {...F} />
      <path d="M88 62 L64 80 L46 68" {...F} />
      <path d="M96 40 L116 48" {...F} />
      <path d="M96 40 L72 48" {...F} />
      <line x1="14" y1="46" x2="34" y2="46" {...G} />
      <line x1="8" y1="60" x2="28" y2="60" {...G} />
      <line x1="16" y1="74" x2="32" y2="74" {...G} />
      {arr(id, 'M142 30 L174 30')}
    </>
  ),
  stroll: (id) => (
    <>
      <Head x={98} y={26} />
      <path d="M98 36 L96 64" {...F} />
      <path d="M96 64 L112 82 L118 100" {...F} />
      <path d="M96 64 L80 84 L70 100" {...F} />
      <path d="M98 42 L108 58 L104 70" {...F} />
      <path d="M98 42 L86 58 L82 70" {...F} />
      {arr(id, 'M142 48 L168 48')}
    </>
  ),
  meal_prep: () => (
    <>
      <rect x="58" y="24" width="84" height="72" rx="9" {...F} />
      <rect x="86" y="16" width="28" height="14" rx="4" {...F} />
      <path d="M74 46 L80 52 L92 40" {...F} />
      <line x1="102" y1="46" x2="128" y2="46" {...G} />
      <path d="M74 64 L80 70 L92 58" {...F} />
      <line x1="102" y1="64" x2="128" y2="64" {...G} />
      <path d="M74 82 L80 88 L92 76" {...F} />
      <line x1="102" y1="82" x2="128" y2="82" {...G} />
    </>
  )
}

export default function ExerciseArt({ id }: { id?: string }) {
  const key = id && ART[id] ? id : 'walk'
  return (
    <div className="ex-art-wrap">
      <Art id={key}>{ART[key](key)}</Art>
    </div>
  )
}
