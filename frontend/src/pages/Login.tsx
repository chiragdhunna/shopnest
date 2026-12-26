import { useState, type FormEvent } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { messageOf } from '../api'
import { useStore } from '../store'

export function LoginPage() {
  const { signIn } = useStore()
  const navigate = useNavigate()
  const from = (useLocation().state as { from?: string } | null)?.from ?? '/'
  const [error, setError] = useState('')

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    try {
      await signIn(String(form.get('email')), String(form.get('password')))
      navigate(from, { replace: true })
    } catch (e) {
      setError(messageOf(e))
    }
  }

  return (
    <div className="page narrow">
      <h1>Sign in</h1>
      <form className="stack panel" onSubmit={submit}>
        <label>Email<input name="email" type="email" required autoComplete="username" placeholder="aarav@example.com" /></label>
        <label>Password<input name="password" type="password" required autoComplete="current-password" /></label>
        {error && <p className="error" role="alert">{error}</p>}
        <button className="button">Sign in</button>
      </form>
      <p className="muted small">Demo accounts: aarav, meera, kabir, zoya, dev and nila, all @example.com. Your copy's password is in <code>.local/dev.env</code>.</p>
    </div>
  )
}
