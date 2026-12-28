import { useEffect, useMemo, useState } from 'react'
import { api, fmt, todayStr } from '../api'
import { LineChart } from '../components/Chart'
import { TREND_METRICS, metricLabel } from '../labels'

const RANGES = [
  { days: 7, label: '7 天' },
  { days: 30, label: '30 天' },
  { days: 90, label: '90 天' },
  { days: 180, label: '180 天' },
  { days: 365, label: '1 年' }
]

export default function Trends() {
  const [metric, setMetric] = useState('resting_heart_rate')
  const [days, setDays] = useState(30)
  const [data, setData] = useState<any>(null)
  const [err, setErr] = useState('')
  const [loading, setLoading] = useState(false)

  useEffect(() => {
    setLoading(true)
    setErr('')
    api(`/metrics/series?metric=${encodeURIComponent(metric)}&from=${todayStr(-days)}&to=${todayStr(0)}`)
      .then(setData)
      .catch((e) => setErr(e.message))
      .finally(() => setLoading(false))
  }, [metric, days])

  const ml = metricLabel(metric)
  const points = useMemo(() => {
    if (!data?.points) return []
    return data.points.map((p: any) => ({ date: String(p.date).slice(5), value: p.avg }))
  }, [data])

  const stats = useMemo(() => {
    const vals = (data?.points || []).map((p: any) => Number(p.avg)).filter((v: number) => !Number.isNaN(v))
    if (!vals.length) return null
    return {
      latest: vals[vals.length - 1],
      min: Math.min(...vals),
      max: Math.max(...vals),
      avg: vals.reduce((a: number, b: number) => a + b, 0) / vals.length,
      n: vals.length
    }
  }, [data])

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>趋势</h1>
          <p className="sub">个人基线视角 · 每日聚合值（AVG）</p>
        </div>
        <div className="head-actions">
          <select className="select" value={metric} onChange={(e) => setMetric(e.target.value)}>
            {TREND_METRICS.map((m) => (
              <option key={m} value={m}>{metricLabel(m).name}</option>
            ))}
          </select>
          <div className="seg">
            {RANGES.map((r) => (
              <button key={r.days} className={days === r.days ? 'seg-btn active' : 'seg-btn'} onClick={() => setDays(r.days)}>{r.label}</button>
            ))}
          </div>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}

      <div className="card">
        <div className="card-title">
          <span>{ml.name}{ml.unit ? `（${ml.unit}）` : ''}</span>
          <span className="muted small">{loading ? '载入中…' : `${stats?.n ?? 0} 天有数据`}</span>
        </div>
        <LineChart points={points} unit={ml.unit} precision={ml.precision} height={280} />
        {stats && (
          <div className="stat-row">
            <div><span>最新</span><b>{fmt(stats.latest, ml.precision)}</b></div>
            <div><span>区间中位数</span><b>{fmt(data?.median, ml.precision)}</b></div>
            <div><span>最低</span><b>{fmt(stats.min, ml.precision)}</b></div>
            <div><span>最高</span><b>{fmt(stats.max, ml.precision)}</b></div>
            <div><span>平均</span><b>{fmt(stats.avg, ml.precision)}</b></div>
          </div>
        )}
      </div>

      <div className="card">
        <div className="card-title"><span>每日明细</span></div>
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr><th>日期</th><th>平均</th><th>最低</th><th>最高</th><th>样本数</th></tr>
            </thead>
            <tbody>
              {(data?.points || []).slice().reverse().slice(0, 40).map((p: any) => (
                <tr key={p.date}>
                  <td>{p.date}</td>
                  <td>{fmt(p.avg, ml.precision)}</td>
                  <td>{fmt(p.min, ml.precision)}</td>
                  <td>{fmt(p.max, ml.precision)}</td>
                  <td>{p.count}</td>
                </tr>
              ))}
              {(!data?.points || data.points.length === 0) && (
                <tr><td colSpan={5} className="empty-line">该区间没有数据</td></tr>
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  )
}
