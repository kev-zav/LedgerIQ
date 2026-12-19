import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Bar as RBar, BarChart, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { get } from '../api'
import { Bar, Card, Empty, ErrorText, Field, Loading, Page, Select, Stat, money } from '../ui'

interface Report {
  months: { month: string; income: number; spending: number; debt: number; saved: number; left: number }[]
  envelopes: { envelopeId: number; name: string; type: string; thisMonth: number; average: number }[]
  merchants: { name: string; total: number; count: number }[]
  savingsRate?: number
}

const monthLabel = (m: string) => new Date(m + '-15T12:00:00').toLocaleDateString('en-US', { month: 'short' })

export default function Reports() {
  const [months, setMonths] = useState(6)
  const { data: r, isLoading, error } = useQuery({ queryKey: ['reports', months], queryFn: () => get<Report>(`/api/reports?months=${months}`) })

  if (isLoading) return <Loading />
  if (!r) return <Page title="Reports"><ErrorText error={error} /></Page>
  const full = r.months.slice(0, -1)
  const avg = (k: 'income' | 'spending') => (full.length ? full.reduce((s, m) => s + m[k], 0) / full.length : 0)
  const maxEnv = Math.max(1, ...r.envelopes.map((e) => Math.max(e.thisMonth, e.average)))
  const empty = r.months.every((m) => m.income === 0 && m.spending === 0)

  return (
    <Page
      title="Reports"
      actions={
        <Field label="Range">
          <Select value={months} onChange={(e) => setMonths(Number(e.target.value))}>
            <option value={3}>3 months</option>
            <option value={6}>6 months</option>
            <option value={12}>12 months</option>
          </Select>
        </Field>
      }
    >
      {empty ? (
        <Empty>Reports fill in as paychecks arrive and transactions get envelopes.</Empty>
      ) : (
        <>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(200px,1fr))] gap-3">
            <Stat label="Average income" value={money(avg('income'), { whole: true })} note="per full month" />
            <Stat label="Average spending" value={money(avg('spending'), { whole: true })} note="Spending + bills" />
            <Stat
              label="Savings rate"
              value={r.savingsRate !== undefined ? `${r.savingsRate}%` : '—'}
              note="Income left after spending and loan payments"
              tone={r.savingsRate !== undefined && r.savingsRate >= 20 ? 'pos' : undefined}
            />
          </div>

          <Card title="Income and spending">
            <div className="h-[280px]">
              <ResponsiveContainer>
                <BarChart data={r.months} margin={{ top: 8, right: 8, left: 8, bottom: 0 }} barGap={4}>
                  <XAxis dataKey="month" tickFormatter={monthLabel} stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} />
                  <YAxis stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} width={64} tickFormatter={(v) => money(Number(v), { whole: true })} />
                  <Tooltip
                    cursor={{ fill: '#ffffff08' }}
                    contentStyle={{ background: '#18181c', border: '1px solid #2a2a31', borderRadius: 10 }}
                    labelFormatter={(l) => new Date(String(l) + '-15T12:00:00').toLocaleDateString('en-US', { month: 'long', year: 'numeric' })}
                    formatter={(v, name) => [money(Number(v)), String(name)]}
                  />
                  <Legend wrapperStyle={{ fontSize: 12, color: '#8b8b94' }} iconType="circle" iconSize={8} />
                  <RBar dataKey="income" name="Income" fill="#5bd69a" radius={[4, 4, 0, 0]} maxBarSize={28} />
                  <RBar dataKey="spending" name="Spending" fill="#9ba8ff" radius={[4, 4, 0, 0]} maxBarSize={28} />
                  <RBar dataKey="debt" name="Loan payments" fill="#f2b45a" radius={[4, 4, 0, 0]} maxBarSize={28} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          </Card>

          <div className="grid grid-cols-[repeat(auto-fit,minmax(320px,1fr))] gap-3">
            <Card title="By envelope" action={<span className="text-xs text-muted">This month vs. monthly average</span>}>
              {r.envelopes.length === 0 ? (
                <p className="text-muted">No spending envelopes yet.</p>
              ) : (
                <ul className="flex flex-col gap-4">
                  {r.envelopes.map((e) => (
                    <li key={e.envelopeId}>
                      <div className="flex justify-between gap-2">
                        <span className="truncate">{e.name}</span>
                        <span className="num shrink-0">
                          {money(e.thisMonth)} <span className="text-muted">/ avg {money(e.average, { whole: true })}</span>
                        </span>
                      </div>
                      <div className="mt-2"><Bar value={e.thisMonth} max={maxEnv} tone={e.average > 0 && e.thisMonth > e.average * 1.2 ? 'warn' : 'accent'} /></div>
                    </li>
                  ))}
                </ul>
              )}
            </Card>

            <Card title="Top merchants" action={<span className="text-xs text-muted">Last 90 days</span>}>
              {r.merchants.length === 0 ? (
                <p className="text-muted">Nothing yet.</p>
              ) : (
                <ul className="flex flex-col">
                  {r.merchants.map((m) => (
                    <li key={m.name} className="flex justify-between gap-3 border-b border-line py-2.5 last:border-0">
                      <span className="min-w-0 truncate">{m.name}</span>
                      <span className="num shrink-0">
                        {money(m.total)} <span className="text-xs text-muted">· {m.count}×</span>
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </Card>
          </div>
        </>
      )}
    </Page>
  )
}
