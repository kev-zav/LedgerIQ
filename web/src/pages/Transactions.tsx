import { useMemo, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { useInfiniteQuery } from '@tanstack/react-query'
import { get, post, put } from '../api'
import { useAccounts, useBudget, useRefresh } from '../queries'
import type { Envelope, Txn } from '../types'
import { Button, Empty, ErrorText, Field, Input, Loading, Modal, Page, Pill, Select, accountLabel, money, shortDate } from '../ui'

const PAGE = 100

export default function Transactions() {
  const [params, setParams] = useSearchParams()
  const uncategorized = params.get('uncategorized') === '1'
  const accountId = params.get('account') ?? ''
  const [q, setQ] = useState(params.get('q') ?? '')
  const { data: accounts = [] } = useAccounts()
  const { data: budget } = useBudget()
  const [splitting, setSplitting] = useState<Txn | null>(null)

  const envelopes = useMemo(() => budget?.mains.flatMap((m) => m.envelopes.map((e) => ({ ...e, mainName: m.name }))) ?? [], [budget])

  const query = useInfiniteQuery({
    queryKey: ['transactions', uncategorized, accountId, params.get('q') ?? ''],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => {
      const s = new URLSearchParams({ limit: String(PAGE), offset: String(pageParam) })
      if (uncategorized) s.set('uncategorized', 'true')
      if (accountId) s.set('accountId', accountId)
      if (params.get('q')) s.set('q', params.get('q')!)
      return get<Txn[]>(`/api/transactions?${s}`)
    },
    getNextPageParam: (last, all) => (last.length === PAGE ? all.length * PAGE : undefined),
  })
  const rows = query.data?.pages.flat() ?? []

  function setParam(key: string, value: string) {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    setParams(next, { replace: true })
  }

  return (
    <Page title="Transactions">
      <div className="flex flex-wrap items-end gap-3">
        <form
          className="min-w-[200px] flex-[2_1_260px]"
          onSubmit={(e) => {
            e.preventDefault()
            setParam('q', q.trim())
          }}
        >
          <Field label="Search">
            <Input type="search" value={q} onChange={(e) => setQ(e.target.value)} placeholder="Merchant, description or note" />
          </Field>
        </form>
        <div className="min-w-[180px] flex-[1_1_200px]">
          <Field label="Account">
            <Select value={accountId} onChange={(e) => setParam('account', e.target.value)}>
              <option value="">All accounts</option>
              {accounts.map((a) => (
                <option key={a.id} value={a.id}>{accountLabel(a)}</option>
              ))}
            </Select>
          </Field>
        </div>
        <label className="flex min-h-10 cursor-pointer items-center gap-2 rounded-[10px] border border-line-2 px-3">
          <input type="checkbox" checked={uncategorized} onChange={(e) => setParam('uncategorized', e.target.checked ? '1' : '')} />
          Needs an envelope
        </label>
      </div>

      {query.isLoading ? (
        <Loading />
      ) : query.error ? (
        <ErrorText error={query.error} />
      ) : rows.length === 0 ? (
        <Empty>{uncategorized ? 'All caught up. Every transaction has an envelope.' : 'No transactions match.'}</Empty>
      ) : (
        <div className="overflow-x-auto rounded-[14px] border border-line bg-panel">
          <table className="w-full min-w-[720px] border-separate border-spacing-0">
            <thead>
              <tr className="text-left text-xs text-muted">
                <th scope="col" className="w-[9%] border-b border-line px-4 py-3 font-normal">Date</th>
                <th scope="col" className="w-[37%] border-b border-line px-4 py-3 font-normal">Description</th>
                <th scope="col" className="w-[30%] border-b border-line px-4 py-3 font-normal">Envelope</th>
                <th scope="col" className="w-[14%] border-b border-line px-4 py-3 text-right font-normal">Amount</th>
                <th scope="col" className="w-[10%] border-b border-line px-4 py-3 font-normal"><span className="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              {rows.map((t) => (
                <Row key={t.id} t={t} envelopes={envelopes} onSplit={() => setSplitting(t)} />
              ))}
            </tbody>
          </table>
          {query.hasNextPage && (
            <div className="p-4 text-center">
              <Button onClick={() => query.fetchNextPage()} disabled={query.isFetchingNextPage}>
                {query.isFetchingNextPage ? 'Loading…' : 'Load more'}
              </Button>
            </div>
          )}
        </div>
      )}

      {splitting && <SplitModal t={splitting} envelopes={envelopes} onClose={() => setSplitting(null)} />}
    </Page>
  )
}

type Env = Envelope & { mainName: string }

function Row({ t, envelopes, onSplit }: { t: Txn; envelopes: Env[]; onSplit: () => void }) {
  const refresh = useRefresh()
  const [error, setError] = useState<unknown>(null)
  const budgetable = (t.accountType === 'DEPOSITORY' || t.accountType === 'CREDIT') && t.source !== 'MIRROR'
  const current = t.allocations.length === 1 ? String(t.allocations[0].envelopeId) : t.allocations.length > 1 ? 'split' : t.transfer ? 'transfer' : ''

  async function choose(value: string) {
    setError(null)
    try {
      if (value === 'split') return onSplit()
      if (value === 'transfer') await post(`/api/transactions/${t.id}/transfer`)
      else await put(`/api/transactions/${t.id}/allocations`, { allocations: value ? [{ envelopeId: Number(value), amount: t.amount }] : [] })
      refresh()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <tr className="align-top">
      <td className="num border-b border-line px-4 py-3 text-muted">{shortDate(t.date)}</td>
      <td className="border-b border-line px-4 py-3">
        <div className="flex flex-wrap items-center gap-2">
          <span>{t.merchant || t.description}</span>
          {t.pending && <Pill>Pending</Pill>}
          {t.source === 'MIRROR' && <Pill tone="accent">Estimated</Pill>}
        </div>
        <div className="mt-0.5 truncate text-xs text-muted">
          {t.accountName}
          {t.merchant && t.description ? ` · ${t.description}` : ''}
        </div>
        <ErrorText error={error} />
      </td>
      <td className="border-b border-line px-4 py-2">
        {budgetable ? (
          <Select value={current} onChange={(e) => choose(e.target.value)} aria-label={`Envelope for ${t.merchant || t.description}`}>
            <option value="">{t.amount > 0 && t.accountType === 'DEPOSITORY' ? 'Income · ready to assign' : 'Choose envelope…'}</option>
            {envelopes.map((e) => (
              <option key={e.id} value={e.id}>
                {e.name}{envelopes.some((x) => x.mainName !== e.mainName) ? ` · ${e.mainName}` : ''}
              </option>
            ))}
            <option value="transfer">Transfer between my accounts</option>
            <option value="split">{t.allocations.length > 1 ? `Split (${t.allocations.length})` : 'Split…'}</option>
          </Select>
        ) : (
          <span className="text-xs text-muted">Not budgeted</span>
        )}
      </td>
      <td className={`num border-b border-line px-4 py-3 text-right ${t.amount > 0 ? 'text-pos' : ''}`}>{money(t.amount, { sign: true })}</td>
      <td className="border-b border-line px-2 py-2 text-right">
        {budgetable && (
          <button type="button" onClick={onSplit} className="min-h-10 rounded-lg px-2 text-xs text-muted hover:text-fg">
            Split
          </button>
        )}
      </td>
    </tr>
  )
}

function SplitModal({ t, envelopes, onClose }: { t: Txn; envelopes: Env[]; onClose: () => void }) {
  const refresh = useRefresh()
  const sign = t.amount < 0 ? -1 : 1
  const [parts, setParts] = useState<{ envelopeId: string; amount: string }[]>(
    t.allocations.length
      ? t.allocations.map((a) => ({ envelopeId: String(a.envelopeId), amount: Math.abs(a.amount).toFixed(2) }))
      : [{ envelopeId: '', amount: Math.abs(t.amount).toFixed(2) }, { envelopeId: '', amount: '' }],
  )
  const [error, setError] = useState<unknown>(null)
  const sum = parts.reduce((s, p) => s + (parseFloat(p.amount) || 0), 0)
  const remaining = Math.round((Math.abs(t.amount) - sum) * 100) / 100

  async function save() {
    try {
      const allocations = parts
        .filter((p) => p.envelopeId && parseFloat(p.amount))
        .map((p) => ({ envelopeId: Number(p.envelopeId), amount: sign * Math.round(parseFloat(p.amount) * 100) / 100 }))
      await put(`/api/transactions/${t.id}/allocations`, { allocations })
      refresh()
      onClose()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Modal title={`Split ${money(Math.abs(t.amount))}`} onClose={onClose}>
      <div className="flex flex-col gap-3">
        <p className="text-muted">{t.merchant || t.description}</p>
        {parts.map((p, i) => (
          <div key={i} className="grid grid-cols-[1fr_120px] gap-2">
            <Select aria-label={`Envelope ${i + 1}`} value={p.envelopeId} onChange={(e) => setParts(parts.map((x, j) => (j === i ? { ...x, envelopeId: e.target.value } : x)))}>
              <option value="">Envelope…</option>
              {envelopes.map((e) => (
                <option key={e.id} value={e.id}>{e.name}</option>
              ))}
            </Select>
            <Input aria-label={`Amount ${i + 1}`} inputMode="decimal" className="num text-right" value={p.amount} onChange={(e) => setParts(parts.map((x, j) => (j === i ? { ...x, amount: e.target.value } : x)))} />
          </div>
        ))}
        <Button variant="ghost" onClick={() => setParts([...parts, { envelopeId: '', amount: remaining > 0 ? remaining.toFixed(2) : '' }])}>
          + Add a line
        </Button>
        <div className={`num text-sm ${remaining === 0 ? 'text-pos' : 'text-warn'}`}>
          {remaining === 0 ? 'Adds up.' : `${money(remaining)} left to split`}
        </div>
        <ErrorText error={error} />
        <Button variant="primary" onClick={save} disabled={remaining !== 0}>
          Save split
        </Button>
      </div>
    </Modal>
  )
}
