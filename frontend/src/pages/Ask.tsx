import { useState } from 'react'
import { marked } from 'marked'
import { api } from '../api'

const SUGGESTIONS = [
  '我这周 HRV 为什么偏低？',
  '昨晚睡眠质量怎么样？',
  '静息心率升高可能是什么原因？',
  '根据最近一周的数据，我该怎么调整训练？',
  '我的减重进度正常吗？'
]

export default function Ask() {
  const [q, setQ] = useState('')
  const [history, setHistory] = useState<{ q: string; a: string; tokens?: number }[]>([])
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState('')

  const ask = async (question?: string) => {
    const text = (question ?? q).trim()
    if (!text || busy) return
    setErr(''); setBusy(true)
    try {
      const r = await api('/ask', { method: 'POST', body: { question: text } })
      setHistory((h) => [{ q: text, a: r.answer, tokens: r.tokens }, ...h])
      setQ('')
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>问医生</h1>
          <p className="sub">基于最近 7 天的数据包回答 · 只引用你的真实数据 · 不做诊断</p>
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

      {history.map((h, i) => (
        <div className="card ask-item" key={i}>
          <div className="ask-q">Q：{h.q}</div>
          <div className="markdown" dangerouslySetInnerHTML={{ __html: marked.parse(h.a) as string }} />
          {h.tokens ? <div className="muted small">消耗 {h.tokens} tokens</div> : null}
        </div>
      ))}
      {history.length === 0 && <div className="card empty-line">还没有提问。上面的问题可以直接点。</div>}
      <p className="muted small" style={{ textAlign: 'center', marginTop: 16 }}>回答由大模型生成，仅供参考，不构成医疗建议</p>
    </div>
  )
}
