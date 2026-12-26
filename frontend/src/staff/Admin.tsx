import { api } from '../api'
import { day, moment, orderStatus, rupees } from '../format'
import type { Order, Reason } from '../types'
import { useLive } from './Staff'

interface OrderRow { id: string; status: Order['status']; paidPaise: number; disputeOpen: boolean; placedAt: string; items: string }
interface Inspection { id: number; orderId: string; title: string; reason: Reason; state: 'OPEN' | 'VERIFIED' | 'REJECTED'; openedAt: string }
interface Case { id: string; kind: string; orderId: string | null; refundId: string | null; summary: string; state: string; createdAt: string }

const modes: Record<string, string> = {
  NORMAL: 'Works normally',
  LOST_REPLY: 'Pays, but the reply is lost',
  PENDING: 'Takes 15 seconds, then a webhook',
  FAIL: 'Declines the refund',
  DOWN: 'Unavailable',
}

export function Admin() {
  const orders = useLive<OrderRow[]>('/staff/admin/orders')
  const inspections = useLive<Inspection[]>('/staff/admin/inspections')
  const cases = useLive<Case[]>('/staff/admin/cases')
  const gateway = useLive<{ mode: string }>('/staff/admin/gateway', 15000)
  const waiting = inspections.data?.filter((i) => i.state === 'OPEN')
  const post = (path: string, body: unknown = {}) => () => api(`/staff/admin${path}`, body)
  return (
    <>
      {[orders, inspections, cases, gateway].map((s, i) => s.error && <p key={i} className="error" role="alert">{s.error}</p>)}
      <section className="panel">
        <label>Pretend payment provider
          <select value={gateway.data?.mode ?? 'NORMAL'} onChange={(e) => void gateway.run(post('/gateway', { mode: e.target.value }))}>
            {Object.entries(modes).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>
        <p className="muted small">For demos: decides what happens to the next refund that is sent.</p>
      </section>

      <h2>Warehouse checks</h2>
      {waiting?.length === 0 && <p className="muted">No items are waiting for a check.</p>}
      {!!waiting?.length && <div className="scroll"><table>
        <thead><tr><th>Item</th><th>Order</th><th>Claim</th><th>Opened</th><th>Finding</th></tr></thead>
        <tbody>{waiting.map((i) => (
          <tr key={i.id}><td>{i.title}</td><td>{i.orderId}</td><td>{i.reason === 'DAMAGED' ? 'Damaged' : 'Changed mind'}</td><td>{day(i.openedAt)}</td>
            <td className="row"><button className="link" onClick={() => void inspections.run(post(`/inspections/${i.id}`, { verified: true }))}>Confirm claim</button><button className="link" onClick={() => void inspections.run(post(`/inspections/${i.id}`, { verified: false }))}>Doesn’t match</button></td></tr>
        ))}</tbody>
      </table></div>}

      <h2>Support cases</h2>
      <div className="scroll"><table>
        <thead><tr><th>Case</th><th>Type</th><th>Facts</th><th>Opened</th><th></th></tr></thead>
        <tbody>{cases.data?.filter((c) => c.state === 'OPEN').map((c) => (
          <tr key={c.id}><td>{c.id}</td><td>{c.kind.toLowerCase().replaceAll('_', ' ')}</td><td>{c.refundId ? `${c.refundId}: ` : ''}{c.summary}</td><td>{moment(c.createdAt)}</td>
            <td><button className="link" onClick={() => void cases.run(post(`/cases/${c.id}/close`))}>Close</button></td></tr>
        ))}</tbody>
      </table></div>

      <h2>Orders</h2>
      <div className="scroll"><table>
        <thead><tr><th>Order</th><th>Items</th><th>Paid</th><th>Placed</th><th>Status</th><th>Next step</th></tr></thead>
        <tbody>{orders.data?.map((o) => (
          <tr key={o.id}><td>{o.id}</td><td>{o.items}</td><td>{rupees(o.paidPaise)}</td><td>{day(o.placedAt)}</td><td>{o.disputeOpen ? 'Bank dispute' : orderStatus[o.status]}</td>
            <td className="row">
              {o.status === 'PAID' && <button className="link" onClick={() => void orders.run(post(`/orders/${o.id}/ship`))}>Mark shipped</button>}
              {o.status === 'SHIPPED' && <button className="link" onClick={() => void orders.run(post(`/orders/${o.id}/deliver`))}>Mark delivered</button>}
              {o.status === 'DELIVERED' && !o.disputeOpen && <button className="link" onClick={() => void orders.run(post(`/orders/${o.id}/dispute`))}>Record bank dispute</button>}
            </td></tr>
        ))}</tbody>
      </table></div>
    </>
  )
}
