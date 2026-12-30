import { useEffect, useState } from 'react'
import { Routes, Route, NavLink, Navigate, useNavigate, useLocation } from 'react-router-dom'
import { api, getToken, setToken } from './api'
import Login from './pages/Login'
import Dashboard from './pages/Dashboard'
import Trends from './pages/Trends'
import Reports from './pages/Reports'
import Goals from './pages/Goals'
import History from './pages/History'
import Settings from './pages/Settings'
import PublicPlan from './pages/PublicPlan'
import Ask from './pages/Ask'
import ErrorBoundary from './components/ErrorBoundary'

const NAV = [
  { to: '/dashboard', label: '概览', icon: '◎' },
  { to: '/plan', label: '瘦腰计划', icon: '🌱' },
  { to: '/trends', label: '趋势', icon: '∿' },
  { to: '/reports', label: '报告', icon: '▤' },
  { to: '/goals', label: '目标', icon: '◈' },
  { to: '/ask', label: '问医生', icon: '✎' },
  { to: '/history', label: '历史数据', icon: '☰' },
  { to: '/settings', label: '配置', icon: '⚙' }
]

export default function App() {
  const [me, setMe] = useState<any>(null)
  const [loading, setLoading] = useState(true)
  const nav = useNavigate()
  const loc = useLocation()

  const refreshMe = () => {
    if (!getToken()) {
      setMe(null)
      setLoading(false)
      return
    }
    api('/auth/me')
      .then((m) => setMe(m))
      .catch(() => setMe(null))
      .finally(() => setLoading(false))
  }

  useEffect(() => {
    refreshMe()
  }, [])

  useEffect(() => {
    const isPublic = loc.pathname === '/login' || loc.pathname === '/plan'
    if (!loading && !me && !isPublic) nav('/login', { replace: true })
  }, [loading, me, loc.pathname])

  if (loading) {
    return <div className="boot">载入中…</div>
  }

  if (!me) {
    return (
      <Routes>
        <Route path="/login" element={<Login onSuccess={() => { refreshMe(); nav('/dashboard') }} />} />
        <Route path="/plan" element={<PublicPlan />} />
        <Route path="*" element={<Navigate to="/login" replace />} />
      </Routes>
    )
  }

  return (
    <div className="shell">
      <aside className="sidebar">
        <div className="brand">
          <div className="brand-logo">♥</div>
          <div>
            <div className="brand-name">Watch Doctor</div>
            <div className="brand-sub">Apple Watch 健康中枢</div>
          </div>
        </div>
        <nav className="nav">
          {NAV.map((n) => (
            <NavLink key={n.to} to={n.to} className={({ isActive }) => 'nav-item' + (isActive ? ' active' : '')}>
              <span className="nav-icon">{n.icon}</span>
              <span>{n.label}</span>
            </NavLink>
          ))}
        </nav>
        <div className="sidebar-foot">
          <div className="who">
            <div className="who-name">{me.profile?.displayName || me.username}</div>
            <div className="who-sub">{me.username} · 个人模式</div>
          </div>
          <button
            className="btn ghost small"
            onClick={() => {
              setToken(null)
              setMe(null)
              nav('/login')
            }}
          >
            退出
          </button>
        </div>
      </aside>
      <main className="main">
        {/* key=pathname resets the boundary when switching pages */}
        <ErrorBoundary key={loc.pathname}>
          <Routes>
            <Route path="/dashboard" element={<Dashboard />} />
            <Route path="/plan" element={<PublicPlan />} />
            <Route path="/trends" element={<Trends />} />
            <Route path="/reports" element={<Reports />} />
            <Route path="/goals" element={<Goals />} />
            <Route path="/ask" element={<Ask />} />
            <Route path="/history" element={<History />} />
            <Route path="/settings" element={<Settings />} />
            <Route path="*" element={<Navigate to="/dashboard" replace />} />
          </Routes>
        </ErrorBoundary>
      </main>
    </div>
  )
}
