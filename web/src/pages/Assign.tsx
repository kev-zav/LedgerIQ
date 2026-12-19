import { useEffect, useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { get, post } from '../api'
import { useBudget, usePaychecks, useRefresh } from '../queries'
import type { MainEnvelope } from '../types'
import { Button, Card, Empty, ErrorText, Field, Input, Loading, Page, Pill, Select, dayDate, money, typeLabel } from '../ui'

export default function Assign() {
  const { data: budget, isLoading, error } = useBudget()
  const { data: paychecks } = usePaychecks()
  const [mainId, setMainId] = useState<number | null>(null)

  useEffect(() => {
    if (mainId === null && budget?.mains.length) setMainId(budget.mains[0].id)
  }, [budget, mainId])

  if (isLoading) return <Loading />
  if (!budget) return <Page title="Assign"><ErrorText error={error} /></Page>
  if (!budget.mains.length) {
    return (
      <Page title="Assign">
        <Empty>
          Set up a main envelope first: the account your paycheck lands in. <Link to="/envelopes" className="text-accent">Go to Envelopes</Link>
        </Empty>
      </Page>
    )
  }
  const main = budget.mains.find((m) => m.id === mainId) ?? budget.mains[0]
  const pay = paychecks?.[0]

  return (
    <Page title="Assign" subtitle="Give every dollar a job">
      {pay && (
        <Card>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <div className="text-xs text-muted">Latest paycheck · {dayDate(pay.depositDate)}</div>
              <div className="num mt-1 text-[22px] font-medium">{money(pay.netTotal)}</div>
            </div>
            <div className="flex flex-wrap gap-2">
              {pay.deposits.map((d) => (
                <Pill key={d.txnId}>
                  {d.accountName} {money(d.amount)}
                </Pill>
              ))}
            </div>
          </div>
        </Card>
      )}

      {budget.mains.length > 1 && (
        <div role="tablist" className="flex gap-2">
          {budget.mains.map((m) => (
            <button
              key={m.id}
              role="tab"
              type="button"
              aria-selected={m.id === main.id}
              onClick={() => setMainId(m.id)}
              className={`min-h-10 rounded-[10px] px-4 ${m.id === main.id ? 'bg-panel-2 text-fg' : 'text-muted hover:text-fg'}`}
            >
              {m.name} <span className="num ml-1 text-muted">{money(m.readyToAssign)}</span>
            </button>
          ))}
        </div>
      )}

      <AssignForm key={main.id} main={main} paycheckId={pay?.id} />
      <MoveMoney main={main} />
    </Page>
  )
}

function AssignForm({ main, paycheckId }: { main: MainEnvelope; paycheckId?: number }) {
  const refresh = useRefresh()
  const [amounts, setAmounts] = useState<Record<number, string>>({})
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [done, setDone] = useState(false)

  const total = useMemo(() => Object.values(amounts).reduce((s, v) => s + (parseFloat(v) || 0), 0), [amounts])
  const left = Math.round((main.readyToAssign - total) * 100) / 100

  async function sameAsLast() {
    const items = await get<{ envelopeId: number; amount: number }[]>(`/api/budget/last-assignment?mainEnvelopeId=${main.id}`)
    setAmounts(Object.fromEntries(items.map((i) => [i.envelopeId, i.amount.toFixed(2)])))
  }

  function fillTargets() {
    let remaining = main.readyToAssign
    const next: Record<number, string> = {}
    for (const e of main.envelopes) {
      if (remaining <= 0) break
      const give = Math.min(e.needed, remaining)
      if (give > 0) {
        next[e.id] = give.toFixed(2)
        remaining -= give
      }
    }
    setAmounts(next)
  }

  async function submit() {
    setBusy(true)
    setError(null)
    try {
      const items = Object.entries(amounts)
        .map(([id, v]) => ({ envelopeId: Number(id), amount: Math.round((parseFloat(v) || 0) * 100) / 100 }))
        .filter((i) => i.amount !== 0)
      await post('/api/budget/assign', { mainEnvelopeId: main.id, items, paycheckId })
      setAmounts({})
      setDone(true)
      refresh()
    } catch (e) {
      setError(e)
    } finally {
      setBusy(false)
    }
  }

  return (
    <Card>
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <div className="text-xs text-muted">{main.name} · ready to assign</div>
          <div className={`num mt-1 text-[34px] font-medium tracking-[-0.02em] ${left < 0 ? 'text-neg' : ''}`}>{money(left)}</div>
          <div className="num text-xs text-muted">
            Balance {money(main.accountBalance)} · in envelopes {money(main.envelopesTotal + total)}
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          <Button onClick={sameAsLast}>Same as last time</Button>
          <Button onClick={fillTargets}>Fill targets</Button>
          <Button variant="ghost" onClick={() => setAmounts({})}>
            Clear
          </Button>
        </div>
      </div>

      {main.envelopes.length === 0 ? (
        <div className="mt-6">
          <Empty>
            No envelopes in {main.name} yet. <Link to="/envelopes" className="text-accent">Create some</Link>.
          </Empty>
        </div>
      ) : (
        <div className="mt-6 overflow-x-auto">
          <table className="w-full min-w-[560px] border-separate border-spacing-0">
            <thead>
              <tr className="text-left text-xs text-muted">
                <th scope="col" className="border-b border-line pb-2 font-normal">Envelope</th>
                <th scope="col" className="border-b border-line pb-2 text-right font-normal">Balance</th>
                <th scope="col" className="border-b border-line pb-2 text-right font-normal">Needs</th>
                <th scope="col" className="w-[150px] border-b border-line pb-2 text-right font-normal">Assign</th>
              </tr>
            </thead>
            <tbody>
              {main.envelopes.map((e) => (
                <tr key={e.id}>
                  <td className="border-b border-line py-2.5">
                    <div>{e.name}</div>
                    <div className="text-xs text-muted">{typeLabel(e.type)}</div>
                  </td>
                  <td className={`num border-b border-line py-2.5 text-right ${e.balance < 0 ? 'text-neg' : ''}`}>{money(e.balance)}</td>
                  <td className="num border-b border-line py-2.5 text-right text-muted">{e.needed > 0 ? money(e.needed) : '—'}</td>
                  <td className="border-b border-line py-2 pl-3">
                    <Input
                      inputMode="decimal"
                      aria-label={`Assign to ${e.name}`}
                      placeholder="0.00"
                      className="num text-right"
                      value={amounts[e.id] ?? ''}
                      onChange={(ev) => setAmounts({ ...amounts, [e.id]: ev.target.value.replace(/[^0-9.-]/g, '') })}
                    />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <div className="mt-5 flex flex-wrap items-center justify-between gap-3">
        <div className="text-muted">{done && total === 0 ? 'Assigned. Nice.' : `Assigning ${money(total)}`}</div>
        <Button variant="primary" disabled={busy || total === 0 || left < -0.004} onClick={submit}>
          {busy ? 'Saving…' : 'Assign'}
        </Button>
      </div>
      <ErrorText error={error} />
    </Card>
  )
}

function MoveMoney({ main }: { main: MainEnvelope }) {
  const refresh = useRefresh()
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const [amount, setAmount] = useState('')
  const [error, setError] = useState<unknown>(null)

  async function move() {
    setError(null)
    try {
      await post('/api/budget/move', { fromEnvelopeId: Number(from), toEnvelopeId: Number(to), amount: parseFloat(amount) })
      setAmount('')
      refresh()
    } catch (e) {
      setError(e)
    }
  }

  if (main.envelopes.length < 2) return null
  return (
    <Card title="Move money between envelopes">
      <div className="grid grid-cols-[repeat(auto-fit,minmax(160px,1fr))] items-end gap-3">
        <Field label="From">
          <Select value={from} onChange={(e) => setFrom(e.target.value)}>
            <option value="">Choose…</option>
            {main.envelopes.map((e) => (
              <option key={e.id} value={e.id}>
                {e.name} ({money(e.balance)})
              </option>
            ))}
          </Select>
        </Field>
        <Field label="To">
          <Select value={to} onChange={(e) => setTo(e.target.value)}>
            <option value="">Choose…</option>
            {main.envelopes.map((e) => (
              <option key={e.id} value={e.id}>
                {e.name} ({money(e.balance)})
              </option>
            ))}
          </Select>
        </Field>
        <Field label="Amount">
          <Input inputMode="decimal" className="num" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="0.00" />
        </Field>
        <Button onClick={move} disabled={!from || !to || !(parseFloat(amount) > 0)}>
          Move
        </Button>
      </div>
      <div className="mt-3">
        <ErrorText error={error} />
      </div>
    </Card>
  )
}
