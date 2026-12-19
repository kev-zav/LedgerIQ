import { Link } from 'react-router-dom'
import { Area, AreaChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { useMutation } from '@tanstack/react-query'
import { post } from '../api'
import { useDashboard, useRefresh } from '../queries'
import { Bar, Card, Empty, ErrorText, Loading, Page, Pill, Stat, dayDate, money, shortDate } from '../ui'

export default function Overview() {
  const { data: d, error, isLoading } = useDashboard()
  const refresh = useRefresh()
  const dismiss = useMutation({ mutationFn: (id: number) => post(`/api/alerts/${id}/dismiss`), onSuccess: refresh })

  if (isLoading) return <Loading />
  if (!d) return <Page title="Overview"><ErrorText error={error} /></Page>

  const ready = d.mains.reduce((s, m) => s + m.readyToAssign, 0)
  const spending = d.mains.flatMap((m) => m.envelopes).filter((e) => e.type === 'SPENDING' || e.type === 'BILL')
  const noAccounts = d.assets === 0 && d.liabilities === 0

  return (
    <Page
      title="Overview"
      subtitle={new Date().toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric' })}
      actions={<Link to="/assign" className="inline-flex min-h-10 items-center rounded-[10px] bg-accent px-4 font-medium text-accent-ink">Assign money</Link>}
    >
      {noAccounts && (
        <Empty>
          Nothing here yet. <Link to="/accounts" className="text-accent">Connect your accounts</Link> to get started.
        </Empty>
      )}

      {d.alerts.length > 0 && (
        <div className="flex flex-col gap-2">
          {d.alerts.slice(0, 4).map((a) => (
            <div
              key={a.id}
              className={`flex items-center justify-between gap-3 rounded-[12px] border px-4 py-3 ${a.severity === 'CRITICAL' ? 'border-neg/40' : a.severity === 'WARN' ? 'border-warn/30' : 'border-line-2'}`}
            >
              <span className="min-w-0">{a.message}</span>
              <button type="button" className="min-h-9 shrink-0 rounded-lg px-2 text-xs text-muted hover:text-fg" onClick={() => dismiss.mutate(a.id)}>
                Dismiss
              </button>
            </div>
          ))}
        </div>
      )}

      <div className="grid grid-cols-[repeat(auto-fit,minmax(220px,1fr))] gap-3">
        <Stat
          label="Net worth"
          value={money(d.netWorth)}
          note={d.netWorthChange30d !== undefined ? `${money(d.netWorthChange30d, { sign: true })} in 30 days` : 'History starts tonight'}
          tone={d.netWorthChange30d !== undefined && d.netWorthChange30d >= 0 ? 'pos' : undefined}
        />
        <Stat
          label="Ready to assign"
          value={money(ready)}
          note={ready > 0.004 ? 'Give these dollars a job' : ready < -0.004 ? 'Assigned more than you have' : 'Every dollar has a job'}
          tone={ready < -0.004 ? 'neg' : ready > 0.004 ? 'warn' : undefined}
        />
        <Stat
          label={`${d.forecast.accountName ?? 'Checking'} low point`}
          value={money(d.forecast.low?.balance)}
          note={d.forecast.low ? `${shortDate(d.forecast.low.date)} · floor ${money(d.forecast.floor, { whole: true })}` : 'Add a main envelope to forecast'}
          tone={d.forecast.belowFloor ? 'neg' : undefined}
        />
        <Stat
          label="Student loans"
          value={money(d.loans.totalBalance)}
          note={d.loans.loans.length ? `${money(d.loans.monthlyPayment)} due ${shortDate(d.loans.nextDueDate)} · ${money(d.loans.dailyInterest)}/day` : 'Add your loans'}
        />
      </div>

      {d.uncategorizedCount > 0 && (
        <Link to="/transactions?uncategorized=1" className="flex items-center justify-between rounded-[12px] border border-accent/30 px-4 py-3 hover:bg-panel">
          <span>
            {d.uncategorizedCount} transaction{d.uncategorizedCount === 1 ? '' : 's'} need an envelope
          </span>
          <span className="text-accent">Sort them →</span>
        </Link>
      )}

      <div className="flex flex-wrap gap-3">
        <Card title="Net worth" action={<span className="text-xs text-muted">Last 6 months</span>} className="min-w-[300px] flex-[2_1_480px]">
          {d.netWorthSeries.length >= 2 ? (
            <div className="h-[260px]">
              <ResponsiveContainer>
                <AreaChart data={d.netWorthSeries} margin={{ top: 8, right: 4, left: 4, bottom: 0 }}>
                  <XAxis dataKey="date" tickFormatter={shortDate} stroke="#8b8b94" tickLine={false} axisLine={false} fontSize={12} minTickGap={40} />
                  <YAxis hide domain={['auto', 'auto']} />
                  <Tooltip
                    contentStyle={{ background: '#18181c', border: '1px solid #2a2a31', borderRadius: 10 }}
                    labelFormatter={(l) => shortDate(String(l))}
                    formatter={(v) => [money(Number(v)), 'Net worth']}
                  />
                  <Area type="monotone" dataKey="value" stroke="#9ba8ff" strokeWidth={2} fill="#9ba8ff" fillOpacity={0.08} />
                </AreaChart>
              </ResponsiveContainer>
            </div>
          ) : (
            <p className="py-16 text-center text-muted">A snapshot is taken every night. The chart fills in from there.</p>
          )}
        </Card>

        <Card title="Coming up" className="min-w-[280px] flex-[1_1_300px]">
          {d.upcoming.length === 0 ? (
            <p className="text-muted">Nothing expected in the next two weeks.</p>
          ) : (
            <ul className="flex flex-col">
              {d.upcoming.slice(0, 7).map((e, i) => (
                <li key={i} className="flex justify-between gap-3 border-b border-line py-2.5 last:border-0">
                  <div className="min-w-0">
                    <div className="truncate">{e.label}</div>
                    <div className="mt-0.5 text-xs text-muted">{dayDate(e.date)}</div>
                  </div>
                  <div className={`num shrink-0 ${e.amount > 0 ? 'text-pos' : ''}`}>{money(e.amount, { sign: true })}</div>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </div>

      <div className="grid grid-cols-[repeat(auto-fit,minmax(300px,1fr))] gap-3">
        <Card title="Envelopes" action={<Link to="/envelopes" className="text-xs text-accent">View all</Link>}>
          {spending.length === 0 ? (
            <p className="text-muted">No envelopes yet.</p>
          ) : (
            <div className="flex flex-col gap-3.5">
              {spending.slice(0, 5).map((e) => {
                const total = e.balance + e.spentThisMonth
                const tone = e.balance < 0 ? 'neg' : total > 0 && e.balance / total < 0.15 ? 'warn' : 'accent'
                return (
                  <div key={e.id}>
                    <div className="flex justify-between gap-2">
                      <span className="truncate">{e.name}</span>
                      <span className={`num shrink-0 ${e.balance < 0 ? 'text-neg' : 'text-muted'}`}>{money(e.balance)} left</span>
                    </div>
                    <div className="mt-2">
                      <Bar value={Math.max(e.balance, 0)} max={total > 0 ? total : 1} tone={tone} />
                    </div>
                  </div>
                )
              })}
            </div>
          )}
        </Card>

        <Card title="Cash flow" action={<Link to="/forecast" className="text-xs text-accent">Forecast</Link>}>
          <div className="flex items-start gap-2.5">
            <span aria-hidden="true" className={`mt-1.5 h-2 w-2 shrink-0 rounded-full ${d.forecast.belowFloor ? 'bg-neg' : 'bg-pos'}`} />
            <div>
              <div>
                {d.forecast.belowFloor
                  ? `${d.forecast.accountName} dips below your floor on ${shortDate(d.forecast.low?.date)}`
                  : `${d.forecast.accountName ?? 'Checking'} covers every known bill for 45 days`}
              </div>
              <div className="mt-1 text-xs text-muted">
                {d.forecast.belowFloor ? 'Move money in before then.' : 'No transfer needed right now.'}
              </div>
            </div>
          </div>
          {d.mains.map((m) => (
            <div key={m.id} className="mt-4 flex justify-between rounded-[10px] bg-panel-2 px-3.5 py-3">
              <span className="text-muted">{m.name}</span>
              <span className="num">{money(m.accountBalance)}</span>
            </div>
          ))}
        </Card>

        <Card title="Credit" action={<Link to="/credit" className="text-xs text-accent">Details</Link>}>
          <div className="num text-[26px] font-medium tracking-[-0.02em]">
            {d.credit.utilization !== undefined ? `${d.credit.utilization}%` : '—'}
          </div>
          <div className="num mt-1 text-xs text-muted">
            {money(d.credit.totalUsed, { whole: true })} used of {money(d.credit.totalLimit, { whole: true })} across {d.credit.cards} cards
          </div>
          <div className="mt-4">
            <Bar value={d.credit.totalUsed} max={d.credit.totalLimit} tone={(d.credit.utilization ?? 0) > 30 ? 'warn' : 'accent'} />
          </div>
          {(d.credit.utilization ?? 0) > 30 && (
            <div className="mt-3">
              <Pill tone="warn">Above 30%</Pill>
            </div>
          )}
        </Card>
      </div>
    </Page>
  )
}
