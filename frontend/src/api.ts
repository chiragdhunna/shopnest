import type { Me } from './types'

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

/** Customer and staff sessions are separate cookies, so each keeps its own CSRF token. */
const csrf = { customer: '', staff: '' }

export function remember(side: keyof typeof csrf, me: Me | null) {
  csrf[side] = me?.csrfToken ?? ''
}

export async function api<T = void>(path: string, body?: unknown, headers: Record<string, string> = {}): Promise<T> {
  const side = path.startsWith('/staff/') ? 'staff' : 'customer'
  let response: Response
  try {
    response = await fetch('/api' + path, {
      method: body === undefined ? 'GET' : 'POST',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf[side], ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
  } catch {
    throw new ApiError(0, 'OFFLINE', "We can't reach the store right now. Check your connection and try again")
  }
  const text = await response.text()
  if (!response.ok) {
    let code = 'ERROR'
    let message = response.status === 401 ? 'Please sign in again' : 'Something went wrong. Please try again'
    try {
      const parsed = JSON.parse(text) as { code?: string; message?: string }
      code = parsed.code ?? code
      message = parsed.message ?? message
    } catch {
      // Not JSON: keep the generic message.
    }
    throw new ApiError(response.status, code, message)
  }
  return (text ? JSON.parse(text) : undefined) as T
}

export const messageOf = (error: unknown) => (error instanceof Error ? error.message : 'Something went wrong')
