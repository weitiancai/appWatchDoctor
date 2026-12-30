// Tiny API client. Base URL is resolved relative to the current page so the app works both
// at "/" (port 18081) and at "/watchdoctor/" (port 80, behind nginx).

const API_BASE = new URL('api', document.baseURI).toString().replace(/\/$/, '');
const TOKEN_KEY = 'awd_token';

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY);
}
export function setToken(t: string | null) {
  if (t) localStorage.setItem(TOKEN_KEY, t);
  else localStorage.removeItem(TOKEN_KEY);
}
export function apiUrl(path: string): string {
  return API_BASE + path;
}

export class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

export async function api<T = any>(path: string, opts: { method?: string; body?: any; raw?: boolean } = {}): Promise<T> {
  const headers: Record<string, string> = {};
  const token = getToken();
  if (token) headers['Authorization'] = 'Bearer ' + token;
  let body: any = undefined;
  if (opts.body !== undefined) {
    if (opts.body instanceof FormData) {
      body = opts.body;
    } else {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(opts.body);
    }
  }
  let res: Response;
  try {
    res = await fetch(API_BASE + path, { method: opts.method || (body ? 'POST' : 'GET'), headers, body });
  } catch (e) {
    throw new ApiError('网络错误，请检查服务器是否可访问', 0);
  }
  if (res.status === 401 && !path.startsWith('/auth/login')) {
    setToken(null);
    const h = location.hash || ''
    if (!h.startsWith('#/login') && !h.startsWith('#/plan')) location.hash = '#/login';
    throw new ApiError('登录已过期，请重新登录', 401);
  }
  const ct = res.headers.get('content-type') || '';
  const data = ct.includes('json') ? await res.json().catch(() => null) : await res.text();
  if (!res.ok) {
    const msg = (data && (data.error || data.message)) || `请求失败 (${res.status})`;
    throw new ApiError(msg, res.status);
  }
  return data as T;
}

export function fmt(v: any, precision = 0): string {
  if (v === null || v === undefined || v === '' || Number.isNaN(Number(v))) return '--';
  const n = Number(v);
  if (precision <= 0) return String(Math.round(n));
  return n.toFixed(precision);
}

export function fmtTime(ts: any): string {
  if (!ts) return '--';
  const s = String(ts).replace('T', ' ');
  return s.length >= 16 ? s.slice(5, 16) : s;
}

export function todayStr(offsetDays = 0): string {
  const d = new Date();
  d.setDate(d.getDate() + offsetDays);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

export const SEVERITY_LABEL: Record<string, string> = {
  good: '平稳', watch: '留意', warn: '需关注', urgent: '尽快就医评估',
  yellow: '留意', orange: '需关注', red: '尽快就医评估', gray: '提示'
};

export function severityClass(s: string): string {
  switch ((s || '').toLowerCase()) {
    case 'good': return 'good';
    case 'watch': case 'yellow': return 'watch';
    case 'warn': case 'orange': return 'warn';
    case 'urgent': case 'red': return 'urgent';
    default: return 'muted';
  }
}
