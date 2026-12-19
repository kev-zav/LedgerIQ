import { useAccounts } from '../queries'
import { Bar, Card, Empty, ErrorText, Loading, Page, Pill, Stat, accountLabel, money, shortDate } from '../ui'

export default function Credit() {
  const { data: accounts, isLoading, error } = useAccounts()
  if (isLoading) return <Loading />
  if (!accounts) return <Page title="Credit"><ErrorText error={error} /></Page>

  const cards = accounts.filter((a) => a.type === 'CREDIT')
  const limit = cards.reduce((s, c) => s + (c.creditLimit ?? 0), 0)
  const used = cards.reduce((s, c) => s + Math.max(c.currentBalance ?? 0, 0), 0)
  const util = limit > 0 ? (used / limit) * 100 : 0
  const now = Date.now()
  const daysSince = (d?: string) => (d ? Math.floor((now - new Date(d + 'T12:00:00').getTime()) / 86_400_000) : undefined)

  return (
    <Page title="Credit" subtitle="Every card, used or not">
      {cards.length === 0 ? (
        <Empty>No credit cards connected yet.</Empty>
      ) : (
        <>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(220px,1fr))] gap-3">
            <Stat label="Total credit line" value={money(limit, { whole: true })} note={`${cards.length} cards`} />
            <Stat label="Used" value={money(used)} />
            <Stat label="Utilization" value={`${util.toFixed(1)}%`} note={util > 30 ? 'Above 30% can lower your score' : 'Under 30%'} tone={util > 30 ? 'warn' : 'pos'} />
          </div>
          <Card title="Cards">
            <div className="overflow-x-auto">
              <table className="w-full min-w-[640px] border-separate border-spacing-0">
                <thead>
                  <tr className="text-left text-xs text-muted">
                    <th scope="col" className="w-[30%] border-b border-line pb-2 font-normal">Card</th>
                    <th scope="col" className="w-[30%] border-b border-line pb-2 font-normal">Utilization</th>
                    <th scope="col" className="w-[14%] border-b border-line pb-2 text-right font-normal">Balance</th>
                    <th scope="col" className="w-[13%] border-b border-line pb-2 text-right font-normal">Limit</th>
                    <th scope="col" className="w-[13%] border-b border-line pb-2 text-right font-normal">Due</th>
                  </tr>
                </thead>
                <tbody>
                  {cards.map((c) => {
                    const u = c.creditLimit ? (Math.max(c.currentBalance ?? 0, 0) / c.creditLimit) * 100 : 0
                    const idle = daysSince(c.lastActivityDate)
                    return (
                      <tr key={c.id}>
                        <th scope="row" className="border-b border-line py-3 text-left font-normal">
                          <div>{accountLabel(c)}</div>
                          <div className="mt-1 flex flex-wrap gap-1.5">
                            {c.card?.apr !== undefined && <span className="text-xs text-muted">{c.card.apr}% APR</span>}
                            {(idle === undefined || idle > 90) && <Pill tone="warn">{idle === undefined ? 'No activity seen' : `Idle ${idle} days`}</Pill>}
                          </div>
                        </th>
                        <td className="border-b border-line py-3 pr-6">
                          <div className="flex items-center gap-3">
                            <div className="flex-1"><Bar value={u} max={100} tone={u > 30 ? 'warn' : 'accent'} /></div>
                            <span className="num w-12 text-right text-muted">{u.toFixed(0)}%</span>
                          </div>
                        </td>
                        <td className="num border-b border-line py-3 text-right">{money(c.currentBalance)}</td>
                        <td className="num border-b border-line py-3 text-right text-muted">{money(c.creditLimit, { whole: true })}</td>
                        <td className="num border-b border-line py-3 text-right text-muted">{shortDate(c.card?.dueDate)}</td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
            <p className="mt-4 text-xs text-muted">
              Issuers sometimes close cards that sit unused, which shrinks your total credit line. A small purchase every few months keeps them open.
            </p>
          </Card>
        </>
      )}
    </Page>
  )
}
