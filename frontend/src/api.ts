// Thin typed client over the backend. Errors surface the server's Problem Details message.

export interface User { id: number; email: string; role: 'USER' | 'ADMIN' }
export interface TokenResponse { accessToken: string; expiresAt: string; user: User }
export interface Link {
  id: number; shortCode: string; shortUrl: string; destinationUrl: string; customAlias: boolean
  status: 'ACTIVE' | 'DISABLED'; effectiveStatus: 'ACTIVE' | 'DISABLED' | 'EXPIRED'
  expiresAt: string | null; createdAt: string; updatedAt: string
}
export interface Page<T> { items: T[]; page: number; size: number; totalItems: number; totalPages: number }
export type ReportReason = 'PHISHING' | 'MALWARE' | 'SPAM' | 'ILLEGAL' | 'OTHER'
export interface Summary { totalClicks: number; uniqueVisitors: number; from: string; to: string; pendingEvents: number; generatedAt: string }
export interface Point { bucketStart: string; clicks: number }
export interface TimeSeries { interval: 'day' | 'hour'; points: Point[] }
export interface ReferrerCount { referrer: string; clicks: number }
export interface Devices { mobile: number; desktop: number; tablet: number; bot: number; other: number }
export interface TopLink { linkId: number; shortCode: string; destinationUrl: string; clicks: number }

export interface AbuseReport {
  id: number; shortCode: string; linkId: number; destinationUrl: string; linkStatus: string
  reason: string; details: string | null; status: 'OPEN' | 'RESOLVED'; resolution: string | null
  createdAt: string; resolvedAt: string | null; openReportsForLink: number
}

export class ApiError extends Error {
  status: number
  fieldErrors: Record<string, string>
  constructor(status: number, message: string, fieldErrors: Record<string, string> = {}) {
    super(message)
    this.status = status
    this.fieldErrors = fieldErrors
  }
}

const TOKEN_KEY = 'redirectx.token'
export const session = {
  get: (): TokenResponse | null => {
    const raw = localStorage.getItem(TOKEN_KEY)
    if (!raw) return null
    const t = JSON.parse(raw) as TokenResponse
    return new Date(t.expiresAt) > new Date() ? t : null
  },
  set: (t: TokenResponse) => localStorage.setItem(TOKEN_KEY, JSON.stringify(t)),
  clear: () => localStorage.removeItem(TOKEN_KEY),
}

let onUnauthorized: () => void = () => {}
export const setUnauthorizedHandler = (fn: () => void) => { onUnauthorized = fn }

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {}
  const token = session.get()?.accessToken
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  let res: Response
  try {
    res = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  } catch {
    throw new ApiError(0, 'Cannot reach the server. Is the backend running?')
  }
  if (res.status === 401 && token) onUnauthorized()
  if (!res.ok) {
    let msg = `Request failed (${res.status})`
    let fields: Record<string, string> = {}
    try {
      const p = await res.json()
      msg = p.detail ?? msg
      fields = p.errors ?? {}
    } catch { /* non-JSON error body */ }
    throw new ApiError(res.status, msg, fields)
  }
  return res.status === 204 ? (undefined as T) : res.json()
}

const qs = (p: Record<string, string | number | undefined>) =>
  new URLSearchParams(Object.entries(p).filter(([, v]) => v !== undefined && v !== '').map(([k, v]) => [k, String(v)])).toString()

export const api = {
  register: (email: string, password: string) => request<TokenResponse>('POST', '/api/v1/auth/register', { email, password }),
  login: (email: string, password: string) => request<TokenResponse>('POST', '/api/v1/auth/login', { email, password }),
  listLinks: (page: number, status?: string) => request<Page<Link>>('GET', `/api/v1/links?${qs({ page, size: 10, status })}`),
  createLink: (b: { destinationUrl: string; customAlias?: string; expiresAt?: string }) => request<Link>('POST', '/api/v1/links', b),
  updateLink: (id: number, b: { destinationUrl?: string; expiresAt?: string; clearExpiry?: boolean }) => request<Link>('PATCH', `/api/v1/links/${id}`, b),
  disableLink: (id: number) => request<Link>('POST', `/api/v1/links/${id}/disable`),
  deleteLink: (id: number) => request<void>('DELETE', `/api/v1/links/${id}`),
  summary: (id: number, from: string, to: string) => request<Summary>('GET', `/api/v1/links/${id}/analytics/summary?${qs({ from, to })}`),
  timeseries: (id: number, from: string, to: string, interval: string) =>
    request<TimeSeries>('GET', `/api/v1/links/${id}/analytics/timeseries?${qs({ from, to, interval })}`),
  referrers: (id: number, from: string, to: string) => request<ReferrerCount[]>('GET', `/api/v1/links/${id}/analytics/referrers?${qs({ from, to })}`),
  devices: (id: number, from: string, to: string) => request<Devices>('GET', `/api/v1/links/${id}/analytics/devices?${qs({ from, to })}`),
  abuseReports: (status: string, page: number) => request<{ items: AbuseReport[]; totalItems: number }>('GET', `/api/v1/admin/abuse-reports?${qs({ status, page, size: 20 })}`),
  resolveReport: (id: number, action: 'DISABLE_LINK' | 'DISMISS') => request<AbuseReport>('POST', `/api/v1/admin/abuse-reports/${id}/resolve`, { action }),
  reportLink: (b: { shortCode: string; reason: ReportReason; details?: string }) => request<{ id: number; status: string }>('POST', '/api/v1/abuse-reports', b),
  topLinks: (from: string, to: string) => request<TopLink[]>('GET', `/api/v1/analytics/top-links?${qs({ from, to, limit: 5 })}`),
}
