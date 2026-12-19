import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { API_URL, auth, del, get, post, put } from '../api'
import { useAccounts, useBudget, useRefresh, useRules, useSettings } from '../queries'
import { Button, Card, ErrorText, Field, Input, Page, Select, accountLabel } from '../ui'
import TwoFactorCard from './TwoFactor'

export default function Settings() {
  const refresh = useRefresh()
  const { data: settings } = useSettings()
  const { data: rules = [] } = useRules()
  const { data: budget } = useBudget()
  const { data: accounts = [] } = useAccounts()
  const tokens = useQuery({ queryKey: ['tokens'], queryFn: () => get<{ id: number; name: string; createdAt: string; lastUsedAt?: string }[]>('/api/tokens') })
  const envelopes = budget?.mains.flatMap((m) => m.envelopes) ?? []

  const [payroll, setPayroll] = useState('')
  const [floor, setFloor] = useState('')
  const [saved, setSaved] = useState(false)
  const [error, setError] = useState<unknown>(null)
  useEffect(() => {
    if (settings) {
      setPayroll(settings.payroll_pattern ?? '')
      setFloor(settings.forecast_floor ?? '25')
    }
  }, [settings])

  const [rule, setRule] = useState({ pattern: '', envelopeId: '', transfer: false })
  const [newToken, setNewToken] = useState<string>()
  const fileImportAccounts = accounts.filter((a) => a.source === 'FILE_IMPORT')

  async function saveSettings() {
    setError(null)
    try {
      await put('/api/settings', { payroll_pattern: payroll, forecast_floor: floor })
      setSaved(true)
      refresh()
    } catch (e) {
      setError(e)
    }
  }

  async function addRule() {
    setError(null)
    try {
      await post('/api/rules', { pattern: rule.pattern, envelopeId: rule.transfer ? null : Number(rule.envelopeId), markAsTransfer: rule.transfer })
      setRule({ pattern: '', envelopeId: '', transfer: false })
      refresh()
    } catch (e) {
      setError(e)
    }
  }

  return (
    <Page title="Settings">
      <ErrorText error={error} />
      <Card title="Paychecks & forecast">
        <div className="grid grid-cols-[repeat(auto-fit,minmax(240px,1fr))] gap-4">
          <Field label="Payroll text" hint="Words that appear on your paycheck deposit, e.g. your employer's name. Both deposits on the same day count as one paycheck.">
            <Input value={payroll} onChange={(e) => { setPayroll(e.target.value); setSaved(false) }} placeholder="acme payroll" />
          </Field>
          <Field label="Checking floor" hint="Warn me if checking is projected to drop below this.">
            <Input inputMode="decimal" className="num" value={floor} onChange={(e) => { setFloor(e.target.value); setSaved(false) }} />
          </Field>
        </div>
        <div className="mt-4 flex items-center gap-3">
          <Button variant="primary" onClick={saveSettings}>Save</Button>
          {saved && <span className="text-pos">Saved</span>}
        </div>
      </Card>

      <Card title="Auto-sort rules" action={<span className="text-xs text-muted">Applied to new transactions</span>}>
        <ul className="mb-4 flex flex-col">
          {rules.length === 0 && <li className="text-muted">No rules yet. Example: "trader joe" → Groceries.</li>}
          {rules.map((r) => (
            <li key={r.id} className="flex items-center justify-between gap-3 border-b border-line py-2.5 last:border-0">
              <span>
                "{r.pattern}" → {r.markAsTransfer ? 'Transfer' : envelopes.find((e) => e.id === r.envelopeId)?.name ?? 'Archived envelope'}
              </span>
              <Button variant="ghost" onClick={async () => { await del(`/api/rules/${r.id}`); refresh() }}>Remove</Button>
            </li>
          ))}
        </ul>
        <div className="grid grid-cols-[repeat(auto-fit,minmax(180px,1fr))] items-end gap-3">
          <Field label="When the description contains">
            <Input value={rule.pattern} onChange={(e) => setRule({ ...rule, pattern: e.target.value })} placeholder="trader joe" />
          </Field>
          <Field label="Put it in">
            <Select value={rule.transfer ? 'transfer' : rule.envelopeId} onChange={(e) => setRule({ ...rule, transfer: e.target.value === 'transfer', envelopeId: e.target.value === 'transfer' ? '' : e.target.value })}>
              <option value="">Choose…</option>
              {envelopes.map((e) => <option key={e.id} value={e.id}>{e.name}</option>)}
              <option value="transfer">Transfer between my accounts</option>
            </Select>
          </Field>
          <Button onClick={addRule} disabled={!rule.pattern.trim() || (!rule.transfer && !rule.envelopeId)}>Add rule</Button>
        </div>
      </Card>

      <Card title="iPhone Shortcut for Wallet exports">
        <ol className="flex list-decimal flex-col gap-2 pl-5 text-muted">
          <li>Create a token below and copy it (it's shown once).</li>
          <li>In the Shortcuts app, make a shortcut that receives files from the Share Sheet.</li>
          <li>Add "Get Contents of URL": method POST, URL below, header <code className="text-fg">Authorization: Bearer &lt;token&gt;</code>, request body Form with a File field named <code className="text-fg">file</code> set to the Shortcut Input.</li>
          <li>In Wallet: Apple Savings → statement → Export Transactions → CSV → Share → your shortcut.</li>
        </ol>
        {fileImportAccounts.map((a) => (
          <div key={a.id} className="mt-3 rounded-[10px] bg-panel-2 px-3 py-2.5 text-xs">
            <div className="text-muted">{accountLabel(a)}</div>
            <code className="break-all">{API_URL}/api/import/{a.id}</code>
          </div>
        ))}
        <div className="mt-4 flex flex-wrap items-center gap-3">
          <Button onClick={async () => { const r = await post<{ token: string }>('/api/tokens', { name: 'iPhone Shortcut' }); setNewToken(r.token); tokens.refetch() }}>
            Create token
          </Button>
          {newToken && <code className="break-all rounded-lg bg-panel-2 px-3 py-2 text-xs">{newToken}</code>}
        </div>
        {(tokens.data ?? []).length > 0 && (
          <ul className="mt-4 flex flex-col">
            {tokens.data!.map((t) => (
              <li key={t.id} className="flex items-center justify-between border-b border-line py-2 text-sm last:border-0">
                <span>{t.name} <span className="text-xs text-muted">{t.lastUsedAt ? `last used ${new Date(t.lastUsedAt).toLocaleDateString()}` : 'never used'}</span></span>
                <Button variant="ghost" onClick={async () => { await del(`/api/tokens/${t.id}`); tokens.refetch() }}>Revoke</Button>
              </li>
            ))}
          </ul>
        )}
      </Card>

      <TwoFactorCard />

      <Card title="Session">
        <Button variant="danger" onClick={() => { auth.clear(); window.location.assign('/login') }}>Sign out</Button>
      </Card>
    </Page>
  )
}
