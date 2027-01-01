import { useEffect, useMemo, useState } from 'react'
import { api, fmt } from '../api'
import { LineChart, Progress } from '../components/Chart'
import ExerciseArt from '../components/ExerciseArt'

function verdictTone(v: string): string {
  switch (v) {
    case 'REACHED': case 'ON_TRACK': return 'good'
    case 'ACHIEVABLE': return 'teal'
    case 'AGGRESSIVE': return 'warn'
    case 'UNREALISTIC': return 'urgent'
    default: return 'muted'
  }
}

export default function PublicPlan() {
  const [token, setToken] = useState('')
  const [plan, setPlan] = useState<any>(null)
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [busyKey, setBusyKey] = useState('')
  const [waistInput, setWaistInput] = useState('')
  const [savingWaist, setSavingWaist] = useState(false)

  const params = useMemo(() => new URLSearchParams(location.hash.includes('?') ? location.hash.split('?')[1] : ''), [])

  const load = (tk: string) => {
    if (!tk) { setErr('缺少访问令牌，请从 Bark 推送点开今日计划，或登录后从侧边栏进入'); return }
    api(`/public/plan?k=${encodeURIComponent(tk)}`)
      .then((d) => { setPlan(d); setErr('') })
      .catch((e) => setErr(e.message || '加载失败'))
  }

  useEffect(() => {
    const k = params.get('k') || ''
    if (k) { setToken(k); load(k); return }
    // logged-in path: sidebar "瘦腰计划" → fetch today's signed link
    api('/plan/link')
      .then((r) => { setToken(r.token); load(r.token) })
      .catch(() => setErr('未登录且链接里没有访问令牌：请从 Bark 推送点开今日计划'))
  }, [])

  const toggle = async (key: string, done: boolean) => {
    if (busyKey) return
    setBusyKey(key)
    // optimistic update (only workout items are checkable)
    const apply = (d: boolean) => setPlan((p: any) => {
      if (!p) return p
      const next = { ...p }
      next.workout = (p.workout || []).map((t: any) => (t.key === key ? { ...t, done: d } : t))
      const doneN = next.workout.filter((t: any) => t.done).length
      next.progress = { done: doneN, total: next.workout.length, pct: next.workout.length ? Math.round((doneN * 100) / next.workout.length) : 0 }
      return next
    })
    apply(done)
    try {
      const r = await api('/public/plan/complete', { method: 'POST', body: { k: token, taskKey: key, done } })
      if (r?.progress) setPlan((p: any) => ({ ...p, progress: r.progress }))
    } catch (e: any) {
      apply(!done)
      setErr(e.message || '打卡失败')
    } finally {
      setBusyKey('')
    }
  }

  const saveWaist = async (e: React.FormEvent) => {
    e.preventDefault()
    const v = Number(waistInput)
    if (!v || v < 50 || v > 200) { setErr('请输入 50–200 之间的腰围（cm）'); return }
    setSavingWaist(true); setErr(''); setMsg('')
    try {
      const r = await api('/public/plan/waist', { method: 'POST', body: { k: token, value: v } })
      setPlan((p: any) => ({ ...p, waist: r.waist }))
      setWaistInput('')
      setMsg(`已记录腰围 ${v} cm`)
    } catch (e: any) {
      setErr(e.message || '保存失败')
    } finally {
      setSavingWaist(false)
    }
  }

  if (err && !plan) {
    return (
      <div className="page plan-page">
        <div className="alert error">{err}</div>
        <p className="muted small" style={{ textAlign: 'center', marginTop: 12 }}>
          登录网页 → 侧边栏「瘦腰计划」查看；打开推送里的链接会自动带上当日令牌。
        </p>
      </div>
    )
  }
  if (!plan) return <div className="page plan-page loading">载入中…</div>

  const pr = plan.progress || { done: 0, total: 0, pct: 0 }
  const waist = plan.waist || {}
  const goal = waist.goal
  const tone = goal ? verdictTone(goal.verdict) : 'muted'
  const series = (goal?.series || []).map((p: any) => ({ date: String(p.date).slice(5), value: p.value }))

  return (
    <div className="plan-page">
      <header className="plan-head">
        <div>
          <h1>🌱 瘦腰计划</h1>
          <p className="sub">
            {plan.date} {plan.weekday} · 第 {plan.dayIndex}/{plan.totalDays} 天（第 {plan.weekIndex} 周）
          </p>
        </div>
        <div className="plan-progress">
          <div className="plan-progress-text">今日训练 <b>{pr.done}</b> / {pr.total}</div>
          <div className="plan-progress-bar"><Progress value={(pr.pct || 0) / 100} /></div>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      {/* ---------------- waist goal ---------------- */}
      <div className="card">
        <div className="card-title">
          <span>腰围目标</span>
          {goal?.verdictLabel && <span className={`chip ${tone}`}>{goal.verdictLabel}</span>}
        </div>
        {!goal && <div className="empty-line">还没有腰围目标。登录网页 → 目标 → 新建（指标填「腰围」，如 目标 82 cm / 12 周）。</div>}
        {goal && (
          <>
            <div className="plan-goal-row">
              <div className="plan-goal-num">{goal.currentValue != null ? fmt(goal.currentValue, 1) : '--'}<span> cm 当前</span></div>
              <div className="plan-goal-arrow">→</div>
              <div className="plan-goal-target">{fmt(goal.targetValue, 1)}<span> cm 目标 · {goal.targetDate}</span></div>
              <div className="plan-goal-days">剩 {goal.daysLeft} 天</div>
            </div>
            <Progress value={(goal.progressPct || 0) / 100} color={tone === 'urgent' ? '#d93025' : tone === 'warn' ? '#e8641a' : '#0b7a75'} />
            <div className="goal-stats" style={{ marginTop: 10 }}>
              <div><span>最近趋势</span><b>{goal.trendPerWeek == null ? '--' : (goal.trendPerWeek > 0 ? '+' : '') + fmt(goal.trendPerWeek, 2)} cm/周</b></div>
              <div><span>按趋势预计</span><b>{goal.projectedValue == null ? '--' : fmt(goal.projectedValue, 1) + ' cm'}</b></div>
              <div><span>所需速度</span><b>{goal.requiredPerWeek == null ? '--' : (goal.requiredPerWeek > 0 ? '+' : '') + fmt(goal.requiredPerWeek, 2) + ' cm/周'}</b></div>
              <div><span>健康上限</span><b>±{fmt(goal.safePerWeek, 2)} cm/周</b></div>
            </div>
            <p className="plan-goal-msg">{goal.message}</p>
            {goal.advice && <p className="muted small">{goal.advice}</p>}
            {series.length >= 2 && (
              <LineChart points={series} unit="cm" precision={1} height={190} target={Number(goal.targetValue)} targetLabel={`目标 ${goal.targetValue}`} />
            )}
          </>
        )}
        <form className="plan-waist-form" onSubmit={saveWaist}>
          <label className="inline-field">今天腰围（cm）
            <input type="number" step="0.1" inputMode="decimal" value={waistInput} onChange={(e) => setWaistInput(e.target.value)} placeholder={waist.latestValue ? fmt(waist.latestValue, 1) : '例如 88.5'} />
          </label>
          <button className="btn primary small" disabled={savingWaist}>{savingWaist ? '保存中…' : '记录腰围'}</button>
          {waist.latestValue != null && <span className="muted small">上次：{fmt(waist.latestValue, 1)} cm</span>}
        </form>
      </div>

      {/* ---------------- today's workout (the only checkable part) ---------------- */}
      <div className="card">
        <div className="card-title">
          <span>🏋️ 今日训练 · {plan.workoutTitle}</span>
          <span className="muted small">点动作勾选打卡 · 附示例图</span>
        </div>
        <p className="muted small" style={{ marginBottom: 10 }}>{plan.workoutSummary}</p>
        <div className="ex-list">
          {(plan.workout || []).map((it: any) => (
            <div className={'ex-item' + (it.done ? ' done' : '')} key={it.key}>
              <button type="button" className="ex-head" onClick={() => toggle(it.key, !it.done)} disabled={busyKey === it.key}>
                <span className="task-check">{it.done ? '✓' : ''}</span>
                <span className="ex-head-text">
                  <span className="task-title">{it.name}</span>
                  <span className="ex-pres">{it.prescription}</span>
                </span>
                <span className="ex-done-label">{it.done ? '已完成' : '点我打卡'}</span>
              </button>
              <div className="ex-body">
                <ExerciseArt id={it.image} />
                <div className="ex-tip">{it.tip}</div>
              </div>
            </div>
          ))}
        </div>
      </div>

      {/* ---------------- suggestions (no check-in) ---------------- */}
      <div className="card">
        <div className="card-title">
          <span>🍽️ 今日建议时刻表</span>
          <span className="chip muted small">仅供参考 · 不用打卡</span>
        </div>
        <p className="muted small" style={{ marginBottom: 8 }}>饮食、喝水、作息只是建议，按自己的节奏来，不用逐条勾选；每天只需完成上面的训练打卡。</p>
        <div className="suggest-list">
          {(plan.timetable || []).map((t: any) => (
            <div className="suggest-row" key={t.key}>
              <span className="suggest-time">{t.time}</span>
              <span className="suggest-body">
                <span className="suggest-title">{t.title}</span>
                <span className="task-detail">{t.detail}</span>
              </span>
            </div>
          ))}
        </div>
      </div>

      {/* ---------------- stats + tips ---------------- */}
      <div className="card">
        <div className="card-title"><span>打卡与说明</span></div>
        <p className="small" style={{ marginBottom: 10 }}>
          近 7 天训练打卡 <b>{plan.stats?.daysCheckedLast7 ?? 0}</b>/7 天，共完成 <b>{plan.stats?.tasksCheckedLast7 ?? 0}</b> 个动作。
          {(plan.stats?.daysCheckedLast7 ?? 0) >= 5 ? ' 保持得很好，比一次练猛更有用。' : ' 先从每周 3 次训练开始，做完一个动作点一下就算。'}
        </p>
        <div className="plan-weeks">
          {(plan.planWeeks || []).map((w: string, i: number) => <div key={i} className="small">· {w}</div>)}
        </div>
        <div className="plan-tips">
          {(plan.tips || []).map((t: string, i: number) => <div key={i} className="plan-tip">💡 {t}</div>)}
        </div>
      </div>

      <p className="muted small" style={{ textAlign: 'center', margin: '6px 0 4px' }}>
        本页面为每日签名链接（无需登录，令牌每天更换）· 健康建议仅供参考，不构成医疗诊断
      </p>
    </div>
  )
}
