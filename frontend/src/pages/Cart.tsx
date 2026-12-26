import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { api, messageOf } from '../api'
import { Art } from '../Art'
import { rupees } from '../format'
import { useStore } from '../store'
import type { Order, Totals } from '../types'
import { Stepper, useProducts } from './Shop'

export function CartPage() {
  const { me, cart, setQuantity, clearCart } = useStore()
  const { products } = useProducts()
  const navigate = useNavigate()
  const [coupon, setCoupon] = useState('')
  const [applied, setApplied] = useState('')
  const [totals, setTotals] = useState<Totals | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  // One key per checkout: a double click or a retry after a lost reply finds the same order.
  const key = useRef(crypto.randomUUID())

  useEffect(() => {
    if (!me || cart.length === 0) return
    let current = true
    api<Totals>('/cart/price', { items: cart, coupon: applied }).then(
      (t) => current && (setTotals(t), setError('')),
      (e) => current && (setError(messageOf(e)), setApplied('')),
    )
    return () => { current = false }
  }, [me, cart, applied])

  if (cart.length === 0) {
    return <div className="page empty"><h1>Your cart is empty</h1><Link className="button" to="/">Browse the shop</Link></div>
  }

  async function placeOrder(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    setBusy(true)
    setError('')
    try {
      const order = await api<Order>('/orders', {
        items: cart, coupon: applied, shipTo: form.get('shipTo'), note: form.get('note') || null, key: key.current,
      })
      clearCart()
      navigate(`/orders/${order.id}`)
    } catch (e) {
      setError(messageOf(e))
      setBusy(false)
    }
  }

  return (
    <div className="page split">
      <section>
        <h1>Cart</h1>
        <ul className="lines">
          {cart.map((line) => {
            const product = products?.find((p) => p.id === line.productId)
            return product && (
              <li key={line.productId}>
                <Art name={product.art} />
                <div><strong>{product.title}</strong><span className="muted">{rupees(product.pricePaise)} each</span></div>
                <Stepper label={product.title} value={line.quantity} onChange={(n) => setQuantity(line.productId, n)} />
              </li>
            )
          })}
        </ul>
      </section>
      <aside className="panel">
        {!me ? (
          <><h2>Checkout</h2><p>Sign in to see your total and place the order.</p><Link className="button" to="/login" state={{ from: '/cart' }}>Sign in</Link></>
        ) : (
          <>
            <h2>Checkout</h2>
            <form className="inline" onSubmit={(e) => { e.preventDefault(); setApplied(coupon.trim()) }}>
              <label>Coupon<input value={coupon} onChange={(e) => setCoupon(e.target.value)} autoComplete="off" /></label>
              <button className="button quiet">Apply</button>
            </form>
            {totals && (
              <dl className="totals">
                <div><dt>Items</dt><dd>{rupees(totals.grossPaise)}</dd></div>
                {totals.discountPaise > 0 && <div><dt>Coupon {totals.coupon}</dt><dd>−{rupees(totals.discountPaise)}</dd></div>}
                <div><dt>Shipping</dt><dd>{totals.freightPaise ? rupees(totals.freightPaise) : 'Free'}</dd></div>
                <div className="total"><dt>Total</dt><dd>{rupees(totals.paidPaise)}</dd></div>
              </dl>
            )}
            <form className="stack" onSubmit={placeOrder}>
              <label>Delivery address<textarea name="shipTo" required maxLength={300} rows={2} autoComplete="street-address" /></label>
              <label>Note for the courier (optional)<textarea name="note" maxLength={500} rows={2} /></label>
              {error && <p className="error" role="alert">{error}</p>}
              <button className="button" disabled={busy || !totals}>{busy ? 'Placing order' : `Pay ${totals ? rupees(totals.paidPaise) : ''}`}</button>
              <p className="muted small">This is a pretend payment. No card is needed.</p>
            </form>
          </>
        )}
      </aside>
    </div>
  )
}
