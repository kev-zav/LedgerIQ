import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Area, AreaChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { get } from '../api'
import { useBudget, useRecurring } from '../queries'
import type { Forecast as ForecastT } from '../types'
import { Card, Empty, ErrorText, Field, Loading, Page, Pill, Select, Stat, dayDate, money, shortDate } from '../ui'

export default function Forecast() {
  const { data: budget } = useBudget()
  const [accountId, setAccountId] = useState('')
  const [days, setDays] = useState(60)
  const { data: f, isLoading, error } = useQuery({
    queryKey: ['forecast', accountId, days],
    queryFn: () => get<ForecastT>(`/api/forecast?days=${days}${accountId ? `&accountId=${accountId}` : ''}`),
  })
  const { data: recurring = [] } = useRecurring()

  return (
    <Page title="Cash-flow forecast" subtitle="Your checking balance, day by day, from paychecks and known bills">
      <div className="flex flex-wrap gap-3">
        <div className="min-w-[200px]">
          <Field label="Account">
            <Select value={accountId} onChange={(e) => setAccountId(e.target.value)}>
              <option value="">Primary ({budget?.mains[0]?.name ?? 'checking'})</option>
              {budget?.mains.map((m) => (
                <option key={m.id} value={m.accountId}>{m.name}</option>
              ))}
            </Select>
          </Field>
        </div>
        <div className="min-w-[140px]">
          <Field label="Range">
            <Select value={days} onChange={(e) => setDays(Number(e.target.value))}>
              <option value={30}>30 days</option>
              <option value={60}>60 days</option>
              <option value={90}>90 days</option>
            </Select>
          </Field>
        </div>
      </div>

      {isLoading ? (
        <Loading />
      ) : !f ? (
        <ErrorText error={error} />
      ) : !f.accountId ? (
        <Empty>Add a main envelope (your checking account) to see a forecast.</Empty>
      ) : (
        <>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(220px,1fr))] gap-3">
            <Stat label="Today" value={money(f.points[0]?.balance)} />
            <Stat label="Lowest point" value={money(f.low?.balance)} note={f.low ? dayDate(f.low.date) : undefined} tone={f.belowFloor ? 'neg' : undefined} />
            <Stat label="Your floor" value={money(f.floor)} note={f.belowFloor ? 'Projected to dip below' : 'Stays above'} tone={f.belowFloor ? 'neg' : 'pos'} />
          </div>

          <Card title={f.accountName}>
            <div className="h-[280px]">
              <ResponsiveContainer>
                <AreaChart data={f.points} margin={{ top: 8, right: 8, left: 8, bottom: 0 }}>
                  <XAxis dataKey="date" tickFormatter={shortDate} stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} minTickGap={36} />
                  <YAxis stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} width={64} tickFormatter={(v) => money(Number(v), { whole: true })} />
                  <Tooltip
                    contentStyle={{ background: '#18181c', border: '1px solid #2a2a31', borderRadius: 10 }}
                    labelFormatter={(l) => dayDate(String(l))}
                    formatter={(v) => [money(Number(v)), 'Balance']}
                  />
                  <ReferenceLine y={f.floor} stroke="#f2b45a" strokeDasharray="4 4" />
                  <Area type="stepAfter" dataKey="balance" stroke="#9ba8ff" strokeWidth={2} fill="#9ba8ff" fillOpacity={0.08} />
                </AreaChart>
              </ResponsiveContainer>
            </div>
            <div className="mt-2 flex items-center gap-2 text-xs text-muted">
              <span aria-hidden="true" className="inline-block w-5 border-t border-dashed border-warn" /> Floor (change it in Settings)
            </div>
          </Card>

          <Card title="What's expected">
            {f.events.length === 0 ? (
              <p className="text-muted">No paychecks or bills detected yet. They appear after a few months of history.</p>
            ) : (
              <ul className="flex flex-col">
                {f.events.map((e, i) => (
                  <li key={i} className="flex justify-between gap-3 border-b border-line py-2.5 last:border-0">
                    <span className="flex gap-3">
                      <span className="num w-[110px] text-muted">{dayDate(e.date)}</span>
                      <span>{e.label}</span>
                    </span>
                    <span className={`num ${e.amount > 0 ? 'text-pos' : ''}`}>{money(e.amount, { sign: true })}</span>
                  </li>
                ))}
              </ul>
            )}
          </Card>
        </>
      )}

      <Card title="Recurring">
        {recurring.length === 0 ? (
          <p className="text-muted">Detected each night from the last six months of transactions.</p>
        ) : (
          <ul className="flex flex-col">
            {recurring.map((r) => (
              <li key={r.id} className="flex flex-wrap items-center justify-between gap-3 border-b border-line py-2.5 last:border-0">
                <span className="flex flex-wrap items-center gap-2">
                  {r.name}
                  <span className="text-xs text-muted">{r.frequency.toLowerCase()} · {r.accountName}</span>
                  {r.status === 'MISSED' && <Pill tone="warn">Didn't show up</Pill>}
                  {r.status === 'IGNORED' && <Pill>Ignored</Pill>}
                </span>
                <span className="flex items-center gap-4">
                  <span className="text-xs text-muted">next {shortDate(r.nextExpected)}</span>
                  <span className={`num ${r.amount > 0 ? 'text-pos' : ''}`}>{money(r.amount, { sign: true })}</span>
                </span>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </Page>
  )
}
