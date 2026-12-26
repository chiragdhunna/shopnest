import { Link, Navigate, NavLink, Outlet, Route, Routes, useLocation } from 'react-router-dom'
import { Chat } from './chat/Chat'
import { CartPage } from './pages/Cart'
import { LoginPage } from './pages/Login'
import { OrderPage, OrdersPage } from './pages/Orders'
import { ShopPage } from './pages/Shop'
import { StaffApp } from './staff/Staff'
import { StoreProvider, useStore } from './store'

export function App() {
  return (
    <Routes>
      <Route path="/staff" element={<StaffApp />} />
      <Route element={<StoreProvider><StoreLayout /></StoreProvider>}>
        <Route index element={<ShopPage />} />
        <Route path="cart" element={<CartPage />} />
        <Route path="login" element={<LoginPage />} />
        <Route path="orders" element={<SignedIn><OrdersPage /></SignedIn>} />
        <Route path="orders/:id" element={<SignedIn><OrderPage /></SignedIn>} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}

function SignedIn({ children }: { children: React.ReactNode }) {
  const { me, ready } = useStore()
  const { pathname } = useLocation()
  if (!ready) return <p className="page muted">Loading</p>
  return me ? children : <Navigate to="/login" replace state={{ from: pathname }} />
}

function StoreLayout() {
  const { me, cart, signOut } = useStore()
  const count = cart.reduce((sum, line) => sum + line.quantity, 0)
  return (
    <>
      <header className="topbar">
        <Link to="/" className="brand">ShopNest</Link>
        <nav aria-label="Main">
          <NavLink to="/" end>Shop</NavLink>
          <NavLink to="/orders">My orders</NavLink>
          <NavLink to="/cart">Cart{count > 0 && <span className="count">{count}</span>}</NavLink>
          {me ? <button className="link" onClick={signOut}>Sign out</button> : <NavLink to="/login">Sign in</NavLink>}
        </nav>
      </header>
      <main><Outlet /></main>
      <footer className="foot">
        <span>A demo store. Products, customers and payments are invented.</span>
        <Link to="/staff">Staff console</Link>
      </footer>
      {me && <Chat key={me.csrfToken} />}
    </>
  )
}
