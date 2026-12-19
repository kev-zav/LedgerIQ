import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { get, patch, post } from '../api'
import { useRefresh } from '../queries'
import { Bar, Button, Card, Empty, ErrorText, Field, Input, Loading, Modal, Page, Pill, Select, money } from '../ui'

interface Goal {
  id: number
  name: string
  accountId: number
  targetAmount: number
  targetDate?: string
  allocated: number
  remaining: number
  percent: number
  monthlyNeeded: number
  onPace?: boolean
  sortOrder: number
}
interface Slice { accountId: number; accountName: string; balance: number; allocated: number; unallocated: number }
interface Goals { accounts: Slice[]; goals: Goal[] }

const monthYear = (iso?: string) => (iso ? new Date(iso + 'T12:00:00').toLocaleDateString('en-US', { month: 'short', year: 'numeric' }) : '')

export default function GoalsPage() {
  const { data, isLoading, error } = useQuery({ queryKey: ['goals'], queryFn: () => get<Goals>('/api/goals') })
  const [editing, setEditing] = useState<Goal | 'new' | null>(null)
  const [moving, setMoving] = useState<Goal | null>(null)

  if (isLoading) return <Loading />
  if (!data) return <Page title="Goals"><ErrorText error={error} /></Page>
  const withGoals = data.accounts.filter((a) => data.goals.some((g) => g.accountId === a.accountId))

  return (
    <Page title="Goals" subtitle="Split a savings account into what it's for" actions={<Button variant="primary" onClick={() => setEditing('new')}>New goal</Button>}>
      {data.goals.length === 0 && <Empty>Create a goal like "Emergency fund, $10,000 by Dec 2027" and set aside part of Apple Savings for it.</Empty>}

      {withGoals.map((a) => (
        <Card key={a.accountId} title={a.accountName} action={<span className="num text-muted">{money(a.balance)}</span>}>
          <div className="mb-5 flex flex-wrap gap-2">
            <Pill>{money(a.allocated)} set aside</Pill>
            <Pill tone={a.unallocated < 0 ? 'neg' : 'accent'}>{money(a.unallocated)} not assigned to a goal</Pill>
          </div>
          {a.unallocated < 0 && (
            <p className="mb-4 text-[13px] text-neg">The balance dropped below what's set aside. Take some money back from a goal.</p>
          )}
          <ul className="flex flex-col gap-5">
            {data.goals.filter((g) => g.accountId === a.accountId).map((g) => (
              <li key={g.id}>
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <button type="button" className="text-left hover:text-accent" onClick={() => setEditing(g)}>{g.name}</button>
                  <span className="num">
                    {money(g.allocated)} <span className="text-muted">of {money(g.targetAmount, { whole: true })}</span>
                  </span>
                </div>
                <div className="mt-2"><Bar value={g.allocated} max={g.targetAmount} tone={g.percent >= 100 ? 'pos' : 'accent'} /></div>
                <div className="mt-2 flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
                  <span className="flex flex-wrap items-center gap-2">
                    {g.percent}%
                    {g.targetDate && g.remaining > 0 && <span>· {money(g.monthlyNeeded)}/mo to reach it by {monthYear(g.targetDate)}</span>}
                    {g.onPace === true && g.remaining > 0 && <Pill tone="pos">On pace</Pill>}
                    {g.onPace === false && <Pill tone="warn">Behind</Pill>}
                    {g.remaining <= 0 && <Pill tone="pos">Reached</Pill>}
                  </span>
                  <button type="button" className="min-h-9 rounded-lg px-2 text-accent" onClick={() => setMoving(g)}>Add or take back</button>
                </div>
              </li>
            ))}
          </ul>
        </Card>
      ))}

      {editing && <GoalEditor goal={editing === 'new' ? undefined : editing} accounts={data.accounts} onClose={() => setEditing(null)} />}
      {moving && <Allocate goal={moving} free={data.accounts.find((a) => a.accountId === moving.accountId)?.unallocated ?? 0} onClose={() => setMoving(null)} />}
    </Page>
  )
}

function GoalEditor({ goal, accounts, onClose }: { goal?: Goal; accounts: Slice[]; onClose: () => void }) {
  const refresh = useRefresh()
  const [name, setName] = useState(goal?.name ?? '')
  const [target, setTarget] = useState(goal?.targetAmount.toString() ?? '')
  const [date, setDate] = useState(goal?.targetDate ?? '')
  const [accountId, setAccountId] = useState(String(goal?.accountId ?? accounts[0]?.accountId ?? ''))
  const [error, setError] = useState<unknown>(null)

  async function save() {
    try {
      const body = { name, targetAmount: parseFloat(target), targetDate: date || null, accountId: Number(accountId) }
      if (goal) await patch(`/api/goals/${goal.id}`, body)
      else await post('/api/goals', body)
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={goal ? `Edit ${goal.name}` : 'New goal'} onClose={onClose}>
      <div className="flex flex-col gap-4">
        <Field label="Name"><Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Emergency fund" autoFocus /></Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label="Target"><Input inputMode="decimal" className="num" value={target} onChange={(e) => setTarget(e.target.value)} placeholder="10000" /></Field>
          <Field label="By (optional)"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field>
        </div>
        {!goal && (
          <Field label="Kept in">
            <Select value={accountId} onChange={(e) => setAccountId(e.target.value)}>
              {accounts.map((a) => <option key={a.accountId} value={a.accountId}>{a.accountName} · {money(a.balance)}</option>)}
            </Select>
          </Field>
        )}
        <ErrorText error={error} />
        <Button variant="primary" onClick={save} disabled={!name.trim() || !(parseFloat(target) > 0)}>{goal ? 'Save' : 'Create goal'}</Button>
        {goal && (
          <Button variant="danger" onClick={async () => { await post(`/api/goals/${goal.id}/archive`); refresh(); onClose() }}>
            Archive goal (its money becomes unassigned)
          </Button>
        )}
      </div>
    </Modal>
  )
}

function Allocate({ goal, free, onClose }: { goal: Goal; free: number; onClose: () => void }) {
  const refresh = useRefresh()
  const [amount, setAmount] = useState('')
  const [error, setError] = useState<unknown>(null)

  async function go(sign: 1 | -1) {
    try {
      await post(`/api/goals/${goal.id}/allocate`, { amount: sign * parseFloat(amount) })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={goal.name} onClose={onClose}>
      <div className="flex flex-col gap-4">
        <p className="text-muted">{money(free)} in this account isn't set aside yet. {money(goal.allocated)} is in this goal.</p>
        <Field label="Amount"><Input inputMode="decimal" className="num" value={amount} onChange={(e) => setAmount(e.target.value)} autoFocus placeholder="0.00" /></Field>
        <div className="grid grid-cols-2 gap-3">
          <Button onClick={() => go(-1)} disabled={!(parseFloat(amount) > 0)}>Take back</Button>
          <Button variant="primary" onClick={() => go(1)} disabled={!(parseFloat(amount) > 0)}>Set aside</Button>
        </div>
        {free > 0 && <Button variant="ghost" onClick={() => setAmount(free.toFixed(2))}>Use all {money(free)}</Button>}
        <ErrorText error={error} />
      </div>
    </Modal>
  )
}
