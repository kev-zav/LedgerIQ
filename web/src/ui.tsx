import { type ReactNode, useEffect } from 'react'

// ------------------------------------------------------------------ formatting

const usd = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD' })
const usd0 = new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 })

export function money(v: number | undefined | null, opts: { sign?: boolean; whole?: boolean } = {}) {
  if (v === undefined || v === null) return '—'
  const s = (opts.whole ? usd0 : usd).format(Math.abs(v))
  if (v < 0) return `−${s}`
  return opts.sign && v > 0 ? `+${s}` : s
}

export function shortDate(iso?: string) {
  if (!iso) return '—'
  const d = new Date(iso.length === 10 ? iso + 'T12:00:00' : iso)
  return d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' })
}

export function dayDate(iso?: string) {
  if (!iso) return '—'
  const d = new Date(iso + 'T12:00:00')
  return d.toLocaleDateString('en-US', { weekday: 'short', month: 'short', day: 'numeric' })
}

export const accountLabel = (a: { displayName?: string; name: string; mask?: string }) =>
  (a.displayName || a.name) + (a.mask ? ` ··${a.mask}` : '')

export const today = () => {
  const d = new Date()
  return new Date(d.getTime() - d.getTimezoneOffset() * 60000).toISOString().slice(0, 10)
}

// ------------------------------------------------------------------ layout pieces

export function Page({ title, subtitle, actions, children }: { title: string; subtitle?: ReactNode; actions?: ReactNode; children: ReactNode }) {
  return (
    <div className="mx-auto flex w-full max-w-[1180px] flex-col gap-5 px-5 pb-28 pt-8 md:px-10 md:pb-12">
      <header className="flex flex-wrap items-end justify-between gap-3">
        <div>
          {subtitle && <div className="text-[13px] text-muted">{subtitle}</div>}
          <h1 className="mt-1 text-[28px] font-medium tracking-[-0.02em]">{title}</h1>
        </div>
        {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
      </header>
      {children}
    </div>
  )
}

export function Card({ title, action, children, className = '' }: { title?: ReactNode; action?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={`min-w-0 rounded-[14px] border border-line bg-panel p-5 ${className}`}>
      {(title || action) && (
        <div className="mb-4 flex items-baseline justify-between gap-3">
          {title && <h2 className="text-[15px] font-medium">{title}</h2>}
          {action}
        </div>
      )}
      {children}
    </section>
  )
}

export function Stat({ label, value, note, tone }: { label: string; value: ReactNode; note?: ReactNode; tone?: 'pos' | 'warn' | 'neg' }) {
  const toneClass = tone === 'pos' ? 'text-pos' : tone === 'warn' ? 'text-warn' : tone === 'neg' ? 'text-neg' : 'text-muted'
  return (
    <div className="min-w-0 rounded-[14px] border border-line bg-panel px-5 py-[18px]">
      <div className="text-xs text-muted">{label}</div>
      <div className="num mt-2 truncate text-[26px] font-medium tracking-[-0.02em]">{value}</div>
      {note && <div className={`num mt-1.5 text-xs ${toneClass}`}>{note}</div>}
    </div>
  )
}

export function Bar({ value, max, tone = 'accent' }: { value: number; max: number; tone?: 'accent' | 'pos' | 'warn' | 'neg' }) {
  const pct = max > 0 ? Math.max(0, Math.min(100, (value / max) * 100)) : 0
  const color = { accent: 'bg-accent', pos: 'bg-pos', warn: 'bg-warn', neg: 'bg-neg' }[tone]
  return (
    <div className="h-1.5 w-full rounded-full bg-[#1f1f24]" role="presentation">
      <div className={`h-1.5 rounded-full ${color}`} style={{ width: `${pct}%` }} />
    </div>
  )
}

export function Pill({ children, tone = 'muted' }: { children: ReactNode; tone?: 'muted' | 'pos' | 'warn' | 'neg' | 'accent' }) {
  const t = {
    muted: 'border-line-2 text-muted',
    pos: 'border-pos/30 text-pos',
    warn: 'border-warn/30 text-warn',
    neg: 'border-neg/30 text-neg',
    accent: 'border-accent/30 text-accent',
  }[tone]
  return <span className={`inline-flex items-center whitespace-nowrap rounded-full border px-2 py-0.5 text-[11px] ${t}`}>{children}</span>
}

// ------------------------------------------------------------------ controls

type BtnProps = React.ButtonHTMLAttributes<HTMLButtonElement> & { variant?: 'primary' | 'secondary' | 'ghost' | 'danger' }

export function Button({ variant = 'secondary', className = '', ...rest }: BtnProps) {
  const v = {
    primary: 'bg-accent text-accent-ink font-medium hover:brightness-110',
    secondary: 'border border-line-2 bg-transparent hover:bg-panel-2',
    ghost: 'bg-transparent text-muted hover:text-fg',
    danger: 'border border-neg/40 text-neg hover:bg-neg/10',
  }[variant]
  return (
    <button
      type="button"
      {...rest}
      className={`inline-flex min-h-10 items-center justify-center gap-2 rounded-[10px] px-4 transition disabled:cursor-not-allowed disabled:opacity-50 ${v} ${className}`}
    />
  )
}

export function Field({ label, hint, children }: { label: string; hint?: ReactNode; children: ReactNode }) {
  return (
    <label className="flex min-w-0 flex-col gap-1.5">
      <span className="text-xs text-muted">{label}</span>
      {children}
      {hint && <span className="text-xs text-muted">{hint}</span>}
    </label>
  )
}

const inputClass =
  'min-h-10 w-full rounded-[10px] border border-line-2 bg-panel-2 px-3 outline-none placeholder:text-muted/70 focus:border-accent'

export function Input(props: React.InputHTMLAttributes<HTMLInputElement>) {
  return <input {...props} className={`${inputClass} ${props.className ?? ''}`} />
}

export function Select(props: React.SelectHTMLAttributes<HTMLSelectElement>) {
  return <select {...props} className={`${inputClass} ${props.className ?? ''}`} />
}

export function ErrorText({ error }: { error: unknown }) {
  if (!error) return null
  return <p className="text-[13px] text-neg">{error instanceof Error ? error.message : String(error)}</p>
}

export function Empty({ children }: { children: ReactNode }) {
  return <div className="rounded-[14px] border border-dashed border-line-2 px-5 py-8 text-center text-muted">{children}</div>
}

export function Loading() {
  return <div className="px-10 py-16 text-muted">Loading…</div>
}

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose()
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])
  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center bg-black/60 p-0 md:items-center md:p-6" onClick={onClose}>
      <div
        role="dialog"
        aria-modal="true"
        aria-label={title}
        className="max-h-[90vh] w-full max-w-lg overflow-y-auto rounded-t-[18px] border border-line bg-panel p-6 md:rounded-[18px]"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="mb-5 flex items-center justify-between">
          <h2 className="text-[17px] font-medium">{title}</h2>
          <button type="button" aria-label="Close" onClick={onClose} className="min-h-10 min-w-10 rounded-lg text-muted hover:text-fg">
            ✕
          </button>
        </div>
        {children}
      </div>
    </div>
  )
}

export const ENVELOPE_TYPES: { value: string; label: string; hint: string }[] = [
  { value: 'SPENDING', label: 'Spending', hint: 'Groceries, gas, fun' },
  { value: 'BILL', label: 'Bill', hint: 'Rent, phone, subscriptions' },
  { value: 'CARD_PAYMENT', label: 'Card payment', hint: 'Holds money for a credit card' },
  { value: 'LOAN_PAYMENT', label: 'Loan payment', hint: 'Student loans' },
  { value: 'OUTBOUND', label: 'Outbound', hint: 'Money leaving to savings or investments' },
]

export const typeLabel = (t: string) => ENVELOPE_TYPES.find((x) => x.value === t)?.label ?? t
