import { useCallback, useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { api, messageOf } from '../api'
import { Art } from '../Art'
import { openChat } from '../chat/Chat'
import { day, orderStatus, rupees } from '../format'
import { RefundCard } from '../RefundCard'
import type { Order, Unit } from '../types'

export function OrdersPage() {
  const [orders, setOrders] = useState<Order[] | null>(null)
  const [error, setError] = useState('')
  useEffect(() => { api<Order[]>('/orders').then(setOrders, (e) => setError(messageOf(e))) }, [])
  return (
    <div className="page">
      <h1>My orders</h1>
      {error && <p className="error" role="alert">{error}</p>}
      {orders?.length === 0 && <p>No orders yet. <Link to="/">Browse the shop</Link></p>}
      <ul className="orders">
        {orders?.map((order) => (
          <li key={order.id}>
            <Link to={`/orders/${order.id}`}>
              <span className="thumbs">{order.units.slice(0, 3).map((u) => <Art key={u.id} name={u.art} />)}</span>
              <span><strong>{[...new Set(order.units.map((u) => u.title))].join(', ')}</strong><span className="muted">{order.id}, placed {day(order.placedAt)}</span></span>
              <span className={`status s-${order.status}`}>{orderStatus[order.status]}</span>
              <span className="money">{rupees(order.paidPaise)}</span>
            </Link>
          </li>
        ))}
      </ul>
    </div>
  )
}

export function OrderPage() {
  const { id = '' } = useParams()
  const [order, setOrder] = useState<Order | null>(null)
  const [error, setError] = useState('')
  const load = useCallback(() => { api<Order>(`/orders/${encodeURIComponent(id)}`).then(setOrder, (e) => setError(messageOf(e))) }, [id])
  useEffect(load, [load])

  // A refund confirmed in the chat should show up here without a reload.
  useEffect(() => {
    window.addEventListener('shopnest:refund', load)
    return () => window.removeEventListener('shopnest:refund', load)
  }, [load])

  async function change(path: string) {
    setError('')
    try { setOrder(await api<Order>(`/orders/${id}${path}`, {})) } catch (e) { setError(messageOf(e)) }
  }

  if (!order) return <div className="page">{error ? <p className="error" role="alert">{error}</p> : <p className="muted">Loading</p>}</div>
  const steps: [string, string | null][] = order.status === 'CANCELLED'
    ? [['Placed', order.placedAt], ['Cancelled', order.cancelledAt]]
    : [['Placed', order.placedAt], ['Shipped', order.shippedAt], ['Delivered', order.deliveredAt]]
  return (
    <div className="page">
      <p><Link to="/orders">My orders</Link></p>
      <div className="row between">
        <h1>{order.id}</h1>
        <span className={`status s-${order.status}`}>{orderStatus[order.status]}</span>
      </div>
      <ol className="steps">{steps.map(([name, at]) => <li key={name} className={at ? 'done' : ''}><strong>{name}</strong><span>{at ? day(at) : 'Not yet'}</span></li>)}</ol>
      {error && <p className="error" role="alert">{error}</p>}
      <ul className="lines">{order.units.map((u) => <UnitLine key={u.id} unit={u} onActivate={() => change(`/units/${u.id}/activate`)} delivered={order.status === 'DELIVERED'} />)}</ul>
      <dl className="totals">
        <div><dt>Items</dt><dd>{rupees(order.grossPaise)}</dd></div>
        {order.discountPaise > 0 && <div><dt>Coupon</dt><dd>−{rupees(order.discountPaise)}</dd></div>}
        <div><dt>Shipping</dt><dd>{order.freightPaise ? rupees(order.freightPaise) : 'Free'}</dd></div>
        <div className="total"><dt>Paid</dt><dd>{rupees(order.paidPaise)}</dd></div>
      </dl>
      <div className="row">
        {order.status === 'PENDING_PAYMENT' && <button className="button" onClick={() => change('/pay')}>Pay now</button>}
        {order.status === 'PAID' && <button className="button quiet" onClick={() => change('/cancel')}>Cancel order</button>}
        <button className="button quiet" onClick={() => openChat({ type: 'STATUS', orderId: order.id })}>Get help with this order</button>
        {(order.status === 'DELIVERED' || order.status === 'CANCELLED') && <button className="button" onClick={() => openChat({ type: 'REFUND', orderId: order.id })}>Ask for a refund</button>}
      </div>
      {order.refunds.length > 0 && <section><h2>Refunds</h2><div className="stack">{order.refunds.map((r) => <RefundCard key={r.id} initial={r} onChange={load} />)}</div></section>}
    </div>
  )
}

const returnText = { OPEN: 'Waiting for a warehouse check', VERIFIED: 'Confirmed by the warehouse', REJECTED: 'Warehouse check did not confirm the claim' }

function UnitLine({ unit, delivered, onActivate }: { unit: Unit; delivered: boolean; onActivate: () => void }) {
  return (
    <li>
      <Art name={unit.art} />
      <div>
        <strong>{unit.title}</strong>
        {unit.returnState && <span className="muted">{returnText[unit.returnState]}</span>}
        {unit.activatedAt && <span className="muted">Licence activated {day(unit.activatedAt)}</span>}
        {unit.refundedPaise > 0 && <span className="muted">{rupees(unit.refundedPaise)} already refunded</span>}
      </div>
      {unit.skuClass === 'DIGITAL' && delivered && !unit.activatedAt && unit.refundedPaise + unit.heldPaise === 0 && <button className="link" onClick={onActivate}>Activate licence</button>}
      <span className="money">{rupees(unit.netPaise)}</span>
    </li>
  )
}
