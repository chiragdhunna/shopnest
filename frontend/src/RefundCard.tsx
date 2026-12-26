import { useEffect, useState } from 'react'
import { api, messageOf } from './api'
import { describeRefund, rupees } from './format'
import type { Language, Refund } from './types'

const settled = (r: Refund) => ['SUCCESS', 'FAILED_FINAL', 'CANCELLED'].includes(r.state)

const withdrawText: Record<Language, string> = { en: 'Withdraw request', hi: 'अनुरोध वापस लें', hinglish: 'Request wapas lein' }

/** Shows one refund and keeps asking the server until its outcome is final. */
export function RefundCard({ initial, language = 'en', onChange }: { initial: Refund; language?: Language; onChange?: () => void }) {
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

  const { label, tone, detail } = describeRefund(refund, language)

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
        <span className="ref">{refund.id}, {refund.orderId}</span>
        {refund.withdrawable && <button className="link" onClick={withdraw}>{withdrawText[language]}</button>}
      </footer>
      {error && <p className="error" role="alert">{error}</p>}
    </section>
  )
}
