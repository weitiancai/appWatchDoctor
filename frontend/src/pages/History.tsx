import { useEffect, useMemo, useState } from 'react'
import { api, fmt, fmtTime, todayStr, severityClass, SEVERITY_LABEL } from '../api'
import { MANUAL_METRICS, datalistOptions, metricLabel, resolveMetricInput } from '../labels'

const TABS = [
  { v: 'manual', label: '手动记录' },
  { v: 'raw', label: '原始样本' },
  { v: 'sleep', label: '睡眠' },
  { v: 'workouts', label: '运动' },
  { v: 'ecg', label: '心电图' },
  { v: 'findings', label: '规则发现' },
  { v: 'logs', label: '接入日志' }
]

function nowLocal(): string {
  const d = new Date()
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`
}

export default function History() {
  const [tab, setTab] = useState('manual')
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [rows, setRows] = useState<any[]>([])
  const [loading, setLoading] = useState(false)
  const [catalog, setCatalog] = useState<any[]>([])
  const [metric, setMetric] = useState('')
  const [from, setFrom] = useState(todayStr(-7))
  const [to, setTo] = useState(todayStr(0))
  const [measure, setMeasure] = useState({ metricText: '体重', value: '', ts: nowLocal() })

  useEffect(() => {
    api('/metrics/catalog').then((c) => setCatalog(Array.isArray(c) ? c : [])).catch(() => {})
  }, [])
  const manualOptions = useMemo(() => datalistOptions(catalog, MANUAL_METRICS.map((m) => m.code)), [catalog])
  const resolvedMetric = resolveMetricInput(measure.metricText, catalog)
  const resolvedManualMeta = catalog.find((c: any) => c.code === resolvedMetric)
  const resolvedManualUnit = resolvedManualMeta?.unit ?? metricLabel(resolvedMetric).unit

  const load = () => {
    setLoading(true); setErr('')
    let url = ''
    if (tab === 'manual') url = '/measurements?limit=100'
    if (tab === 'raw') url = `/metrics/raw?limit=500&from=${from}&to=${to}${metric ? '&metric=' + encodeURIComponent(metric) : ''}`
    if (tab === 'sleep') url = `/sleep?from=${from}&to=${to}`
    if (tab === 'workouts') url = `/workouts?from=${from}&to=${to}`
    if (tab === 'ecg') url = '/ecg'
    if (tab === 'findings') url = `/findings?from=${from}&to=${to}`
    if (tab === 'logs') url = '/ingest/logs?limit=50'
    api(url).then((r) => setRows(Array.isArray(r) ? r : [])).catch((e) => setErr(e.message)).finally(() => setLoading(false))
  }

  useEffect(load, [tab, metric, from, to])

  const addMeasure = async (e: React.FormEvent) => {
    e.preventDefault()
    setErr(''); setMsg('')
    try {
      const metric = resolveMetricInput(measure.metricText, catalog)
      if (!metric) { setErr('请填写指标名称'); return }
      const ts = measure.ts ? measure.ts + ':00' : undefined
      await api('/measurements', { method: 'POST', body: { metric, value: Number(measure.value), ts } })
      setMsg(`已记录 ${metricLabel(metric).name || metric} ${measure.value} ${resolvedManualUnit || ''}`)
      setMeasure({ ...measure, value: '' })
      if (tab === 'manual') load()
      // refresh catalog so a brand-new custom metric shows up in the dropdown lists
      api('/metrics/catalog').then((c) => setCatalog(Array.isArray(c) ? c : [])).catch(() => {})
    } catch (e: any) {
      setErr(e.message)
    }
  }

  const delMeasure = async (id: number) => {
    if (!confirm('删除这条记录？')) return
    await api(`/measurements/${id}`, { method: 'DELETE' })
    load()
  }

  const needRange = tab === 'raw' || tab === 'sleep' || tab === 'workouts' || tab === 'findings'

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>历史数据</h1>
          <p className="sub">手动测量录入 + 原始样本 + 睡眠 / 运动 / 心电图 / 规则发现 / 接入日志</p>
        </div>
      </header>

      <div className="tabs">
        {TABS.map((t) => (
          <button key={t.v} className={'tab' + (tab === t.v ? ' active' : '')} onClick={() => { setTab(t.v); setRows([]) }}>{t.label}</button>
        ))}
      </div>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      {tab === 'manual' && (
        <form className="card form inline-form" onSubmit={addMeasure}>
          <label className="field"><span>指标（可下拉选择或直接输入自定义指标）</span>
            <input
              list="manual-metric-options"
              required
              value={measure.metricText}
              onChange={(e) => setMeasure({ ...measure, metricText: e.target.value })}
              placeholder="如 体重 / 腰围 / 腹肌个数"
              autoComplete="off"
            />
            <datalist id="manual-metric-options">
              {manualOptions.map((o) => <option key={o.value} value={o.value}>{o.hint}</option>)}
            </datalist>
          </label>
          <label className="field"><span>数值{resolvedManualUnit ? `（${resolvedManualUnit}）` : ''}</span>
            <input type="number" step="any" required value={measure.value} onChange={(e) => setMeasure({ ...measure, value: e.target.value })} placeholder="例如 71.8" />
          </label>
          <label className="field"><span>时间</span>
            <input type="datetime-local" value={measure.ts} onChange={(e) => setMeasure({ ...measure, ts: e.target.value })} />
          </label>
          <button className="btn primary">记录</button>
        </form>
      )}

      {needRange && (
        <div className="filters">
          {tab === 'raw' && (
            <select className="select" value={metric} onChange={(e) => setMetric(e.target.value)}>
              <option value="">全部指标</option>
              {catalog.map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
            </select>
          )}
          <label className="inline-field">从 <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
          <label className="inline-field">到 <input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
          <button className="btn ghost small" onClick={load}>刷新</button>
        </div>
      )}

      <div className="card">
        {loading && <div className="empty-line">载入中…</div>}
        {!loading && rows.length === 0 && <div className="empty-line">暂无数据</div>}

        {!loading && tab === 'manual' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>时间</th><th>指标</th><th>数值</th><th>来源</th><th></th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{fmtTime(r.ts)}</td>
                    <td>{metricLabel(r.metric).name}</td>
                    <td><b>{fmt(r.val ?? r.value, metricLabel(r.metric).precision)}</b> {r.unit}</td>
                    <td>{r.source}</td>
                    <td><button className="link danger" onClick={() => delMeasure(r.id)}>删除</button></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!loading && tab === 'raw' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>时间</th><th>指标</th><th>数值</th><th>单位</th><th>来源</th><th>类型</th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{fmtTime(r.ts)}</td>
                    <td>{metricLabel(r.metric).name}</td>
                    <td><b>{fmt(r.val ?? r.value, 2)}</b></td>
                    <td>{r.unit}</td>
                    <td>{r.source}</td>
                    <td>{r.test ? <span className="chip small muted">测试</span> : <span className="chip small teal">真实</span>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!loading && tab === 'sleep' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>夜晚</th><th>入睡</th><th>起床</th><th>睡眠</th><th>深睡</th><th>REM</th><th>核心</th><th>清醒</th><th>卧床</th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{r.night_date}</td>
                    <td>{fmtTime(r.sleep_start).slice(6) || '--'}</td>
                    <td>{fmtTime(r.sleep_end).slice(6) || '--'}</td>
                    <td><b>{(Number(r.asleep_min || 0) / 60).toFixed(1)} h</b></td>
                    <td>{fmt(r.deep_min)}′</td>
                    <td>{fmt(r.rem_min)}′</td>
                    <td>{fmt(r.core_min)}′</td>
                    <td>{fmt(r.awake_min)}′</td>
                    <td>{fmt(r.in_bed_min)}′</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!loading && tab === 'workouts' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>开始</th><th>运动</th><th>时长</th><th>距离</th><th>活动能量</th><th>平均心率</th><th>最高心率</th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{fmtTime(r.start_ts)}</td>
                    <td><b>{r.name}</b></td>
                    <td>{fmt(Number(r.duration_s) / 60)} 分</td>
                    <td>{r.distance_km ? fmt(r.distance_km, 2) + ' km' : '--'}</td>
                    <td>{r.active_energy ? fmt(r.active_energy) + ' kcal' : '--'}</td>
                    <td>{r.avg_hr ? fmt(r.avg_hr) : '--'}</td>
                    <td>{r.max_hr ? fmt(r.max_hr) : '--'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!loading && tab === 'ecg' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>时间</th><th>分类</th><th>平均心率</th><th>时长</th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{fmtTime(r.recorded_at)}</td>
                    <td><span className={`chip ${String(r.classification).toLowerCase().includes('atrial') ? 'urgent' : 'good'}`}>{r.classification}</span></td>
                    <td>{fmt(r.avg_hr)} bpm</td>
                    <td>{fmt(r.duration_s)} 秒</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {!loading && tab === 'findings' && rows.length > 0 && (
          <div className="finding-list">
            {rows.map((f) => (
              <div className="finding" key={f.id}>
                <span className={`chip ${severityClass(f.severity)}`}>{SEVERITY_LABEL[f.severity] || f.severity}</span>
                <div className="finding-body">
                  <div className="finding-title">{f.title}</div>
                  <div className="finding-detail">{f.detail}</div>
                </div>
                <div className="finding-date">{String(f.finding_date || f.day).slice(5)}</div>
              </div>
            ))}
          </div>
        )}

        {!loading && tab === 'logs' && rows.length > 0 && (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>时间</th><th>来源</th><th>样本</th><th>运动</th><th>睡眠</th><th>ECG</th><th>状态</th><th>信息</th></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>{fmtTime(r.ts)}</td>
                    <td>{r.source}</td>
                    <td>{r.samples}</td>
                    <td>{r.workouts}</td>
                    <td>{r.sleep}</td>
                    <td>{r.ecg}</td>
                    <td><span className={`chip small ${r.status === 'ok' ? 'good' : 'urgent'}`}>{r.status}</span></td>
                    <td>{r.message || ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  )
}
