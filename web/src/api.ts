// Thin client for the LedgerIQ API. The login token lives in localStorage on this device only.

export const API_URL = (import.meta.env.VITE_API_URL as string | undefined)?.replace(/\/$/, '') ?? 'http://localhost:8080'

const TOKEN_KEY = 'liq_token'

export const auth = {
  get token() {
    return localStorage.getItem(TOKEN_KEY)
  },
  set(token: string) {
    localStorage.setItem(TOKEN_KEY, token)
  },
  clear() {
    localStorage.removeItem(TOKEN_KEY)
  },
}

export class ApiError extends Error {
  status: number
  code?: string
  constructor(status: number, message: string, code?: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

export async function api<T>(path: string, init: RequestInit & { json?: unknown } = {}): Promise<T> {
  const headers = new Headers(init.headers)
  if (auth.token) headers.set('Authorization', `Bearer ${auth.token}`)
  let body = init.body
  if (init.json !== undefined) {
    headers.set('Content-Type', 'application/json')
    body = JSON.stringify(init.json)
  }
  let res: Response
  try {
    res = await fetch(API_URL + path, { ...init, headers, body })
  } catch {
    throw new ApiError(0, "Can't reach the LedgerIQ server. It may be starting up; try again in a minute.")
  }
  if (res.status === 401 && !path.startsWith('/api/auth/')) {
    auth.clear()
    window.location.assign('/login')
    throw new ApiError(401, 'Signed out')
  }
  const text = await res.text()
  const data = text ? JSON.parse(text) : null
  if (!res.ok) throw new ApiError(res.status, data?.error ?? `Request failed (${res.status})`, data?.code)
  return data as T
}

export const get = <T,>(path: string) => api<T>(path)
export const post = <T,>(path: string, json?: unknown) => api<T>(path, { method: 'POST', json: json ?? {} })
export const put = <T,>(path: string, json?: unknown) => api<T>(path, { method: 'PUT', json: json ?? {} })
export const patch = <T,>(path: string, json?: unknown) => api<T>(path, { method: 'PATCH', json: json ?? {} })
export const del = <T,>(path: string) => api<T>(path, { method: 'DELETE' })
