import { useEffect, useState } from 'react'
import { api, fmt, todayStr } from '../api'
import { Bars } from '../components/Chart'
import { WEEKDAYS } from '../labels'

const LLM_PRESETS = [
  { name: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat' },
  { name: '通义千问（兼容模式）', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  { name: 'Kimi (Moonshot)', baseUrl: 'https://api.moonshot.cn/v1', model: 'moonshot-v1-8k' },
  { name: 'OpenRouter', baseUrl: 'https://openrouter.ai/api/v1', model: 'openai/gpt-4o-mini' }
]

export default function Settings() {
  const [s, setS] = useState<any>(null)
  const [usage, setUsage] = useState<any>(null)
  const [err, setErr] = useState('')
  const [msg, setMsg] = useState('')
  const [busy, setBusy] = useState('')
  const [apiKeyInput, setApiKeyInput] = useState('')
  const [clearKey, setClearKey] = useState(false)
  const [pw, setPw] = useState({ old: '', neu: '' })
  const [xmlFile, setXmlFile] = useState<File | null>(null)
  const [planLink, setPlanLink] = useState<{ url: string; token: string } | null>(null)

  const importXml = async () => {
    if (!xmlFile) return
    setBusy('xml'); setErr(''); setMsg('')
    try {
      const fd = new FormData()
      fd.append('file', xmlFile)
      const r = await api('/admin/import-xml', { method: 'POST', body: fd })
      setMsg(`导入完成：${r.samples} 条样本、${r.workouts} 条运动记录，跳过 ${r.skipped} 条（非数量型或无法解析）`)
      setXmlFile(null)
      load()
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const load = () => {
    api('/settings').then(setS).catch((e) => setErr(e.message))
    api('/usage?days=30').then(setUsage).catch(() => {})
    api('/plan/link').then(setPlanLink).catch(() => {})
  }
  useEffect(load, [])

  if (err && !s) return <div className="page"><div className="alert error">{err}</div></div>
  if (!s) return <div className="page loading">载入中…</div>

  const set = (path: string, value: any) => {
    setS((prev: any) => {
      const copy = structuredClone(prev)
      const parts = path.split('.')
      let cur = copy
      for (let i = 0; i < parts.length - 1; i++) cur = cur[parts[i]]
      cur[parts[parts.length - 1]] = value
      return copy
    })
  }

  const save = async (okMsg = '设置已保存') => {
    setBusy('save'); setErr(''); setMsg('')
    try {
      const body = structuredClone(s)
      body.llm.apiKey = apiKeyInput
      body.llm.clearApiKey = clearKey
      const r = await api('/settings', { method: 'PUT', body })
      setS(r)
      setApiKeyInput(''); setClearKey(false)
      setMsg(okMsg)
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const testPush = async () => {
    setBusy('push'); setErr(''); setMsg('')
    try {
      const r = await api('/push/test', { method: 'POST' })
      if (r.ok) setMsg(r.message); else setErr(r.message)
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const rotate = async () => {
    if (!confirm('轮换接入密钥后，iPhone 端的 Health Auto Export 需要更新密钥才能继续上报。继续？')) return
    const r = await api('/settings/rotate-ingest-key', { method: 'POST' })
    set('ingestKey', r.ingestKey)
    setMsg('接入密钥已更新')
  }

  const seed = async () => {
    if (!confirm('将生成 90 天演示数据（标记为测试数据，可随时清除）。继续？')) return
    setBusy('seed'); setErr(''); setMsg('')
    try {
      const r = await api('/admin/seed-test-data?days=90', { method: 'POST' })
      setMsg(`已生成 ${r.days} 天演示数据：${r.samples} 条样本、${r.nights} 晚睡眠、${r.workouts} 次运动（报告由 ${r.dailyReportGeneratedBy === 'llm' ? '大模型' : '规则模板'} 生成）`)
      load()
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const purge = async () => {
    if (!confirm('确定清除所有标记为“测试”的数据（样本、睡眠、运动、ECG、发现、报告）？真实数据不受影响。')) return
    setBusy('purge')
    try {
      await api('/admin/test-data', { method: 'DELETE' })
      setMsg('测试数据已清除')
      load()
    } catch (e: any) {
      setErr(e.message)
    } finally {
      setBusy('')
    }
  }

  const changePw = async (e: React.FormEvent) => {
    e.preventDefault()
    setErr(''); setMsg('')
    try {
      await api('/auth/password', { method: 'POST', body: { oldPassword: pw.old, newPassword: pw.neu } })
      setMsg('密码已修改，下次登录请使用新密码')
      setPw({ old: '', neu: '' })
    } catch (e: any) {
      setErr(e.message)
    }
  }

  const copy = async (text: string, label: string) => {
    try {
      await navigator.clipboard.writeText(text)
      setMsg(`已复制${label}`)
    } catch {
      setMsg('复制失败，请手动选择')
    }
  }

  const origin = location.origin
  const basePath = location.pathname.replace(/\/[^/]*$/, '/')
  const ingestUrl = origin + (basePath === '/' ? '/api/v1/ingest' : basePath + 'api/v1/ingest')
  const ingestUrlAlt = origin + '/watchdoctor/api/v1/ingest'

  const usageTotals = usage?.totals || {}
  const dayBars = (usage?.byDay || []).slice(-14).map((d: any) => ({ label: String(d.d).slice(5), value: Number(d.total_tokens || 0) }))

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>配置</h1>
          <p className="sub">推送时间、Bark 推送、大模型、数据接入、Token 用量</p>
        </div>
        <div className="head-actions">
          <button className="btn primary" disabled={busy === 'save'} onClick={() => save()}>{busy === 'save' ? '保存中…' : '保存设置'}</button>
        </div>
      </header>

      {err && <div className="alert error">{err}</div>}
      {msg && <div className="alert ok">{msg}</div>}

      {/* ---------------- profile ---------------- */}
      <section className="card">
        <div className="card-title"><span>个人资料</span><span className="muted small">用于判断年龄/性别对指标的影响，只保存在你的服务器</span></div>
        <div className="form-grid">
          <label className="field"><span>昵称</span>
            <input value={s.profile?.displayName || ''} onChange={(e) => set('profile.displayName', e.target.value)} />
          </label>
          <label className="field"><span>性别</span>
            <select value={s.profile?.gender || 'male'} onChange={(e) => set('profile.gender', e.target.value)}>
              <option value="male">男</option>
              <option value="female">女</option>
            </select>
          </label>
          <label className="field"><span>出生日期</span>
            <input type="date" value={s.profile?.birthDate || ''} onChange={(e) => set('profile.birthDate', e.target.value)} />
          </label>
          <label className="field"><span>身高 (cm)</span>
            <input type="number" step="0.5" value={s.profile?.heightCm ?? ''} onChange={(e) => set('profile.heightCm', Number(e.target.value))} />
          </label>
        </div>
      </section>

      {/* ---------------- push ---------------- */}
      <section className="card">
        <div className="card-title"><span>iPhone 推送（Bark）</span>
          <span className="row gap">
            <button className="btn ghost small" onClick={testPush} disabled={busy === 'push'}>{busy === 'push' ? '发送中…' : '发送测试推送'}</button>
          </span>
        </div>
        <div className="form-grid">
          <label className="field"><span>启用推送</span>
            <select value={s.push.enabled ? '1' : '0'} onChange={(e) => set('push.enabled', e.target.value === '1')}>
              <option value="1">开启</option><option value="0">关闭（仍生成报告，不推送）</option>
            </select>
          </label>
          <label className="field span2"><span>Bark 地址（Bark App 里复制的第一个 URL，形如 https://api.day.app/你的key）</span>
            <input value={s.push.barkBaseUrl || ''} onChange={(e) => set('push.barkBaseUrl', e.target.value)} placeholder="https://api.day.app/xxxxxxxxxxxxxxxx" />
          </label>
          <label className="field"><span>分组 group</span>
            <input value={s.push.group || ''} onChange={(e) => set('push.group', e.target.value)} placeholder="watchdoctor" />
          </label>
          <label className="field"><span>铃声 sound（可选）</span>
            <input value={s.push.sound || ''} onChange={(e) => set('push.sound', e.target.value)} placeholder="留空用默认" />
          </label>
          <label className="field"><span>级别 level（可选）</span>
            <select value={s.push.level || ''} onChange={(e) => set('push.level', e.target.value)}>
              <option value="">默认</option><option value="active">active</option><option value="timeSensitive">timeSensitive</option><option value="passive">passive</option>
            </select>
          </label>
          <label className="field"><span>点击跳转链接（可选）</span>
            <input value={s.push.clickUrl || ''} onChange={(e) => set('push.clickUrl', e.target.value)} placeholder="例如 http://你的服务器/watchdoctor/" />
          </label>
        </div>
        <p className="hint">Bark 地址只保存在你的服务器上；不想用 Bark 时把「启用推送」关掉即可，也可以随时换回自带 App / 邮件通道。</p>
      </section>

      {/* ---------------- schedule ---------------- */}
      <section className="card">
        <div className="card-title"><span>报告与推送时间</span><span className="muted small">时区 {s.timezone}（按服务器本地时间执行，误差 1 分钟内）</span></div>
        <div className="form-grid">
          <label className="field"><span>每日简报</span>
            <select value={s.schedule.dailyEnabled ? '1' : '0'} onChange={(e) => set('schedule.dailyEnabled', e.target.value === '1')}>
              <option value="1">开启</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>日报推送时间（每天）</span>
            <input type="time" value={s.schedule.dailyTime} onChange={(e) => set('schedule.dailyTime', e.target.value)} />
          </label>
          <label className="field"><span>周报</span>
            <select value={s.schedule.weeklyEnabled ? '1' : '0'} onChange={(e) => set('schedule.weeklyEnabled', e.target.value === '1')}>
              <option value="1">开启</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>周报推送日</span>
            <select value={String(s.schedule.weeklyDay)} onChange={(e) => set('schedule.weeklyDay', Number(e.target.value))}>
              {WEEKDAYS.map((w, i) => <option key={w} value={String(i + 1)}>{w}</option>)}
            </select>
          </label>
          <label className="field"><span>周报时间</span>
            <input type="time" value={s.schedule.weeklyTime} onChange={(e) => set('schedule.weeklyTime', e.target.value)} />
          </label>
          <label className="field"><span>月报</span>
            <select value={s.schedule.monthlyEnabled ? '1' : '0'} onChange={(e) => set('schedule.monthlyEnabled', e.target.value === '1')}>
              <option value="1">开启</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>月报推送日（每月 1–28 号，统计上个月）</span>
            <input type="number" min={1} max={28} value={s.schedule.monthlyDay} onChange={(e) => set('schedule.monthlyDay', Number(e.target.value))} />
          </label>
          <label className="field"><span>月报时间</span>
            <input type="time" value={s.schedule.monthlyTime} onChange={(e) => set('schedule.monthlyTime', e.target.value)} />
          </label>
          <label className="field"><span>异常即时推送</span>
            <select value={s.schedule.anomalyEnabled ? '1' : '0'} onChange={(e) => set('schedule.anomalyEnabled', e.target.value === '1')}>
              <option value="1">开启（规则命中橙/红 立即推送）</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>瘦腰计划 · 早间推送</span>
            <select value={s.schedule.planMorningEnabled ? '1' : '0'} onChange={(e) => set('schedule.planMorningEnabled', e.target.value === '1')}>
              <option value="1">开启（时刻表 + 当日要点）</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>早间推送时间</span>
            <input type="time" value={s.schedule.planMorningTime || '07:00'} onChange={(e) => set('schedule.planMorningTime', e.target.value)} />
          </label>
          <label className="field"><span>瘦腰计划 · 训练推送</span>
            <select value={s.schedule.planWorkoutEnabled ? '1' : '0'} onChange={(e) => set('schedule.planWorkoutEnabled', e.target.value === '1')}>
              <option value="1">开启（今天练什么 + 动作组数）</option><option value="0">关闭</option>
            </select>
          </label>
          <label className="field"><span>训练推送时间</span>
            <input type="time" value={s.schedule.planWorkoutTime || '18:30'} onChange={(e) => set('schedule.planWorkoutTime', e.target.value)} />
          </label>
        </div>
      </section>

      {/* ---------------- waist plan ---------------- */}
      <section className="card">
        <div className="card-title"><span>瘦腰计划（免登录打卡页）</span><span className="muted small">令牌每天更换；Bark 通知点开即带当日令牌</span></div>
        <div className="kv">
          <div className="kv-label">今日计划链接</div>
          <div className="kv-value mono">{planLink?.url || '载入中…'}</div>
          <button className="btn ghost small" onClick={() => planLink && copy(planLink.url, '今日计划链接')}>复制</button>
          <button className="btn ghost small" onClick={() => { location.hash = '#/plan' }}>打开</button>
        </div>
        <div className="row gap wrap" style={{ marginTop: 10 }}>
          <button className="btn ghost small" disabled={busy === 'plan1'} onClick={async () => {
            setBusy('plan1'); setErr(''); setMsg('')
            try { const r = await api('/plan/push', { method: 'POST', body: { kind: 'morning' } }); r.ok ? setMsg(r.message) : setErr(r.message) } catch (e: any) { setErr(e.message) } finally { setBusy('') }
          }}>{busy === 'plan1' ? '发送中…' : '立即推送今日时刻表'}</button>
          <button className="btn ghost small" disabled={busy === 'plan2'} onClick={async () => {
            setBusy('plan2'); setErr(''); setMsg('')
            try { const r = await api('/plan/push', { method: 'POST', body: { kind: 'workout' } }); r.ok ? setMsg(r.message) : setErr(r.message) } catch (e: any) { setErr(e.message) } finally { setBusy('') }
          }}>{busy === 'plan2' ? '发送中…' : '立即推送今日训练'}</button>
        </div>
        <p className="hint">免登录页面只暴露当日计划、打卡状态与腰围目标，凭 HMAC 签名的当日令牌访问（有效期当天 + 次日宽限），无法修改其它任何数据。朋友/家人点到链接也只会看到你的计划页，不会进入后台。</p>
      </section>

      {/* ---------------- llm ---------------- */}
      <section className="card">
        <div className="card-title"><span>大模型</span><span className="muted small">OpenAI 兼容接口 · 云端调用 · 只发送聚合后的摘要数据</span></div>
        <div className="form-grid">
          <label className="field"><span>启用大模型</span>
            <select value={s.llm.enabled ? '1' : '0'} onChange={(e) => set('llm.enabled', e.target.value === '1')}>
              <option value="1">开启</option><option value="0">关闭（仅使用规则模板）</option>
            </select>
          </label>
          <label className="field span2"><span>API Base URL</span>
            <input value={s.llm.baseUrl} onChange={(e) => set('llm.baseUrl', e.target.value)} placeholder="https://api.deepseek.com/v1" />
          </label>
          <label className="field"><span>模型名</span>
            <input value={s.llm.model} onChange={(e) => set('llm.model', e.target.value)} placeholder="deepseek-chat" />
          </label>
          <label className="field"><span>API Key {s.llm.hasApiKey ? '（已配置，留空表示不修改）' : '（未配置）'}</span>
            <input type="password" value={apiKeyInput} onChange={(e) => setApiKeyInput(e.target.value)} placeholder={s.llm.hasApiKey ? '••••••••（留空保持不变）' : 'sk-...'} autoComplete="off" />
          </label>
          <label className="field"><span>temperature</span>
            <input type="number" step="0.1" min="0" max="2" value={s.llm.temperature} onChange={(e) => set('llm.temperature', Number(e.target.value))} />
          </label>
          <label className="field"><span>max_tokens</span>
            <input type="number" step="100" value={s.llm.maxTokens} onChange={(e) => set('llm.maxTokens', Number(e.target.value))} />
          </label>
          <label className="field span3"><span>附加系统提示词（可选，例如“语气温和一些，尽量给出饮食建议”）</span>
            <textarea rows={2} value={s.llm.systemPromptExtra || ''} onChange={(e) => set('llm.systemPromptExtra', e.target.value)} />
          </label>
        </div>
        <div className="row wrap gap" style={{ marginTop: 10 }}>
          {LLM_PRESETS.map((p) => (
            <button key={p.name} className="btn ghost small" onClick={() => { set('llm.baseUrl', p.baseUrl); set('llm.model', p.model); setMsg(`已填入 ${p.name} 接口，别忘了填 API Key 并保存`) }}>{p.name}</button>
          ))}
          {s.llm.hasApiKey && (
            <label className="checkbox small">
              <input type="checkbox" checked={clearKey} onChange={(e) => setClearKey(e.target.checked)} />
              <span>清除已保存的 API Key</span>
            </label>
          )}
        </div>
        <p className="hint">未配置 Key 时系统仍会生成报告（规则模板版），不会消耗 token。</p>
      </section>

      {/* ---------------- ingest ---------------- */}
      <section className="card">
        <div className="card-title"><span>数据接入（iPhone → 服务器）</span></div>
        <div className="kv">
          <div className="kv-label">上报地址</div>
          <div className="kv-value mono">{ingestUrl}</div>
          <button className="btn ghost small" onClick={() => copy(ingestUrl, '上报地址')}>复制</button>
        </div>
        <div className="kv">
          <div className="kv-label">备用地址（经 80 端口）</div>
          <div className="kv-value mono">{ingestUrlAlt}</div>
          <button className="btn ghost small" onClick={() => copy(ingestUrlAlt, '备用地址')}>复制</button>
        </div>
        <div className="kv">
          <div className="kv-label">接入密钥（请求头 X-API-Key）</div>
          <div className="kv-value mono">{s.ingestKey}</div>
          <button className="btn ghost small" onClick={() => copy(s.ingestKey, '接入密钥')}>复制</button>
          <button className="btn ghost small" onClick={rotate}>轮换</button>
        </div>
        <div className="kv">
          <div className="kv-label">健康检查</div>
          <div className="kv-value mono">{ingestUrl.replace('/ingest', '/ping')}</div>
        </div>
        <p className="hint">iPhone 端配置步骤见项目根目录《IPHONE_APPLE_WATCH_GUIDE.md》。Health Auto Export 里新建 REST API 自动化：POST、JSON、Health Metrics 选全部、自定义请求头 X-API-Key 填上面的密钥。</p>
        <div className="kv">
          <div className="kv-label">导入历史数据（export.xml）</div>
          <input type="file" accept=".xml" onChange={(e) => setXmlFile(e.target.files && e.target.files[0] ? e.target.files[0] : null)} />
          <button className="btn ghost small" disabled={!xmlFile || busy === 'xml'} onClick={importXml}>{busy === 'xml' ? '解析中…' : '上传并导入'}</button>
        </div>
        <p className="hint">在 iPhone「健康」App → 右上角头像 → 导出所有健康数据，会得到一个 export.xml（可能几百 MB）。导入的是历史数量型指标（心率/HRV/血氧/步数/体重等），睡眠不包含在内，重复导入不会重复计数。</p>
      </section>

      {/* ---------------- token usage ---------------- */}
      <section className="card">
        <div className="card-title"><span>Token 用量统计</span><span className="muted small">仅统计本服务器发起的大模型调用</span></div>
        <div className="stat-row">
          <div><span>调用次数</span><b>{usageTotals.calls ?? 0}</b></div>
          <div><span>输入 tokens</span><b>{usageTotals.prompt_tokens ?? 0}</b></div>
          <div><span>输出 tokens</span><b>{usageTotals.completion_tokens ?? 0}</b></div>
          <div><span>总 tokens</span><b>{usageTotals.total_tokens ?? 0}</b></div>
          <div><span>失败次数</span><b>{usageTotals.failed_calls ?? 0}</b></div>
        </div>
        <div className="muted small" style={{ margin: '10px 0 4px' }}>近 14 天每日 token</div>
        <Bars items={dayBars} height={110} unit=" tokens" color="#4f7cff" />
        <div className="grid-2" style={{ marginTop: 12 }}>
          <div>
            <div className="muted small" style={{ marginBottom: 6 }}>按用途</div>
            <table className="table">
              <thead><tr><th>用途</th><th>次数</th><th>总 tokens</th></tr></thead>
              <tbody>
                {(usage?.byPurpose || []).map((u: any) => (
                  <tr key={u.purpose}><td>{u.purpose}</td><td>{u.calls}</td><td>{u.total_tokens}</td></tr>
                ))}
                {(!usage?.byPurpose || usage.byPurpose.length === 0) && <tr><td colSpan={3} className="empty-line">暂无调用记录</td></tr>}
              </tbody>
            </table>
          </div>
          <div>
            <div className="muted small" style={{ marginBottom: 6 }}>按模型</div>
            <table className="table">
              <thead><tr><th>模型</th><th>次数</th><th>总 tokens</th></tr></thead>
              <tbody>
                {(usage?.byModel || []).map((u: any) => (
                  <tr key={u.model}><td>{u.model}</td><td>{u.calls}</td><td>{u.total_tokens}</td></tr>
                ))}
                {(!usage?.byModel || usage.byModel.length === 0) && <tr><td colSpan={3} className="empty-line">暂无调用记录</td></tr>}
              </tbody>
            </table>
          </div>
        </div>
      </section>

      {/* ---------------- demo data ---------------- */}
      <section className="card">
        <div className="card-title"><span>测试数据</span></div>
        <p className="hint" style={{ marginTop: 0 }}>生成 90 天“28 岁男性、175cm、72–74kg”的模拟 Apple Watch 数据（含心率、HRV、血氧夜间低谷、睡眠不足、房颤 ECG 等情景），全部标记为测试数据，可一键清除，不影响真实数据。</p>
        <div className="row gap wrap">
          <button className="btn ghost" onClick={seed} disabled={busy === 'seed'}>{busy === 'seed' ? '生成中…（约 10 秒）' : '生成 90 天演示数据'}</button>
          <button className="btn danger" onClick={purge} disabled={busy === 'purge'}>清除所有测试数据</button>
        </div>
      </section>

      {/* ---------------- password ---------------- */}
      <section className="card">
        <div className="card-title"><span>登录密码</span></div>
        <form className="form-grid" onSubmit={changePw}>
          <label className="field"><span>原密码</span>
            <input type="password" value={pw.old} onChange={(e) => setPw({ ...pw, old: e.target.value })} autoComplete="current-password" />
          </label>
          <label className="field"><span>新密码（至少 6 位）</span>
            <input type="password" value={pw.neu} onChange={(e) => setPw({ ...pw, neu: e.target.value })} autoComplete="new-password" />
          </label>
          <div className="field"><span>&nbsp;</span><button className="btn ghost">修改密码</button></div>
        </form>
      </section>

      <div className="row" style={{ justifyContent: 'flex-end', marginTop: 8 }}>
        <button className="btn primary" disabled={busy === 'save'} onClick={() => save()}>{busy === 'save' ? '保存中…' : '保存设置'}</button>
      </div>
      <p className="muted small" style={{ textAlign: 'center', marginTop: 18 }}>
        所有数据仅保存在你自己的服务器 · 本系统非医疗器械，不构成医疗诊断
      </p>
    </div>
  )
}
