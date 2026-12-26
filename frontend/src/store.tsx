import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import { api, remember } from './api'
import type { Me } from './types'

export interface CartLine {
  productId: number
  quantity: number
}

interface Store {
  me: Me | null
  ready: boolean
  signIn: (email: string, password: string) => Promise<void>
  signOut: () => Promise<void>
  cart: CartLine[]
  setQuantity: (productId: number, quantity: number) => void
  clearCart: () => void
}

const Context = createContext<Store | null>(null)
const CART_KEY = 'shopnest-cart'

function savedCart(): CartLine[] {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(CART_KEY) ?? '[]')
    return Array.isArray(value)
      ? value.filter((l): l is CartLine => Number.isInteger(l?.productId) && Number.isInteger(l?.quantity) && l.quantity > 0)
      : []
  } catch {
    return []
  }
}

export function StoreProvider({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null)
  const [ready, setReady] = useState(false)
  const [cart, setCart] = useState<CartLine[]>(savedCart)

  useEffect(() => {
    api<Me>('/me')
      .then((user) => {
        remember('customer', user)
        setMe(user)
      })
      .catch(() => undefined)
      .finally(() => setReady(true))
  }, [])

  useEffect(() => localStorage.setItem(CART_KEY, JSON.stringify(cart)), [cart])

  const signIn = useCallback(async (email: string, password: string) => {
    const user = await api<Me>('/login', { email, password })
    remember('customer', user)
    setMe(user)
  }, [])

  const signOut = useCallback(async () => {
    await api('/logout', {}).catch(() => undefined)
    remember('customer', null)
    setMe(null)
  }, [])

  const setQuantity = useCallback((productId: number, quantity: number) => {
    setCart((lines) => {
      const rest = lines.filter((l) => l.productId !== productId)
      return quantity > 0 ? [...rest, { productId, quantity }].sort((a, b) => a.productId - b.productId) : rest
    })
  }, [])

  const clearCart = useCallback(() => setCart([]), [])
  const value = useMemo(
    () => ({ me, ready, signIn, signOut, cart, setQuantity, clearCart }),
    [me, ready, signIn, signOut, cart, setQuantity, clearCart],
  )
  return <Context value={value}>{children}</Context>
}

export function useStore(): Store {
  const store = useContext(Context)
  if (!store) throw new Error('useStore needs StoreProvider')
  return store
}
