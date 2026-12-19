import { useState } from 'react'
import { patch, post } from '../api'
import { useAccounts, useBudget, useRefresh } from '../queries'
import type { Account, Envelope, MainEnvelope } from '../types'
import {
  Bar, Button, Card, ENVELOPE_TYPES, Empty, ErrorText, Field, Input, Loading, Modal, Page, Pill, Select, accountLabel, money, shortDate, typeLabel,
} from '../ui'

export default function Envelopes() {
  const { data: budget, isLoading, error } = useBudget()
  const { data: accounts = [] } = useAccounts()
  const [addMain, setAddMain] = useState(false)
  const [editing, setEditing] = useState<{ main: MainEnvelope; envelope?: Envelope } | null>(null)

  if (isLoading) return <Loading />
  if (!budget) return <Page title="Envelopes"><ErrorText error={error} /></Page>

  return (
    <Page title="Envelopes" subtitle="Main envelopes are the accounts your paycheck lands in" actions={<Button onClick={() => setAddMain(true)}>Add main envelope</Button>}>
      {budget.mains.length === 0 && (
        <Empty>Start by adding a main envelope: pick the checking account your paycheck goes to (Wintrust).</Empty>
      )}

      {budget.mains.map((m) => (
        <Card
          key={m.id}
          title={
            <span className="flex flex-wrap items-baseline gap-x-3">
              {m.name}
              <span className="num text-[13px] font-normal text-muted">
                {m.accountName} · {money(m.accountBalance)}
              </span>
            </span>
          }
          action={<Button onClick={() => setEditing({ main: m })}>New envelope</Button>}
        >
          <div className="mb-4 flex flex-wrap gap-2">
            <Pill tone={m.readyToAssign < -0.004 ? 'neg' : m.readyToAssign > 0.004 ? 'warn' : 'pos'}>Ready to assign {money(m.readyToAssign)}</Pill>
          </div>
          {m.envelopes.length === 0 ? (
            <p className="text-muted">No envelopes yet.</p>
          ) : (
            <ul className="flex flex-col">
              {m.envelopes.map((e) => (
                <li key={e.id} className="border-b border-line py-3 last:border-0">
                  <button type="button" className="w-full text-left" onClick={() => setEditing({ main: m, envelope: e })} aria-label={`Edit ${e.name}`}>
                    <div className="flex flex-wrap items-baseline justify-between gap-2">
                      <span className="flex items-center gap-2">
                        {e.name}
                        <span className="text-xs text-muted">{typeLabel(e.type)}</span>
                      </span>
                      <span className={`num ${e.balance < 0 ? 'text-neg' : ''}`}>{money(e.balance)}</span>
                    </div>
                    <div className="mt-2 flex items-center gap-3">
                      <div className="flex-1">
                        <EnvelopeBar e={e} />
                      </div>
                      <span className="num w-[170px] shrink-0 text-right text-xs text-muted">{targetText(e)}</span>
                    </div>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </Card>
      ))}

      {addMain && <AddMain accounts={accounts} mains={budget.mains} onClose={() => setAddMain(false)} />}
      {editing && <EnvelopeEditor main={editing.main} envelope={editing.envelope} mains={budget.mains} accounts={accounts} onClose={() => setEditing(null)} />}
    </Page>
  )
}

/** By-date goals show progress to the goal; everything else shows how much of this month's money is left. */
function EnvelopeBar({ e }: { e: Envelope }) {
  if (e.targetType === 'BY_DATE' && e.targetAmount) {
    return <Bar value={e.balance} max={e.targetAmount} tone={e.needed === 0 ? 'pos' : 'accent'} />
  }
  if (e.balance < 0) return <Bar value={1} max={1} tone="neg" />
  const available = e.balance + e.spentThisMonth
  const share = available > 0 ? e.balance / available : 0
  return <Bar value={e.balance} max={available > 0 ? available : 1} tone={available > 0 && share < 0.15 ? 'warn' : 'accent'} />
}

function targetText(e: Envelope) {
  if (!e.targetAmount || e.targetType === 'NONE') return 'No target'
  if (e.targetType === 'MONTHLY') return e.needed > 0 ? `${money(e.needed)} more this month` : `${money(e.targetAmount)}/mo funded`
  if (e.targetType === 'PER_PAYCHECK') return `${money(e.targetAmount)} each paycheck`
  return e.needed > 0 ? `${money(e.needed)} to go by ${shortDate(e.targetDate)}` : 'Goal reached'
}

function AddMain({ accounts, mains, onClose }: { accounts: Account[]; mains: MainEnvelope[]; onClose: () => void }) {
  const refresh = useRefresh()
  const options = accounts.filter((a) => a.type === 'DEPOSITORY' && !mains.some((m) => m.accountId === a.id))
  const [accountId, setAccountId] = useState(options[0]?.id ? String(options[0].id) : '')
  const [name, setName] = useState('')
  const [error, setError] = useState<unknown>(null)

  async function save() {
    try {
      await post('/api/budget/mains', { accountId: Number(accountId), name })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title="Add main envelope" onClose={onClose}>
      {options.length === 0 ? (
        <p className="text-muted">Every bank account is already a main envelope, or none are connected yet.</p>
      ) : (
        <div className="flex flex-col gap-4">
          <Field label="Account">
            <Select value={accountId} onChange={(e) => setAccountId(e.target.value)}>
              {options.map((a) => (
                <option key={a.id} value={a.id}>
                  {accountLabel(a)} · {money(a.currentBalance)}
                </option>
              ))}
            </Select>
          </Field>
          <Field label="Name" hint="Optional. Defaults to the account name.">
            <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Wintrust" />
          </Field>
          <ErrorText error={error} />
          <Button variant="primary" onClick={save} disabled={!accountId}>
            Add
          </Button>
        </div>
      )}
    </Modal>
  )
}

function EnvelopeEditor({ main, envelope, mains, accounts, onClose }: {
  main: MainEnvelope; envelope?: Envelope; mains: MainEnvelope[]; accounts: Account[]; onClose: () => void
}) {
  const refresh = useRefresh()
  const [name, setName] = useState(envelope?.name ?? '')
  const [type, setType] = useState<string>(envelope?.type ?? 'SPENDING')
  const [targetType, setTargetType] = useState<string>(envelope?.targetType ?? 'MONTHLY')
  const [targetAmount, setTargetAmount] = useState(envelope?.targetAmount?.toString() ?? '')
  const [targetDate, setTargetDate] = useState(envelope?.targetDate ?? '')
  const [cardId, setCardId] = useState(envelope?.linkedCardAccountId?.toString() ?? '')
  const [destId, setDestId] = useState(envelope?.destinationAccountId?.toString() ?? '')
  const [mainId, setMainId] = useState(String(main.id))
  const [moveTo, setMoveTo] = useState('')
  const [error, setError] = useState<unknown>(null)
  const cards = accounts.filter((a) => a.type === 'CREDIT')
  const siblings = main.envelopes.filter((e) => e.id !== envelope?.id)

  async function save() {
    setError(null)
    const body = {
      mainEnvelopeId: Number(mainId),
      name,
      type,
      targetType,
      targetAmount: targetType === 'NONE' || !targetAmount ? null : parseFloat(targetAmount),
      targetDate: targetType === 'BY_DATE' ? targetDate : null,
      linkedCardAccountId: type === 'CARD_PAYMENT' && cardId ? Number(cardId) : null,
      destinationAccountId: type === 'OUTBOUND' && destId ? Number(destId) : null,
    }
    try {
      if (envelope) await patch(`/api/budget/envelopes/${envelope.id}`, body)
      else await post('/api/budget/envelopes', body)
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  async function archive() {
    if (!envelope) return
    try {
      await post(`/api/budget/envelopes/${envelope.id}/archive`, { moveBalanceTo: moveTo ? Number(moveTo) : null })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={envelope ? `Edit ${envelope.name}` : `New envelope in ${main.name}`} onClose={onClose}>
      <div className="flex flex-col gap-4">
        <Field label="Name">
          <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Groceries" autoFocus />
        </Field>
        <Field label="Type" hint={ENVELOPE_TYPES.find((t) => t.value === type)?.hint}>
          <Select value={type} onChange={(e) => setType(e.target.value)}>
            {ENVELOPE_TYPES.map((t) => (
              <option key={t.value} value={t.value}>{t.label}</option>
            ))}
          </Select>
        </Field>
        {type === 'CARD_PAYMENT' && (
          <Field label="Card" hint="Purchases on this card move money into this envelope automatically.">
            <Select value={cardId} onChange={(e) => setCardId(e.target.value)}>
              <option value="">Choose a card…</option>
              {cards.map((c) => (
                <option key={c.id} value={c.id}>{accountLabel(c)}</option>
              ))}
            </Select>
          </Field>
        )}
        {type === 'OUTBOUND' && (
          <Field label="Goes to" hint="Optional. Where this money ends up.">
            <Select value={destId} onChange={(e) => setDestId(e.target.value)}>
              <option value="">Not specified</option>
              {accounts.filter((a) => a.type !== 'CREDIT').map((a) => (
                <option key={a.id} value={a.id}>{accountLabel(a)}</option>
              ))}
            </Select>
          </Field>
        )}
        <div className="grid grid-cols-2 gap-3">
          <Field label="Target">
            <Select value={targetType} onChange={(e) => setTargetType(e.target.value)}>
              <option value="NONE">No target</option>
              <option value="MONTHLY">Each month</option>
              <option value="PER_PAYCHECK">Each paycheck</option>
              <option value="BY_DATE">By a date</option>
            </Select>
          </Field>
          {targetType !== 'NONE' && (
            <Field label="Amount">
              <Input inputMode="decimal" className="num" value={targetAmount} onChange={(e) => setTargetAmount(e.target.value)} placeholder="0.00" />
            </Field>
          )}
        </div>
        {targetType === 'BY_DATE' && (
          <Field label="Date">
            <Input type="date" value={targetDate} onChange={(e) => setTargetDate(e.target.value)} />
          </Field>
        )}
        {envelope && mains.length > 1 && (
          <Field label="Belongs to">
            <Select value={mainId} onChange={(e) => setMainId(e.target.value)}>
              {mains.map((m) => (
                <option key={m.id} value={m.id}>{m.name}</option>
              ))}
            </Select>
          </Field>
        )}
        <ErrorText error={error} />
        <Button variant="primary" onClick={save} disabled={!name.trim()}>
          {envelope ? 'Save' : 'Create envelope'}
        </Button>

        {envelope && (
          <div className="mt-2 flex flex-col gap-3 border-t border-line pt-4">
            <div className="text-xs text-muted">
              Archive keeps its history.{' '}
              {envelope.balance !== 0 && `It holds ${money(envelope.balance)}; choose where that goes.`}
            </div>
            {envelope.balance !== 0 && (
              <Select value={moveTo} onChange={(e) => setMoveTo(e.target.value)} aria-label="Move remaining balance to">
                <option value="">Back to Ready to Assign</option>
                {siblings.map((s) => (
                  <option key={s.id} value={s.id}>{s.name}</option>
                ))}
              </Select>
            )}
            <Button variant="danger" onClick={archive}>
              Archive envelope
            </Button>
          </div>
        )}
      </div>
    </Modal>
  )
}
