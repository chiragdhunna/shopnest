import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, messageOf } from '../api'
import { Art } from '../Art'
import { rupees } from '../format'
import { useStore } from '../store'
import type { Product } from '../types'

export function useProducts() {
  const [products, setProducts] = useState<Product[] | null>(null)
  const [error, setError] = useState('')
  useEffect(() => {
    api<Product[]>('/products').then(setProducts, (e) => setError(messageOf(e)))
  }, [])
  return { products, error }
}

export function ShopPage() {
  const { products, error } = useProducts()
  const [category, setCategory] = useState('All')
  const categories = ['All', ...new Set(products?.map((p) => p.category))]
  const shown = products?.filter((p) => category === 'All' || p.category === category)
  return (
    <div className="page">
      <section className="hero">
        <h1>Good things for the house, and the walk out of it.</h1>
        <p>Free shipping from ₹999. Thirty days to change your mind.</p>
      </section>
      <div className="filters" role="group" aria-label="Category">
        {categories.map((c) => (
          <button key={c} aria-pressed={c === category} onClick={() => setCategory(c)}>{c}</button>
        ))}
      </div>
      {error && <p className="error" role="alert">{error}</p>}
      <ul className="grid">{shown?.map((p) => <ProductTile key={p.id} product={p} />)}</ul>
    </div>
  )
}

function ProductTile({ product }: { product: Product }) {
  const { cart, setQuantity } = useStore()
  const quantity = cart.find((l) => l.productId === product.id)?.quantity ?? 0
  return (
    <li className="tile">
      <Art name={product.art} />
      <div className="tile-head">
        <h2>{product.title}</h2>
        <span className="money">{rupees(product.pricePaise)}</span>
      </div>
      <p>{product.description}</p>
      {product.stock === 0 ? (
        <span className="muted">Sold out</span>
      ) : quantity === 0 ? (
        <button className="button" onClick={() => setQuantity(product.id, 1)}>Add to cart</button>
      ) : (
        <div className="row">
          <Stepper label={product.title} value={quantity} onChange={(n) => setQuantity(product.id, n)} />
          <Link to="/cart">Go to cart</Link>
        </div>
      )}
    </li>
  )
}

export function Stepper({ label, value, onChange }: { label: string; value: number; onChange: (n: number) => void }) {
  return (
    <div className="stepper" role="group" aria-label={`Quantity of ${label}`}>
      <button aria-label="One less" onClick={() => onChange(value - 1)}>−</button>
      <span aria-live="polite">{value}</span>
      <button aria-label="One more" disabled={value >= 20} onClick={() => onChange(value + 1)}>+</button>
    </div>
  )
}
