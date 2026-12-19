import { useRef, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { api, get, patch, post, put } from '../api'
import { PlaidLauncher, startLink } from '../plaid'
import { useAccounts, useInstitutions, useRefresh } from '../queries'
import type { Account } from '../types'
import { Button, Card, Empty, ErrorText, Field, Input, Loading, Modal, Page, Pill, Select, accountLabel, money, shortDate, today } from '../ui'

const GROUPS: { type: Account['type']; label: string }[] = [
  { type: 'DEPOSITORY', label: 'Cash' },
  { type: 'CREDIT', label: 'Credit cards' },
  { type: 'INVESTMENT', label: 'Investments' },
  { type: 'LOAN', label: 'Loans' },
  { type: 'OTHER', label: 'Other' },
]

export default function Accounts() {
  const { data: accounts, isLoading, error } = useAccounts()
  const { data: institutions = [] } = useInstitutions()
  const plaidStatus = useQuery({ queryKey: ['plaid-status'], queryFn: () => get<{ configured: boolean; itemsUsed: number }>('/api/plaid/status') })
  const refresh = useRefresh()
  const [link, setLink] = useState<{ token: string; update?: number } | null>(null)
  const [linkError, setLinkError] = useState<unknown>(null)
  const [manual, setManual] = useState(false)
  const [editing, setEditing] = useState<Account | null>(null)

  async function connect(update?: number) {
    setLinkError(null)
    try {
      setLink({ token: await startLink(update), update })
    } catch (e) {
      setLinkError(e)
    }
  }

  async function syncNow(id: number) {
    try {
      await post(`/api/plaid/institutions/${id}/sync`)
      refresh()
    } catch (e) {
      setLinkError(e)
    }
  }

  if (isLoading) return <Loading />
  if (!accounts) return <Page title="Accounts"><ErrorText error={error} /></Page>

  const used = plaidStatus.data?.itemsUsed ?? 0
  const broken = institutions.filter((i) => i.status !== 'OK' && i.source === 'PLAID')

  return (
    <Page
      title="Accounts"
      actions={
        <>
          <Button onClick={() => setManual(true)}>Add manual account</Button>
          <Button variant="primary" onClick={() => connect()} disabled={plaidStatus.data?.configured === false}>
            Connect a bank
          </Button>
        </>
      }
    >
      <div className="flex flex-wrap gap-2">
        <Pill tone={used >= 8 ? 'warn' : 'muted'}>Plaid logins used: {used} of 10 (lifetime on the Trial plan)</Pill>
        {plaidStatus.data?.configured === false && <Pill tone="neg">Plaid keys missing on the server</Pill>}
      </div>
      <ErrorText error={linkError} />

      {broken.map((i) => (
        <div key={i.id} className="flex flex-wrap items-center justify-between gap-3 rounded-[12px] border border-neg/40 px-4 py-3">
          <span>{i.name} needs you to sign in again.</span>
          <Button onClick={() => connect(i.id)}>Reconnect</Button>
        </div>
      ))}

      {accounts.length === 0 && <Empty>Connect Wintrust first. One login brings in every account at that bank.</Empty>}

      {GROUPS.map((g) => {
        const list = accounts.filter((a) => a.type === g.type)
        if (!list.length) return null
        const total = list.reduce((s, a) => s + (a.currentBalance ?? 0), 0)
        return (
          <Card key={g.type} title={g.label} action={<span className="num text-muted">{money(total)}</span>}>
            <ul className="flex flex-col">
              {list.map((a) => (
                <li key={a.id} className="flex flex-wrap items-center justify-between gap-3 border-b border-line py-3 last:border-0">
                  <button type="button" className="min-w-0 text-left" onClick={() => setEditing(a)}>
                    <div className={`flex flex-wrap items-center gap-2 ${a.hidden ? 'text-muted' : ''}`}>
                      {accountLabel(a)}
                      {a.freshness === 'ESTIMATED' && <Pill tone="accent">Estimated</Pill>}
                      {a.source === 'FILE_IMPORT' && <Pill>Import</Pill>}
                      {a.source === 'MANUAL' && a.type !== 'LOAN' && <Pill>Manual</Pill>}
                      {a.hidden && <Pill>Hidden</Pill>}
                    </div>
                    <div className="mt-0.5 text-xs text-muted">
                      {a.institutionName}
                      {a.balanceAsOf ? ` · updated ${shortDate(a.balanceAsOf)}` : ''}
                    </div>
                  </button>
                  <div className="text-right">
                    <div className="num">{money(a.currentBalance)}</div>
                    {a.creditLimit !== undefined && <div className="num text-xs text-muted">of {money(a.creditLimit, { whole: true })}</div>}
                  </div>
                </li>
              ))}
            </ul>
          </Card>
        )
      })}

      {institutions.some((i) => i.source === 'PLAID') && (
        <Card title="Bank connections">
          <ul className="flex flex-col">
            {institutions.filter((i) => i.source === 'PLAID').map((i) => (
              <li key={i.id} className="flex flex-wrap items-center justify-between gap-3 border-b border-line py-3 last:border-0">
                <div>
                  <div>{i.name}</div>
                  <div className="text-xs text-muted">
                    {i.accountCount} accounts · {i.lastSyncedAt ? `synced ${new Date(i.lastSyncedAt).toLocaleString()}` : 'not synced yet'}
                  </div>
                </div>
                <div className="flex gap-2">
                  {i.status !== 'OK' && <Button onClick={() => connect(i.id)}>Reconnect</Button>}
                  <Button variant="ghost" onClick={() => syncNow(i.id)}>Sync now</Button>
                </div>
              </li>
            ))}
          </ul>
        </Card>
      )}

      {link && (
        <PlaidLauncher
          token={link.token}
          updateInstitutionId={link.update}
          onDone={() => {
            setLink(null)
            refresh()
          }}
          onExit={(e) => {
            setLink(null)
            if (e) setLinkError(new Error(e))
          }}
        />
      )}
      {manual && <ManualAccount onClose={() => setManual(false)} />}
      {editing && <AccountEditor account={editing} onClose={() => setEditing(null)} />}
    </Page>
  )
}

function ManualAccount({ onClose }: { onClose: () => void }) {
  const refresh = useRefresh()
  const [name, setName] = useState('Apple Savings')
  const [type, setType] = useState('DEPOSITORY')
  const [balance, setBalance] = useState('')
  const [date, setDate] = useState(today())
  const [limit, setLimit] = useState('')
  const [mirror, setMirror] = useState('apple savings')
  const [fileImport, setFileImport] = useState(true)
  const [error, setError] = useState<unknown>(null)

  async function save() {
    try {
      await post('/api/accounts/manual', {
        name, type, openingBalance: parseFloat(balance) || 0, openingDate: date,
        creditLimit: type === 'CREDIT' && limit ? parseFloat(limit) : null,
        mirrorPattern: mirror || null, fileImport,
      })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title="Add an account Plaid can't reach" onClose={onClose}>
      <div className="flex flex-col gap-4">
        <Field label="Name">
          <Input value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label="Type">
            <Select value={type} onChange={(e) => setType(e.target.value)}>
              <option value="DEPOSITORY">Savings / checking</option>
              <option value="CREDIT">Credit card</option>
              <option value="INVESTMENT">Investment</option>
              <option value="OTHER">Other</option>
            </Select>
          </Field>
          <Field label={type === 'CREDIT' ? 'Amount owed' : 'Balance'}>
            <Input inputMode="decimal" className="num" value={balance} onChange={(e) => setBalance(e.target.value)} placeholder="6900.00" />
          </Field>
        </div>
        <Field label="As of the end of" hint="Transactions after this date are added to the balance.">
          <Input type="date" value={date} onChange={(e) => setDate(e.target.value)} />
        </Field>
        {type === 'CREDIT' && (
          <Field label="Credit limit">
            <Input inputMode="decimal" className="num" value={limit} onChange={(e) => setLimit(e.target.value)} />
          </Field>
        )}
        <Field label="Copy transfers that mention" hint="Transfers in your linked accounts whose description contains these words show up here as estimates until the statement import confirms them.">
          <Input value={mirror} onChange={(e) => setMirror(e.target.value)} placeholder="apple savings" />
        </Field>
        <label className="flex items-center gap-2">
          <input type="checkbox" checked={fileImport} onChange={(e) => setFileImport(e.target.checked)} />
          I'll import statement CSVs from Wallet
        </label>
        <ErrorText error={error} />
        <Button variant="primary" onClick={save} disabled={!name.trim()}>
          Add account
        </Button>
      </div>
    </Modal>
  )
}

function AccountEditor({ account, onClose }: { account: Account; onClose: () => void }) {
  const refresh = useRefresh()
  const [displayName, setDisplayName] = useState(account.displayName ?? '')
  const [hidden, setHidden] = useState(account.hidden)
  const [mirror, setMirror] = useState(account.mirrorPattern ?? '')
  const [card, setCard] = useState({
    apr: account.card?.apr?.toString() ?? '',
    dueDate: account.card?.dueDate ?? '',
    statementBalance: account.card?.statementBalance?.toString() ?? '',
    minimumPayment: account.card?.minimumPayment?.toString() ?? '',
    autopayEnabled: account.card?.autopayEnabled ?? true,
  })
  const [error, setError] = useState<unknown>(null)
  const [imported, setImported] = useState<string>()
  const fileRef = useRef<HTMLInputElement>(null)
  const isManual = account.source !== 'PLAID'

  async function save() {
    setError(null)
    try {
      await patch(`/api/accounts/${account.id}`, { displayName, hidden, mirrorPattern: isManual ? mirror : undefined })
      if (account.type === 'CREDIT') {
        const n = (s: string) => (s ? parseFloat(s) : null)
        await put(`/api/accounts/${account.id}/card`, {
          apr: n(card.apr), dueDate: card.dueDate || null, statementBalance: n(card.statementBalance),
          minimumPayment: n(card.minimumPayment), autopayEnabled: card.autopayEnabled,
        })
      }
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  async function importFile(file: File) {
    setError(null)
    try {
      const form = new FormData()
      form.append('file', file)
      const r = await api<{ added: number; duplicates: number; estimatesConfirmed: number; warnings: string[] }>(
        `/api/import/${account.id}`, { method: 'POST', body: form },
      )
      setImported(`Added ${r.added}, skipped ${r.duplicates} already imported, confirmed ${r.estimatesConfirmed} estimates.${r.warnings.length ? ' ' + r.warnings.join(' ') : ''}`)
      refresh()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={accountLabel(account)} onClose={onClose}>
      <div className="flex flex-col gap-4">
        <div className="num text-[26px] font-medium">{money(account.currentBalance)}</div>
        <Field label="Display name">
          <Input value={displayName} onChange={(e) => setDisplayName(e.target.value)} placeholder={account.name} />
        </Field>
        {isManual && account.type !== 'LOAN' && (
          <Field label="Copy transfers that mention">
            <Input value={mirror} onChange={(e) => setMirror(e.target.value)} />
          </Field>
        )}
        {account.type === 'CREDIT' && (
          <div className="grid grid-cols-2 gap-3">
            <Field label="APR %">
              <Input inputMode="decimal" className="num" value={card.apr} onChange={(e) => setCard({ ...card, apr: e.target.value })} />
            </Field>
            <Field label="Next due date">
              <Input type="date" value={card.dueDate} onChange={(e) => setCard({ ...card, dueDate: e.target.value })} />
            </Field>
            <Field label="Statement balance">
              <Input inputMode="decimal" className="num" value={card.statementBalance} onChange={(e) => setCard({ ...card, statementBalance: e.target.value })} />
            </Field>
            <Field label="Minimum payment">
              <Input inputMode="decimal" className="num" value={card.minimumPayment} onChange={(e) => setCard({ ...card, minimumPayment: e.target.value })} />
            </Field>
            <label className="col-span-2 flex items-center gap-2">
              <input type="checkbox" checked={card.autopayEnabled} onChange={(e) => setCard({ ...card, autopayEnabled: e.target.checked })} />
              Autopay is on
            </label>
          </div>
        )}
        <label className="flex items-center gap-2">
          <input type="checkbox" checked={hidden} onChange={(e) => setHidden(e.target.checked)} />
          Hide from lists (still counts in net worth and credit)
        </label>
        {account.source === 'FILE_IMPORT' && (
          <div className="flex flex-col gap-2 rounded-[12px] bg-panel-2 p-4">
            <div className="text-xs text-muted">Import a Wallet export (CSV). Re-importing the same file is safe.</div>
            <input ref={fileRef} type="file" accept=".csv,text/csv" className="hidden" onChange={(e) => e.target.files?.[0] && importFile(e.target.files[0])} />
            <Button onClick={() => fileRef.current?.click()}>Choose CSV file</Button>
            {imported && <p className="text-[13px] text-pos">{imported}</p>}
          </div>
        )}
        <ErrorText error={error} />
        <Button variant="primary" onClick={save}>Save</Button>
      </div>
    </Modal>
  )
}
