import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, fmt, fmtTime, severityClass, SEVERITY_LABEL } from '../api'
import { Sparkline, Bars, Progress } from '../components/Chart'
import { metricLabel } from '../labels'

const STATUS_COLOR: Record<string, string> = {
  good: '#12a150', watch: '#d99a00', warn: '#e8641a', urgent: '#d93025'
}

function cardDisplay(c: any): { value: string; unit: string } {
  const v = c.value
  if (v === null || v === undefined) return { value: '--', unit: c.unit || '' }
  if (c.metric === 'sleep_asleep_min') return { value: (Number(v) / 60).toFixed(1), unit: '小时' }
  return { value: fmt(v, c.precision ?? 0), unit: c.unit || '' }
}

function verdictTone(v: string): string {
  switch (v) {
    case 'REACHED': case 'ON_TRACK': return 'good'
    case 'ACHIEVABLE': return 'teal'
    case 'AGGRESSIVE': return 'warn'
    case 'UNREALISTIC': return 'urgent'
    default: return 'muted'
  }
}

export default function Dashboard() {
  const [data, setData] = useState<any>(null)
  const [err, setErr] = useState('')
  const [busy, setBusy] = useState(false)

  const load = () => {
    setErr('')
    api('/dashboard').then(setData).catch((e) => setErr(e.message))
  }
  useEffect(load, [])

  const seed = async () => {
    setBusy(true)
    try {
      await api('/admin/seed-test-data?days=90', { method: 'POST' })
      load()
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  if (err) return <div className="page"><div className="alert error">{err}</div></div>
  if (!data) return <div className="page loading">载入中…</div>

  const report = data.reports?.find((r: any) => r.kind === 'daily') || data.reports?.[0]
  const findings: any[] = data.findings || []
  const sleepRows: any[] = data.sleep || []
  const lastNight = sleepRows.length ? sleepRows[sleepRows.length - 1] : null
  const goals: any[] = data.goals || []
  const empty = !data.sampleCount

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>今日概览</h1>
          <p className="sub">数据更新至 {data.newestSample ? fmtTime(data.newestSample) : '—'} · 共 {data.sampleCount} 条样本</p>
        </div>
        <div className="head-actions">
          <Link to="/reports" className="btn ghost">报告中心</Link>
        </div>
      </header>

      {empty && (
        <div className="card onboarding">
          <h2>还没有健康数据</h2>
          <p>两条路可以开始：<br />① 按《iPhone / Apple Watch 接入指南》配置 Health Auto Export，每小时自动上报；<br />② 先点右侧按钮生成 90 天演示数据看看效果（可随时在「配置」页清除）。</p>
          <div className="row gap">
            <button className="btn primary" onClick={seed} disabled={busy}>{busy ? '生成中…（约 10 秒）' : '生成 90 天演示数据'}</button>
            <Link to="/settings" className="btn ghost">去配置数据接入</Link>
          </div>
        </div>
      )}

      {report && (
        <Link to="/reports" className={`status-hero tone-${report.status || 'good'}`}>
          <div className="hero-left">
            <div className="hero-label">{report.title}</div>
            <div className="hero-headline">{report.headline || '查看完整解读'}</div>
            <div className="hero-sub">{report.generated_by === 'llm' ? `由 ${report.model} 生成` : '规则模板生成（配置大模型后更详细）'} · {fmtTime(report.created_at)}</div>
          </div>
          <div className="hero-arrow">查看完整解读 →</div>
        </Link>
      )}

      <div className="grid-cards">
        {(data.cards || []).map((c: any) => {
          const d = cardDisplay(c)
          const delta = c.deltaPct
          const deltaTone = c.status === 'watch' ? 'watch' : 'ok'
          return (
            <div className="card metric-card" key={c.metric}>
              <div className="mc-head">
                <span className="mc-name">{c.name}</span>
                <span className={`dot ${c.status}`} title={c.status === 'watch' ? '较基线偏离较大' : '正常'} />
              </div>
              <div className="mc-value">
                {d.value}
                <span className="mc-unit">{d.unit}</span>
              </div>
              <div className={`mc-delta ${deltaTone}`}>
                {delta === null || delta === undefined ? '暂无基线' : `较基线 ${delta > 0 ? '+' : ''}${delta}%`}
              </div>
              <Sparkline values={(c.spark || []).map((s: any) => s.value)} color={c.status === 'ok' ? '#0b7a75' : c.status === 'watch' ? '#d99a00' : '#e8641a'} />
              <div className="mc-foot">
                基线 {c.baseline === null || c.baseline === undefined ? '--' : fmt(c.baseline, (c.precision ?? 0) + 1)} · {c.date || '无数据'}
              </div>
            </div>
          )
        })}
      </div>

      <div className="grid-2">
        <div className="card">
          <div className="card-title">
            <span>近期需要留意</span>
            <Link to="/reports" className="link">全部</Link>
          </div>
          {findings.length === 0 && <div className="empty-line">最近 14 天没有触发规则，保持住 👍</div>}
          {findings.slice(0, 6).map((f: any) => (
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

        <div className="card">
          <div className="card-title">
            <span>目标进度</span>
            <Link to="/goals" className="link">管理</Link>
          </div>
          {goals.length === 0 && <div className="empty-line">还没有设置目标，去「目标」页设定体重 / 体脂目标。</div>}
          {goals.slice(0, 4).map((g: any) => {
            const ml = metricLabel(g.metric)
            return (
              <div className="goal-mini" key={g.id}>
                <div className="goal-line">
                  <span className="goal-name">{ml.name}</span>
                  <span className="goal-nums">
                    {fmt(g.currentValue, ml.precision)} → {fmt(g.targetValue, ml.precision)} {ml.unit}
                  </span>
                  <span className={`chip small ${verdictTone(g.verdict)}`}>{g.verdictLabel}</span>
                </div>
                <Progress value={(g.progressPct || 0) / 100} color={verdictTone(g.verdict) === 'urgent' ? '#d93025' : verdictTone(g.verdict) === 'warn' ? '#e8641a' : '#0b7a75'} />
                <div className="goal-meta">{g.message}</div>
              </div>
            )
          })}
        </div>
      </div>

      <div className="grid-2">
        <div className="card">
          <div className="card-title">
            <span>昨晚睡眠</span>
            <Link to="/trends" className="link">趋势</Link>
          </div>
          {!lastNight && <div className="empty-line">暂无睡眠记录（需开启手表睡眠跟踪并佩戴入睡）</div>}
          {lastNight && (
            <>
              <div className="sleep-top">
                <div className="sleep-big">{(Number(lastNight.asleep_min) / 60).toFixed(1)}<span>小时</span></div>
                <div className="sleep-chips">
                  <div><b>深睡</b> {fmt(lastNight.deep_min)} 分</div>
                  <div><b>REM</b> {fmt(lastNight.rem_min)} 分</div>
                  <div><b>核心</b> {fmt(lastNight.core_min)} 分</div>
                  <div><b>清醒</b> {fmt(lastNight.awake_min)} 分</div>
                  <div><b>卧床</b> {fmt(lastNight.in_bed_min)} 分</div>
                </div>
              </div>
              <Bars items={sleepRows.slice(-7).map((s: any) => ({ label: String(s.night_date).slice(5), value: Number(s.asleep_min) || 0 }))} height={120} color="#4f7cff" />
            </>
          )}
        </div>

        <div className="card">
          <div className="card-title">
            <span>最近推送</span>
            <Link to="/settings" className="link">推送配置</Link>
          </div>
          {(data.alerts || []).length === 0 && <div className="empty-line">还没有推送记录。可在「配置」页发送测试推送。</div>}
          {(data.alerts || []).map((a: any) => (
            <div className="alert-row" key={a.id}>
              <span className={`dot ${a.status === 'sent' ? 'good' : a.status === 'failed' ? 'urgent' : 'muted'}`} />
              <div className="alert-body">
                <div className="alert-title">{a.title}</div>
                <div className="alert-meta">{fmtTime(a.created_at)} · {a.kind} · {a.status === 'sent' ? '已送达' : a.status === 'failed' ? '失败：' + (a.error || '') : a.status}</div>
              </div>
            </div>
          ))}
        </div>
      </div>

      <div className="grid-2">
        <div className="card">
          <div className="card-title">
            <span>最近 7 天运动</span>
            <Link to="/history" className="link">历史</Link>
          </div>
          {(data.recentWorkouts || []).length === 0 && <div className="empty-line">最近 7 天没有运动记录</div>}
          {(data.recentWorkouts || []).map((w: any) => (
            <div className="workout-row" key={w.id}>
              <div className="workout-dot">🏃</div>
              <div className="workout-body">
                <div className="workout-name">{w.name}</div>
                <div className="workout-meta">{fmtTime(w.start_ts)} · {fmt(Number(w.duration_s) / 60)} 分钟{w.distance_km ? ` · ${fmt(w.distance_km, 2)} km` : ''}{w.avg_hr ? ` · 平均心率 ${fmt(w.avg_hr)}` : ''}</div>
              </div>
            </div>
          ))}
        </div>

        <div className="card">
          <div className="card-title">
            <span>心电图记录</span>
          </div>
          {(data.ecg || []).length === 0 && <div className="empty-line">暂无 ECG 记录（在手表上打开「心电图」App 用手指按住数码表冠 30 秒）</div>}
          {(data.ecg || []).map((e: any) => {
            const abnormal = String(e.classification || '').toLowerCase().includes('atrial') || String(e.classification || '').includes('房颤')
            return (
              <div className="ecg-row" key={e.id}>
                <span className={`chip ${abnormal ? 'urgent' : 'good'}`}>{abnormal ? '心房颤动' : e.classification || '记录'}</span>
                <span className="ecg-meta">{fmtTime(e.recorded_at)} · 平均心率 {fmt(e.avg_hr)} bpm</span>
              </div>
            )
          })}
        </div>
      </div>
    </div>
  )
}
