import { useEffect, useMemo, useState } from 'react'
import { marked } from 'marked'
import { api, fmtTime, severityClass, SEVERITY_LABEL, todayStr } from '../api'

const KINDS = [
  { v: '', label: '全部' },
  { v: 'daily', label: '日报' },
  { v: 'weekly', label: '周报' },
  { v: 'monthly', label: '月报' }
]

export default function Reports() {
  const [kind, setKind] = useState('')
  const [list, setList] = useState<any[]>([])
  const [cur, setCur] = useState<any>(null)
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [busy, setBusy] = useState('')
  const [pushWhenGenerate, setPushWhenGenerate] = useState(false)
  const [loadId, setLoadId] = useState<number | null>(null)

  const loadList = (k = kind) => {
    api(`/reports?kind=${encodeURIComponent(k)}&limit=60`)
      .then((rows) => {
        setList(rows)
        if (rows.length && !rows.find((r: any) => r.id === loadId)) open(rows[0].id)
      })
      .catch((e) => setErr(e.message))
  }

  useEffect(() => { loadList(kind) }, [kind])

  const open = (id: number) => {
    setLoadId(id)
    api(`/reports/${id}`).then(setCur).catch((e) => setErr(e.message))
  }

  const generate = async (k: string) => {
    setBusy(k)
    setErr('')
    try {
      const body: any = { kind: k, push: pushWhenGenerate }
      if (k === 'daily') body.date = todayStr(0)
      const r = await api('/reports/generate', { method: 'POST', body })
      await loadList(kind)
      open(r.id)
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const html = useMemo(() => (cur?.content_md ? marked.parse(cur.content_md) : ''), [cur])

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>报告</h1>
          <p className="sub">AI 解读 + 规则引擎发现 · 全部由你的数据生成</p>
        </div>
        <div className="head-actions wrap">
          <label className="checkbox small">
            <input type="checkbox" checked={pushWhenGenerate} onChange={(e) => setPushWhenGenerate(e.target.checked)} />
            <span>生成后推送到 iPhone</span>
          </label>
          <button className="btn ghost" disabled={!!busy} onClick={() => generate('daily')}>{busy === 'daily' ? '生成中…' : '生成今日日报'}</button>
          <button className="btn ghost" disabled={!!busy} onClick={() => generate('weekly')}>{busy === 'weekly' ? '生成中…' : '生成周报'}</button>
          <button className="btn ghost" disabled={!!busy} onClick={() => generate('monthly')}>{busy === 'monthly' ? '生成中…' : '生成月报'}</button>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      <div className="tabs">
        {KINDS.map((k) => (
          <button key={k.v} className={'tab' + (kind === k.v ? ' active' : '')} onClick={() => setKind(k.v)}>{k.label}</button>
        ))}
      </div>

      <div className="split">
        <div className="split-left">
          {list.length === 0 && <div className="card empty-line">还没有报告。点击上方按钮生成，或等待定时任务（每天 07:30 日报）。</div>}
          {list.map((r: any) => (
            <button key={r.id} className={'report-item' + (cur?.id === r.id ? ' active' : '')} onClick={() => open(r.id)}>
              <div className="ri-top">
                <span className={`dot ${r.status === 'good' ? 'good' : r.status === 'urgent' ? 'urgent' : r.status === 'warn' ? 'warn' : 'watch'}`} />
                <span className="ri-title">{r.title}</span>
              </div>
              <div className="ri-headline">{r.headline}</div>
              <div className="ri-meta">{fmtTime(r.created_at)} · {r.generated_by === 'llm' ? r.model : '规则模板'}{r.pushed ? ' · 已推送' : ''}</div>
            </button>
          ))}
        </div>
        <div className="split-right">
          {!cur && <div className="card empty-line">选择左侧报告查看</div>}
          {cur && (
            <div className="card report-detail">
              <div className="rd-meta">
                <span className={`chip ${severityClass(cur.status)}`}>{SEVERITY_LABEL[cur.status] || cur.status}</span>
                <span className="muted small">{cur.generated_by === 'llm' ? `模型：${cur.model}` : '规则模板（未消耗 token）'} · {cur.tokens_in + cur.tokens_out > 0 ? `${cur.tokens_in + cur.tokens_out} tokens` : '无 token 消耗'}</span>
                <span className="row gap" style={{ marginLeft: 'auto' }}>
                  {cur.pushed && <span className="muted small">已推送过</span>}
                  <button className="btn ghost small" disabled={busy === 'push'} onClick={async () => {
                    setBusy('push'); setErr(''); setMsg('')
                    try {
                      const r = await api(`/reports/${cur.id}/push`, { method: 'POST' })
                      setMsg(r.message || '已推送')
                      setCur({ ...cur, pushed: true })
                    } catch (e: any) { setErr(e.message) } finally { setBusy('') }
                  }}>{busy === 'push' ? '推送中…' : '推送到 iPhone'}</button>
                </span>
              </div>
              <div className="markdown" dangerouslySetInnerHTML={{ __html: html }} />
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
