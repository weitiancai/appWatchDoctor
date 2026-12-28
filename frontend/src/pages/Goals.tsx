import { useEffect, useMemo, useState } from 'react'
import { api, fmt, todayStr } from '../api'
import { LineChart, Progress } from '../components/Chart'
import { GOAL_METRICS, metricLabel } from '../labels'

function tone(v: string): string {
  switch (v) {
    case 'REACHED': case 'ON_TRACK': return 'good'
    case 'ACHIEVABLE': return 'teal'
    case 'AGGRESSIVE': return 'warn'
    case 'UNREALISTIC': return 'urgent'
    default: return 'muted'
  }
}
const TONE_HEX: Record<string, string> = { good: '#12a150', teal: '#0b7a75', warn: '#e8641a', urgent: '#d93025', muted: '#8b98a5' }

export default function Goals() {
  const [goals, setGoals] = useState<any[]>([])
  const [detail, setDetail] = useState<any>(null)
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [form, setForm] = useState({ metric: 'weight_kg', targetValue: '', targetDate: todayStr(90), note: '' })
  const [editing, setEditing] = useState<any>(null)
  const [saving, setSaving] = useState(false)

  const load = () => {
    api('/goals').then((rows) => {
      setGoals(rows)
      if (rows.length && !detail) open(rows[0].id)
      if (rows.length && detail && !rows.find((r: any) => r.id === detail.id)) open(rows[0].id)
    }).catch((e) => setErr(e.message))
  }
  const open = (id: number) => api(`/goals/${id}`).then(setDetail).catch((e) => setErr(e.message))

  useEffect(load, [])

  const submit = async (e: React.FormEvent) => {
    e.preventDefault()
    setErr(''); setMsg(''); setSaving(true)
    try {
      const body = {
        metric: form.metric,
        targetValue: Number(form.targetValue),
        targetDate: form.targetDate,
        startDate: todayStr(0),
        note: form.note
      }
      if (editing) {
        await api(`/goals/${editing.id}`, { method: 'PUT', body: { ...body, startDate: editing.startDate, status: editing.status } })
        setMsg('目标已更新')
      } else {
        const r = await api('/goals', { method: 'POST', body })
        setMsg('目标已创建')
        open(r.id)
      }
      setEditing(null)
      setForm({ metric: 'weight_kg', targetValue: '', targetDate: todayStr(90), note: '' })
      load()
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setSaving(false)
    }
  }

  const remove = async (id: number) => {
    if (!confirm('删除这个目标？')) return
    await api(`/goals/${id}`, { method: 'DELETE' })
    setDetail(null)
    load()
  }
  const setStatus = async (g: any, status: string) => {
    await api(`/goals/${g.id}`, { method: 'PUT', body: { status } })
    open(g.id); load()
  }

  const chartPoints = useMemo(() => {
    if (!detail?.series) return []
    return detail.series.map((p: any) => ({ date: String(p.date).slice(5), value: p.value }))
  }, [detail])

  const ml = detail ? metricLabel(detail.metric) : { name: '', unit: '', precision: 1 }

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>目标</h1>
          <p className="sub">设定体重 / 体脂等目标，系统按你的历史趋势判断“有没有希望达成”</p>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      <div className="split">
        <div className="split-left">
          {goals.length === 0 && <div className="card empty-line">还没有目标，右侧表单可以新建。</div>}
          {goals.map((g: any) => {
            const m = metricLabel(g.metric)
            return (
              <button key={g.id} className={'report-item' + (detail?.id === g.id ? ' active' : '')} onClick={() => open(g.id)}>
                <div className="ri-top">
                  <span className={`dot ${g.verdict === 'REACHED' || g.verdict === 'ON_TRACK' ? 'good' : g.verdict === 'UNREALISTIC' ? 'urgent' : g.verdict === 'AGGRESSIVE' ? 'warn' : 'watch'}`} />
                  <span className="ri-title">{m.name} → {fmt(g.targetValue, m.precision)} {m.unit}</span>
                </div>
                <div className="ri-headline">
                  当前 {fmt(g.currentValue, m.precision)} · {g.targetDate} 前
                </div>
                <div className="ri-meta"><span className={`chip small ${tone(g.verdict)}`}>{g.verdictLabel}</span> {g.status !== 'active' ? '（已结束）' : ''}</div>
              </button>
            )
          })}

          <form className="card form" onSubmit={submit}>
            <div className="card-title"><span>{editing ? '编辑目标' : '新建目标'}</span>{editing && <button type="button" className="link" onClick={() => { setEditing(null); setForm({ metric: 'weight_kg', targetValue: '', targetDate: todayStr(90), note: '' }) }}>取消编辑</button>}</div>
            <label className="field"><span>指标</span>
              <select value={form.metric} onChange={(e) => setForm({ ...form, metric: e.target.value })}>
                {Array.from(new Set(GOAL_METRICS)).map((m) => <option key={m} value={m}>{metricLabel(m).name}（{metricLabel(m).unit}）</option>)}
              </select>
            </label>
            <label className="field"><span>目标值</span>
              <input type="number" step="0.1" required value={form.targetValue} onChange={(e) => setForm({ ...form, targetValue: e.target.value })} placeholder="例如 69" />
            </label>
            <label className="field"><span>目标日期</span>
              <input type="date" required value={form.targetDate} onChange={(e) => setForm({ ...form, targetDate: e.target.value })} />
            </label>
            <label className="field"><span>备注（可选）</span>
              <input value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} placeholder="例如：减脂期" />
            </label>
            <button className="btn primary block" disabled={saving}>{saving ? '保存中…' : editing ? '保存修改' : '创建目标'}</button>
            <p className="hint">起点值自动取该指标的最新测量值；评估基于最近最多 90 天的历史趋势（最小二乘线性回归）。</p>
          </form>
        </div>

        <div className="split-right">
          {!detail && <div className="card empty-line">选择左侧目标查看评估</div>}
          {detail && (
            <>
              <div className="card">
                <div className="card-title">
                  <span>{ml.name} · 目标 {fmt(detail.targetValue, ml.precision)} {ml.unit}（{detail.targetDate}）</span>
                  <span className={`chip ${tone(detail.verdict)}`}>{detail.verdictLabel}</span>
                </div>
                <div className="goal-big">
                  <div className="gb-num">{fmt(detail.currentValue, ml.precision)} <span>{ml.unit}</span></div>
                  <div className="gb-sub">起点 {fmt(detail.startValue, ml.precision)} · 进度 {detail.progressPct === null || detail.progressPct === undefined ? '--' : detail.progressPct + '%'} · 剩余 {detail.daysLeft} 天</div>
                </div>
                <Progress value={(detail.progressPct || 0) / 100} color={TONE_HEX[tone(detail.verdict)]} />
                <div className="verdict-box" style={{ borderColor: TONE_HEX[tone(detail.verdict)] }}>
                  <p><b>{detail.message}</b></p>
                  <p>{detail.advice}</p>
                  <div className="goal-stats">
                    <div><span>最近趋势</span><b>{detail.trendPerWeek === null || detail.trendPerWeek === undefined ? '--' : (detail.trendPerWeek > 0 ? '+' : '') + detail.trendPerWeek} {ml.unit}/周</b></div>
                    <div><span>按趋势预计</span><b>{detail.projectedValue === null || detail.projectedValue === undefined ? '--' : fmt(detail.projectedValue, ml.precision)} {ml.unit}</b></div>
                    <div><span>所需速度</span><b>{detail.requiredPerWeek === null || detail.requiredPerWeek === undefined ? '--' : (detail.requiredPerWeek > 0 ? '+' : '') + detail.requiredPerWeek} {ml.unit}/周</b></div>
                    <div><span>健康速度上限</span><b>{(detail.safePerWeek > 0 ? '+' : '') + fmt(detail.safePerWeek, Math.max(2, ml.precision + 1))} {ml.unit}/周</b></div>
                  </div>
                </div>
                <LineChart points={chartPoints} unit={ml.unit} precision={ml.precision} height={260} color="#0b7a75" target={Number(detail.targetValue)} targetLabel={`目标 ${detail.targetValue}`} />
                <div className="row gap" style={{ marginTop: 12 }}>
                  <button className="btn ghost small" onClick={() => { setEditing(detail); setForm({ metric: detail.metric, targetValue: String(detail.targetValue), targetDate: detail.targetDate, note: detail.note || '' }) }}>编辑目标</button>
                  {detail.status === 'active' && <button className="btn ghost small" onClick={() => setStatus(detail, 'done')}>标记完成</button>}
                  {detail.status === 'active' && <button className="btn ghost small" onClick={() => setStatus(detail, 'cancelled')}>取消目标</button>}
                  <button className="btn danger small" onClick={() => remove(detail.id)}>删除</button>
                </div>
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  )
}
