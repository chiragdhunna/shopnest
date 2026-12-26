import { useEffect, useState } from 'react'
import { api, messageOf } from './api'
import { describeRefund, rupees } from './format'
import type { Refund } from './types'

const settled = (r: Refund) => ['SUCCESS', 'FAILED_FINAL', 'CANCELLED'].includes(r.state)

/** Shows one refund and keeps asking the server until its outcome is final. */
export function RefundCard({ initial, onChange }: { initial: Refund; onChange?: () => void }) {
  const [refund, setRefund] = useState(initial)
  const [error, setError] = useState('')
  const done = settled(refund)

  useEffect(() => setRefund(initial), [initial])

  useEffect(() => {
    if (done) return
    const timer = setInterval(() => {
      api<Refund>(`/refunds/${refund.id}`)
        .then((next) => {
          setRefund(next)
          if (next.state !== refund.state) onChange?.()
        })
        .catch(() => undefined)
    }, 2500)
    return () => clearInterval(timer)
  }, [done, refund.id, refund.state, onChange])

  const { label, tone, detail } = describeRefund(refund)

  async function withdraw() {
    setError('')
    try {
      setRefund(await api<Refund>(`/refunds/${refund.id}/withdraw`, {}))
      onChange?.()
    } catch (e) {
      setError(messageOf(e))
    }
  }

  return (
    <section className={`refund tone-${tone}`} aria-live="polite">
      <header>
        <strong>{label}</strong>
        <span className="money">{rupees(refund.amountPaise)}</span>
      </header>
      <p>{detail}</p>
      <footer>
        <span className="ref">{refund.id} for {refund.orderId}</span>
        {refund.withdrawable && <button className="link" onClick={withdraw}>Withdraw request</button>}
      </footer>
      {error && <p className="error" role="alert">{error}</p>}
    </section>
  )
}
