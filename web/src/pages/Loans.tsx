import { useMemo, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { get, post } from '../api'
import { useLoans, useRefresh } from '../queries'
import type { Loan, Projection } from '../types'
import { Button, Card, Empty, ErrorText, Field, Input, Loading, Modal, Page, Stat, money, shortDate, today } from '../ui'

export default function Loans() {
  const { data: s, isLoading, error } = useLoans()
  const [extra, setExtra] = useState(0)
  const [editing, setEditing] = useState<Loan | 'new' | null>(null)
  const base = useQuery({ queryKey: ['projection', 0, s?.totalBalance], queryFn: () => get<Projection>('/api/loans/projection?extra=0'), enabled: !!s?.loans.length })
  const withExtra = useQuery({
    queryKey: ['projection', extra, s?.totalBalance],
    queryFn: () => get<Projection>(`/api/loans/projection?extra=${extra}`),
    enabled: !!s?.loans.length && extra > 0,
  })

  const chart = useMemo(() => {
    const a = base.data?.balanceByMonth ?? []
    const b = extra > 0 ? withExtra.data?.balanceByMonth ?? [] : []
    const n = Math.max(a.length, b.length)
    const start = new Date()
    return Array.from({ length: n }, (_, i) => {
      const d = new Date(start.getFullYear(), start.getMonth() + 1 + i, 1)
      return { month: `${d.toLocaleDateString('en-US', { month: 'short' })} '${String(d.getFullYear()).slice(2)}`, standard: a[i] ?? 0, extra: b.length ? b[i] ?? 0 : undefined }
    })
  }, [base.data, withExtra.data, extra])

  if (isLoading) return <Loading />
  if (!s) return <Page title="Student loans"><ErrorText error={error} /></Page>

  const saved = base.data && withExtra.data && extra > 0 ? base.data.totalInterest - withExtra.data.totalInterest : 0
  const monthsSooner = base.data && withExtra.data && extra > 0 ? base.data.months - withExtra.data.months : 0

  return (
    <Page title="Student loans" subtitle="Tracked from your servicer's numbers; interest adds up daily" actions={<Button onClick={() => setEditing('new')}>Add loan group</Button>}>
      {s.loans.length === 0 ? (
        <Empty>Add each loan group the way your servicer lists it (AA, AB, AC, AD…).</Empty>
      ) : (
        <>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(200px,1fr))] gap-3">
            <Stat label="Balance" value={money(s.totalBalance)} note={`${money(s.totalPrincipal)} principal + ${money(s.totalUnpaidInterest)} interest`} />
            <Stat label="Interest per day" value={money(s.dailyInterest)} />
            <Stat label="Monthly payment" value={money(s.monthlyPayment)} note={`Next due ${shortDate(s.nextDueDate)}`} />
            <Stat label="Paid off (standard)" value={base.data ? new Date(base.data.payoffDate + 'T12:00:00').toLocaleDateString('en-US', { month: 'short', year: 'numeric' }) : '—'} note={base.data ? `${money(base.data.totalInterest, { whole: true })} more interest` : undefined} />
          </div>

          <Card title="Loans">
            <div className="overflow-x-auto">
              <table className="w-full min-w-[640px] border-separate border-spacing-0">
                <thead>
                  <tr className="text-left text-xs text-muted">
                    <th scope="col" className="w-[22%] border-b border-line pb-2 font-normal">Group</th>
                    <th scope="col" className="w-[13%] border-b border-line pb-2 text-right font-normal">Rate</th>
                    <th scope="col" className="w-[17%] border-b border-line pb-2 text-right font-normal">Principal</th>
                    <th scope="col" className="w-[16%] border-b border-line pb-2 text-right font-normal">Interest</th>
                    <th scope="col" className="w-[17%] border-b border-line pb-2 text-right font-normal">Balance</th>
                    <th scope="col" className="w-[15%] border-b border-line pb-2 text-right font-normal">Payment</th>
                  </tr>
                </thead>
                <tbody>
                  {s.loans.map((l) => (
                    <tr key={l.id} className="cursor-pointer hover:bg-panel-2" onClick={() => setEditing(l)}>
                      <th scope="row" className="border-b border-line py-3 text-left font-normal">
                        <div>{l.servicer} {l.groupCode}</div>
                        <div className="text-xs text-muted">{l.loanType}</div>
                      </th>
                      <td className="num border-b border-line py-3 text-right">{(l.effectiveRate * 100).toFixed(2)}%</td>
                      <td className="num border-b border-line py-3 text-right">{money(l.principal)}</td>
                      <td className="num border-b border-line py-3 text-right text-muted">{money(l.unpaidInterest)}</td>
                      <td className="num border-b border-line py-3 text-right">{money(l.balance)}</td>
                      <td className="num border-b border-line py-3 text-right text-muted">{money(l.monthlyPayment)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </Card>

          <Card title="What if you paid extra?">
            <div className="flex flex-wrap items-center gap-4">
              <label htmlFor="extra" className="text-muted">Extra each month</label>
              <input id="extra" type="range" min={0} max={500} step={10} value={extra} onChange={(e) => setExtra(Number(e.target.value))} className="min-w-[200px] flex-1 accent-[#9ba8ff]" />
              <span className="num w-20 text-right text-[18px]">{money(extra, { whole: true })}</span>
            </div>
            {extra > 0 && withExtra.data && (
              <p className="mt-3">
                Paid off <span className="text-pos">{monthsSooner} months sooner</span>, saving about <span className="text-pos">{money(saved, { whole: true })}</span> in interest. Extra goes to the highest-rate loan first.
              </p>
            )}
            <div className="mt-4 h-[240px]">
              <ResponsiveContainer>
                <LineChart data={chart} margin={{ top: 8, right: 8, left: 8, bottom: 0 }}>
                  <XAxis dataKey="month" stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} minTickGap={40} />
                  <YAxis stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} width={64} tickFormatter={(v) => money(Number(v), { whole: true })} />
                  <Tooltip contentStyle={{ background: '#18181c', border: '1px solid #2a2a31', borderRadius: 10 }} formatter={(v, name) => [money(Number(v)), name === 'standard' ? 'Standard' : 'With extra']} />
                  <Line type="monotone" dataKey="standard" stroke="#8b8b94" strokeWidth={2} dot={false} />
                  {extra > 0 && <Line type="monotone" dataKey="extra" stroke="#5bd69a" strokeWidth={2} dot={false} />}
                </LineChart>
              </ResponsiveContainer>
            </div>
            <p className="mt-2 text-xs text-muted">Estimates. Your servicer's own figures are the final word.</p>
          </Card>
        </>
      )}
      {editing && <LoanEditor loan={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} />}
    </Page>
  )
}

function LoanEditor({ loan, onClose }: { loan?: Loan; onClose: () => void }) {
  const refresh = useRefresh()
  const [f, setF] = useState({
    servicer: loan?.servicer ?? 'CRI',
    groupCode: loan?.groupCode ?? '',
    loanType: loan?.loanType ?? 'DIRECT SUB',
    regulatoryRate: loan ? (loan.regulatoryRate * 100).toString() : '',
    effectiveRate: loan ? (loan.effectiveRate * 100).toString() : '',
    principal: loan?.principal.toString() ?? '',
    unpaidInterest: loan?.unpaidInterest.toString() ?? '',
    monthlyPayment: loan?.monthlyPayment.toString() ?? '',
    dueDay: loan?.dueDay.toString() ?? '26',
    asOf: today(),
  })
  const [error, setError] = useState<unknown>(null)
  const set = (k: keyof typeof f) => (e: React.ChangeEvent<HTMLInputElement>) => setF({ ...f, [k]: e.target.value })

  async function save() {
    try {
      await post('/api/loans', {
        ...f,
        regulatoryRate: parseFloat(f.regulatoryRate) || parseFloat(f.effectiveRate),
        effectiveRate: parseFloat(f.effectiveRate),
        principal: parseFloat(f.principal),
        unpaidInterest: parseFloat(f.unpaidInterest) || 0,
        monthlyPayment: parseFloat(f.monthlyPayment),
        dueDay: parseInt(f.dueDay, 10),
      })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={loan ? `Update ${loan.servicer} ${loan.groupCode}` : 'Add loan group'} onClose={onClose}>
      <div className="grid grid-cols-2 gap-3">
        <Field label="Servicer"><Input value={f.servicer} onChange={set('servicer')} /></Field>
        <Field label="Group"><Input value={f.groupCode} onChange={set('groupCode')} placeholder="AA" /></Field>
        <Field label="Loan type"><Input value={f.loanType} onChange={set('loanType')} /></Field>
        <Field label="Due day of month"><Input inputMode="numeric" value={f.dueDay} onChange={set('dueDay')} /></Field>
        <Field label="Effective rate %"><Input inputMode="decimal" className="num" value={f.effectiveRate} onChange={set('effectiveRate')} placeholder="5.53" /></Field>
        <Field label="Regulatory rate %"><Input inputMode="decimal" className="num" value={f.regulatoryRate} onChange={set('regulatoryRate')} placeholder="6.53" /></Field>
        <Field label="Principal"><Input inputMode="decimal" className="num" value={f.principal} onChange={set('principal')} /></Field>
        <Field label="Unpaid interest"><Input inputMode="decimal" className="num" value={f.unpaidInterest} onChange={set('unpaidInterest')} /></Field>
        <Field label="Monthly payment"><Input inputMode="decimal" className="num" value={f.monthlyPayment} onChange={set('monthlyPayment')} /></Field>
        <Field label="Figures as of"><Input type="date" value={f.asOf} onChange={set('asOf')} /></Field>
      </div>
      <p className="mt-3 text-xs text-muted">Copy these from your servicer's site. Use "as of" for the date the site shows interest through.</p>
      <div className="mt-4 flex flex-col gap-3">
        <ErrorText error={error} />
        <Button variant="primary" onClick={save} disabled={!f.groupCode || !f.effectiveRate || !f.principal || !f.monthlyPayment}>Save</Button>
      </div>
    </Modal>
  )
}
