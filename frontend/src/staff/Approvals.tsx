import { useState } from 'react'
import { api } from '../api'
import { moment, rupees } from '../format'
import type { Reason } from '../types'
import { useLive } from './Staff'

interface Ticket {
  id: string
  state: string
  version: number
  digest: string
  requiredVotes: number
  approvals: number
  voted: boolean
  refundId: string
  orderId: string
  amountPaise: number
  paidPaise: number
  reason: Reason
  routeReason: string
  items: string
  createdAt: string
  expiresAt: string
}

const why: Record<string, string> = {
  ABOVE_DIRECT_LIMIT: 'Above the limit for automatic refunds',
  HIGH_VALUE: 'High value, needs two people',
  ROLLING_CAP: 'Over the customer’s 24 hour cap',
  NEAR_LIMIT_PATTERN: 'Third request just under the limit in a week',
  REPEAT_CLAIM: 'An item here was refunded before',
}
const reasons: Record<Reason, string> = {
  DAMAGED: 'Damaged, confirmed by the warehouse',
  CHANGED_MIND: 'Changed their mind, item received',
  CANCELLED: 'Cancelled before shipping',
}

export function Approvals() {
  const { data, error, run } = useLive<Ticket[]>('/staff/tickets')
  const open = data?.filter((t) => ['PENDING', 'PART_VOTED'].includes(t.state) && !t.voted)
  const done = data?.filter((t) => !open?.includes(t))
  return (
    <>
      <p className="muted">Cases are assigned at random. Each vote needs a fresh code.</p>
      {error && <p className="error" role="alert">{error}</p>}
      {open?.length === 0 && <p className="panel">Nothing is waiting for you.</p>}
      <div className="stack">{open?.map((t) => <TicketCard key={t.id} ticket={t} run={run} />)}</div>
      {!!done?.length && (
        <>
          <h2>Earlier</h2>
          <div className="scroll"><table>
            <thead><tr><th>Ticket</th><th>Refund</th><th>Amount</th><th>State</th></tr></thead>
            <tbody>{done.map((t) => <tr key={t.id}><td>{t.id}</td><td>{t.refundId}</td><td>{rupees(t.amountPaise)}</td><td>{t.state.toLowerCase().replace('_', ' ')}</td></tr>)}</tbody>
          </table></div>
        </>
      )}
    </>
  )
}

function TicketCard({ ticket, run }: { ticket: Ticket; run: (a: () => Promise<unknown>) => Promise<void> }) {
  const [code, setCode] = useState('')
  const vote = (decision: 'APPROVE' | 'REJECT') => run(async () => {
    await api(`/staff/tickets/${ticket.id}/vote`, { decision, version: ticket.version, digest: ticket.digest, code })
    setCode('')
  })
  const ready = /^\d{6}$/.test(code)
  return (
    <section className="panel ticket">
      <div className="row between"><h2>{rupees(ticket.amountPaise)}</h2><span className="ref">{ticket.id}</span></div>
      <dl className="facts">
        <div><dt>Items</dt><dd>{ticket.items}</dd></div>
        <div><dt>Order</dt><dd>{ticket.orderId}, paid {rupees(ticket.paidPaise)}</dd></div>
        <div><dt>Reason</dt><dd>{reasons[ticket.reason]}</dd></div>
        <div><dt>Why it’s here</dt><dd>{why[ticket.routeReason] ?? ticket.routeReason}</dd></div>
        <div><dt>Votes</dt><dd>{ticket.approvals} of {ticket.requiredVotes}</dd></div>
        <div><dt>Expires</dt><dd>{moment(ticket.expiresAt)}</dd></div>
      </dl>
      <div className="row">
        <label className="code">6-digit code<input value={code} inputMode="numeric" maxLength={6} autoComplete="one-time-code" onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))} /></label>
        <button className="button" disabled={!ready} onClick={() => vote('APPROVE')}>Approve</button>
        <button className="button quiet" disabled={!ready} onClick={() => vote('REJECT')}>Reject</button>
      </div>
    </section>
  )
}
