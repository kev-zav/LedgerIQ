import { Navigate, NavLink, Route, Routes, useLocation } from 'react-router-dom'
import { auth } from './api'
import Login from './pages/Login'
import Overview from './pages/Overview'
import Assign from './pages/Assign'
import Envelopes from './pages/Envelopes'
import Transactions from './pages/Transactions'
import Accounts from './pages/Accounts'
import Forecast from './pages/Forecast'
import Credit from './pages/Credit'
import Loans from './pages/Loans'
import Settings from './pages/Settings'
import OAuthReturn from './pages/OAuthReturn'
import Goals from './pages/Goals'
import Reports from './pages/Reports'

const NAV = [
  { to: '/', label: 'Overview', mobile: true },
  { to: '/assign', label: 'Assign', mobile: true },
  { to: '/envelopes', label: 'Envelopes', mobile: true },
  { to: '/transactions', label: 'Transactions', mobile: true },
  { to: '/goals', label: 'Goals' },
  { to: '/forecast', label: 'Forecast' },
  { to: '/reports', label: 'Reports' },
  { to: '/credit', label: 'Credit' },
  { to: '/loans', label: 'Student loans' },
  { to: '/accounts', label: 'Accounts' },
  { to: '/settings', label: 'Settings' },
]

export default function App() {
  const location = useLocation()
  if (location.pathname === '/login') return <Login />
  if (!auth.token) return <Navigate to="/login" replace />

  return (
    <div className="flex min-h-screen">
      <nav aria-label="Main" className="sticky top-0 hidden h-screen w-[232px] shrink-0 flex-col gap-0.5 border-r border-line px-3.5 py-6 md:flex">
        <div className="flex items-center gap-2.5 px-2.5 pb-6 pt-1">
          <span aria-hidden="true" className="h-[22px] w-[22px] rounded-[7px] bg-accent" />
          <span className="text-[15px] font-semibold tracking-[-0.01em]">LedgerIQ</span>
        </div>
        {NAV.map((n) => (
          <NavLink
            key={n.to}
            to={n.to}
            end={n.to === '/'}
            className={({ isActive }) =>
              `rounded-lg px-3 py-2.5 transition ${isActive ? 'bg-panel-2 text-fg' : 'text-muted hover:text-fg'}`
            }
          >
            {n.label}
          </NavLink>
        ))}
      </nav>

      <main className="min-w-0 flex-1">
        <Routes>
          <Route path="/" element={<Overview />} />
          <Route path="/assign" element={<Assign />} />
          <Route path="/envelopes" element={<Envelopes />} />
          <Route path="/transactions" element={<Transactions />} />
          <Route path="/accounts" element={<Accounts />} />
          <Route path="/goals" element={<Goals />} />
          <Route path="/reports" element={<Reports />} />
          <Route path="/forecast" element={<Forecast />} />
          <Route path="/credit" element={<Credit />} />
          <Route path="/loans" element={<Loans />} />
          <Route path="/settings" element={<Settings />} />
          <Route path="/oauth" element={<OAuthReturn />} />
          <Route path="/more" element={<More />} />
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </main>

      <nav
        aria-label="Main"
        className="fixed inset-x-0 bottom-0 z-40 flex justify-around border-t border-line bg-bg/95 px-2 pb-[max(env(safe-area-inset-bottom),8px)] pt-2 backdrop-blur md:hidden"
      >
        {[...NAV.filter((n) => n.mobile), { to: '/more', label: 'More' }].map((n) => (
          <NavLink
            key={n.to}
            to={n.to}
            end={n.to === '/'}
            className={({ isActive }) =>
              `flex min-h-11 min-w-11 items-center justify-center rounded-lg px-2 text-[12px] ${isActive ? 'text-fg' : 'text-muted'}`
            }
          >
            {n.label}
          </NavLink>
        ))}
      </nav>
    </div>
  )
}

/** Phone-only list of every screen, since the bottom bar fits five. */
function More() {
  return (
    <div className="flex flex-col px-5 pb-28 pt-8">
      <h1 className="mb-4 text-[28px] font-medium tracking-[-0.02em]">More</h1>
      {NAV.filter((n) => !n.mobile).map((n) => (
        <NavLink key={n.to} to={n.to} className="flex min-h-12 items-center justify-between border-b border-line text-[15px]">
          {n.label}
          <span aria-hidden="true" className="text-muted">›</span>
        </NavLink>
      ))}
    </div>
  )
}
