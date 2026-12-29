import { useEffect, useState } from 'react'
import { marked } from 'marked'
import { api, fmtTime } from '../api'

const SUGGESTIONS = [
  '我这周 HRV 为什么偏低？',
  '昨晚睡眠质量怎么样？',
  '静息心率升高可能是什么原因？',
  '根据最近一周的数据，我该怎么调整训练？',
  '我的腰围怎么才能减下去？',
  '腰围大、牛仔裤老顶肚脐有什么办法？'
]

type Item = { id?: number; question: string; answer: string; tokens?: number; created_at?: string }

export default function Ask() {
  const [q, setQ] = useState('')
  const [history, setHistory] = useState<Item[]>([])
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState('')
  const [loading, setLoading] = useState(true)

  useEffect(() => {
    api('/ask/history?limit=50')
      .then((rows) => {
        const list = (Array.isArray(rows) ? rows : []).map((r: any) => ({
          id: r.id, question: r.question, answer: r.answer || '', tokens: r.tokens, created_at: r.created_at
        }))
        setHistory(list)
      })
      .catch(() => {})
      .finally(() => setLoading(false))
  }, [])

  const ask = async (question?: string) => {
    const text = (question ?? q).trim()
    if (!text || busy) return
    setErr(''); setBusy(true)
    try {
      const r = await api('/ask', { method: 'POST', body: { question: text } })
      // reload list from server so we get the persisted row (id / created_at)
      api('/ask/history?limit=50')
        .then((rows) => setHistory((Array.isArray(rows) ? rows : []).map((x: any) => ({
          id: x.id, question: x.question, answer: x.answer || '', tokens: x.tokens, created_at: x.created_at
        }))))
        .catch(() => setHistory((h) => [{ question: text, answer: r.answer, tokens: r.tokens }, ...h]))
      setQ('')
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  const remove = async (id?: number) => {
    if (!id) return
    if (!confirm('删除这条问答记录？删除后不会进入周报的「问医生知识回顾」。')) return
    try {
      await api(`/ask/history/${id}`, { method: 'DELETE' })
      setHistory((h) => h.filter((x) => x.id !== id))
    } catch (e: any) {
      setErr(e.message)
    }
  }

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>问医生</h1>
          <p className="sub">基于最近 7 天的数据包回答 · 所有问答都会保存，并在每周周报里汇总成「问医生知识回顾」</p>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}

      <div className="card">
        <div className="ask-box">
          <textarea rows={2} value={q} onChange={(e) => setQ(e.target.value)} placeholder="例如：这周血氧为什么下降？" onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); ask() } }} />
          <button className="btn primary" onClick={() => ask()} disabled={busy}>{busy ? '思考中…' : '提问'}</button>
        </div>
        <div className="row wrap gap" style={{ marginTop: 10 }}>
          {SUGGESTIONS.map((s) => (
            <button key={s} className="chip-btn" onClick={() => ask(s)} disabled={busy}>{s}</button>
          ))}
        </div>
      </div>

      {loading && <div className="card empty-line">载入历史问答…</div>}
      {!loading && history.length === 0 && <div className="card empty-line">还没有提问。上面的问题可以直接点，问过的都会保存在这里。</div>}

      {history.map((h, i) => (
        <div className="card ask-item" key={h.id || i}>
          <div className="ask-head">
            <div className="ask-q">Q：{h.question}</div>
            <div className="ask-meta">
              {h.created_at && <span className="muted small">{fmtTime(h.created_at)}</span>}
              {h.tokens ? <span className="muted small"> · {h.tokens} tokens</span> : null}
              {h.id && <button className="link danger" style={{ marginLeft: 8 }} onClick={() => remove(h.id)}>删除</button>}
            </div>
          </div>
          <div className="markdown" dangerouslySetInnerHTML={{ __html: marked.parse(h.answer || '') as string }} />
        </div>
      ))}
      <p className="muted small" style={{ textAlign: 'center', marginTop: 16 }}>回答由大模型生成，仅供参考，不构成医疗建议</p>
    </div>
  )
}
