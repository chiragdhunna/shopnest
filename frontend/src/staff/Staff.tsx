import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { api, messageOf, remember } from '../api'
import type { Me } from '../types'
import { Admin } from './Admin'
import { Approvals } from './Approvals'
import { Ops } from './Ops'

const titles = { ADMIN: 'Fulfilment desk', APPROVER: 'Refund reviews', OPS: 'Operations', CUSTOMER: '' }

/** A separate console with its own session. A customer's cookie is never read here. */
export function StaffApp() {
  const [me, setMe] = useState<Me | null>(null)
  const [error, setError] = useState('')

  useEffect(() => {
    api<Me>('/staff/me').then((user) => { remember('staff', user); setMe(user) }, () => undefined)
  }, [])

  async function signIn(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = Object.fromEntries(new FormData(event.currentTarget))
    try {
      const user = await api<Me>('/staff/login', form)
      remember('staff', user)
      setMe(user)
      setError('')
    } catch (e) {
      setError(messageOf(e))
    }
  }

  async function signOut() {
    await api('/staff/logout', {}).catch(() => undefined)
    remember('staff', null)
    setMe(null)
  }

  return (
    <div className="staff">
      <header className="topbar">
        <span className="brand">ShopNest <span>staff</span></span>
        <nav aria-label="Staff">
          {me && <span>{me.name}</span>}
          {me ? <button className="link" onClick={signOut}>Sign out</button> : <Link to="/">Back to the shop</Link>}
        </nav>
      </header>
      <main className="page">
        {!me ? (
          <div className="narrow">
            <h1>Staff sign in</h1>
            <form className="stack panel" onSubmit={signIn}>
              <label>Username<input name="username" required autoComplete="username" placeholder="approver.one" /></label>
              <label>Password<input name="password" type="password" required autoComplete="current-password" /></label>
              <label>6-digit code<input name="code" required inputMode="numeric" pattern="[0-9]{6}" autoComplete="one-time-code" /></label>
              {error && <p className="error" role="alert">{error}</p>}
              <button className="button">Sign in</button>
            </form>
            <p className="muted small">Get a code with <code>python scripts/dev.py code approver.one</code>. Other accounts: approver.two, approver.three, store.admin, ops.one, ops.two.</p>
          </div>
        ) : (
          <>
            <h1>{titles[me.role]}</h1>
            {me.role === 'APPROVER' && <Approvals />}
            {me.role === 'ADMIN' && <Admin />}
            {me.role === 'OPS' && <Ops />}
          </>
        )}
      </main>
    </div>
  )
}

/** Loads a list, refreshes it on a timer, and reports errors from actions in one place. */
export function useLive<T>(path: string, everyMs = 4000) {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState('')
  const load = useCallback(() => api<T>(path).then(setData, (e) => setError(messageOf(e))), [path])
  useEffect(() => {
    void load()
    const timer = setInterval(load, everyMs)
    return () => clearInterval(timer)
  }, [load, everyMs])
  const run = useCallback(async (action: () => Promise<unknown>) => {
    setError('')
    try { await action() } catch (e) { setError(messageOf(e)) }
    await load()
  }, [load])
  return { data, error, run }
}
