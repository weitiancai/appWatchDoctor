import { useEffect, useMemo, useState } from 'react'
import { api, fmt, todayStr } from '../api'
import { LineChart, Progress } from '../components/Chart'
import { GOAL_METRICS, datalistOptions, metricLabel, resolveMetricInput } from '../labels'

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

const EMPTY_FORM = { metricText: '体重', targetValue: '', targetDate: todayStr(90), note: '' }

export default function Goals() {
  const [goals, setGoals] = useState<any[]>([])
  const [detail, setDetail] = useState<any>(null)
  const [catalog, setCatalog] = useState<any[]>([])
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [form, setForm] = useState({ ...EMPTY_FORM })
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

  useEffect(() => {
    load()
    api('/metrics/catalog').then((c) => setCatalog(Array.isArray(c) ? c : [])).catch(() => {})
  }, [])

  const options = useMemo(() => datalistOptions(catalog, GOAL_METRICS), [catalog])

  // resolved metric (code) + its display metadata, so the unit hint follows whatever the user typed
  const resolvedCode = resolveMetricInput(form.metricText, catalog)
  const resolvedMeta = catalog.find((c: any) => c.code === resolvedCode)
  const resolvedUnit = resolvedMeta?.unit ?? metricLabel(resolvedCode).unit
  const resolvedIsCustom = !!resolvedCode && !resolvedMeta

  const submit = async (e: React.FormEvent) => {
    e.preventDefault()
    setErr(''); setMsg(''); setSaving(true)
    try {
      const metric = resolveMetricInput(form.metricText, catalog)
      if (!metric) { setErr('请填写目标指标'); setSaving(false); return }
      const body = {
        metric,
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
      setForm({ ...EMPTY_FORM })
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
          <p className="sub">设定体重 / 体脂 / 腰围甚至自定义指标（如「腹肌个数」）的目标，系统按历史趋势判断“有没有希望达成”</p>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      <div className="split">
        <div className="split-left">
          {goals.length === 0 && <div className="card empty-line">还没有目标，右侧表单可以新建。</div>}
          {goals.map((g: any) => {
            const m = metricLabel(g.metric)
            const unit = m.unit ? ' ' + m.unit : ''
            return (
              <button key={g.id} className={'report-item' + (detail?.id === g.id ? ' active' : '')} onClick={() => open(g.id)}>
                <div className="ri-top">
                  <span className={`dot ${g.verdict === 'REACHED' || g.verdict === 'ON_TRACK' ? 'good' : g.verdict === 'UNREALISTIC' ? 'urgent' : g.verdict === 'AGGRESSIVE' ? 'warn' : 'watch'}`} />
                  <span className="ri-title">{m.name} → {fmt(g.targetValue, m.precision)}{unit}</span>
                </div>
                <div className="ri-headline">
                  当前 {fmt(g.currentValue, m.precision)}{unit} · {g.targetDate} 前
                </div>
                <div className="ri-meta"><span className={`chip small ${tone(g.verdict)}`}>{g.verdictLabel}</span> {g.status !== 'active' ? '（已结束）' : ''}</div>
              </button>
            )
          })}

          <form className="card form" onSubmit={submit}>
            <div className="card-title"><span>{editing ? '编辑目标' : '新建目标'}</span>{editing && <button type="button" className="link" onClick={() => { setEditing(null); setForm({ ...EMPTY_FORM }) }}>取消编辑</button>}</div>
            <label className="field"><span>指标（可下拉选择，也可直接输入自定义指标）</span>
              <input
                list="goal-metric-options"
                required
                value={form.metricText}
                onChange={(e) => setForm({ ...form, metricText: e.target.value })}
                placeholder="如 体重 / 腰围 / 腹肌个数"
                autoComplete="off"
              />
              <datalist id="goal-metric-options">
                {options.map((o) => <option key={o.value} value={o.value}>{o.hint}</option>)}
              </datalist>
            </label>
            <div className="field-hint">
              {resolvedCode
                ? <>将使用指标：<b>{metricLabel(resolvedCode).name || resolvedCode}</b>{resolvedUnit ? `（${resolvedUnit}）` : ''}
                    {resolvedIsCustom && ' · 自定义指标：先在「历史数据 → 手动记录」里录入数值，才能评估趋势'}
                  </>
                : '输入名称后可下拉选择已有指标，或直接敲自定义指标名'}
            </div>
            <label className="field"><span>目标值{resolvedUnit ? `（${resolvedUnit}）` : ''}</span>
              <input type="number" step="any" required value={form.targetValue} onChange={(e) => setForm({ ...form, targetValue: e.target.value })} placeholder="例如 69" />
            </label>
            <label className="field"><span>目标日期</span>
              <input type="date" required value={form.targetDate} onChange={(e) => setForm({ ...form, targetDate: e.target.value })} />
            </label>
            <label className="field"><span>备注（可选）</span>
              <input value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} placeholder="例如：减脂期" />
            </label>
            <button className="btn primary block" disabled={saving}>{saving ? '保存中…' : editing ? '保存修改' : '创建目标'}</button>
            <p className="hint">起点值自动取该指标的最新测量值；评估基于最近最多 90 天的历史趋势（最小二乘线性回归）。自定义指标也可以在「历史数据 → 手动记录 → 自定义指标」里随时补录数值。</p>
          </form>
        </div>

        <div className="split-right">
          {!detail && <div className="card empty-line">选择左侧目标查看评估</div>}
          {detail && (
            <>
              <div className="card">
                <div className="card-title">
                  <span>{ml.name} · 目标 {fmt(detail.targetValue, ml.precision)}{ml.unit ? ' ' + ml.unit : ''}（{detail.targetDate}）</span>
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
                  <button className="btn ghost small" onClick={() => { setEditing(detail); setForm({ metricText: metricLabel(detail.metric).name, targetValue: String(detail.targetValue), targetDate: detail.targetDate, note: detail.note || '' }) }}>编辑目标</button>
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
