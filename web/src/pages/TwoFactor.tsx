import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import QRCode from 'qrcode'
import { get, post } from '../api'
import { Button, Card, ErrorText, Field, Input, Pill } from '../ui'

type Status = { enabled: boolean; recoveryCodesLeft: number }

/** Settings card: turn two-factor sign-in on or off, and manage recovery codes. */
export default function TwoFactorCard() {
  const status = useQuery({ queryKey: ['2fa'], queryFn: () => get<Status>('/api/auth/2fa') })
  const [setup, setSetup] = useState<{ secret: string; otpauthUri: string } | null>(null)
  const [qr, setQr] = useState<string>()
  const [code, setCode] = useState('')
  const [password, setPassword] = useState('')
  const [codes, setCodes] = useState<string[] | null>(null)
  const [error, setError] = useState<unknown>(null)

  useEffect(() => {
    if (setup) QRCode.toDataURL(setup.otpauthUri, { margin: 1, width: 200, color: { dark: '#0a0a0b', light: '#ededef' } }).then(setQr)
  }, [setup])

  async function run(fn: () => Promise<void>) {
    setError(null)
    try {
      await fn()
      setCode('')
      setPassword('')
      await status.refetch()
    } catch (e) {
      setError(e)
    }
  }

  const s = status.data
  return (
    <Card title="Two-factor sign-in" action={s && <Pill tone={s.enabled ? 'pos' : 'warn'}>{s.enabled ? 'On' : 'Off'}</Pill>}>
      {codes && (
        <div className="mb-5 rounded-[12px] border border-warn/30 p-4">
          <p className="mb-3">Save these recovery codes somewhere safe, like your password manager. Each works once if you lose your phone. They won't be shown again.</p>
          <div className="num grid grid-cols-2 gap-x-6 gap-y-1 font-mono text-[13px]">
            {codes.map((c) => <span key={c}>{c}</span>)}
          </div>
          <Button className="mt-3" onClick={() => navigator.clipboard?.writeText(codes.join('\n'))}>Copy all</Button>
        </div>
      )}

      {!s ? null : !s.enabled && !setup ? (
        <div className="flex flex-col gap-3">
          <p className="text-muted">After your password, sign-in will also ask for a 6-digit code from an authenticator app (Apple Passwords, Google Authenticator, 1Password).</p>
          <div><Button variant="primary" onClick={() => run(async () => setSetup(await post('/api/auth/2fa/setup')))}>Turn on</Button></div>
        </div>
      ) : !s.enabled && setup ? (
        <div className="flex flex-col gap-4">
          <p className="text-muted">Scan this with your authenticator app, or enter the key by hand. Then type the 6-digit code it shows.</p>
          <div className="flex flex-wrap items-center gap-5">
            {qr && <img src={qr} alt="QR code for your authenticator app" width={200} height={200} className="rounded-[12px]" />}
            <code className="break-all rounded-lg bg-panel-2 px-3 py-2 text-xs">{setup.secret.replace(/(.{4})/g, '$1 ').trim()}</code>
          </div>
          <div className="flex flex-wrap items-end gap-3">
            <Field label="Code">
              <Input inputMode="numeric" autoComplete="one-time-code" value={code} onChange={(e) => setCode(e.target.value)} placeholder="123456" />
            </Field>
            <Button variant="primary" disabled={code.replace(/\s/g, '').length !== 6}
              onClick={() => run(async () => {
                const r = await post<{ recoveryCodes: string[] }>('/api/auth/2fa/enable', { code })
                setCodes(r.recoveryCodes)
                setSetup(null)
              })}>
              Confirm and turn on
            </Button>
          </div>
        </div>
      ) : (
        <div className="flex flex-col gap-4">
          <p className="text-muted">{s.recoveryCodesLeft} recovery code{s.recoveryCodesLeft === 1 ? '' : 's'} left.</p>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(180px,1fr))] items-end gap-3">
            <Field label="Current code">
              <Input inputMode="numeric" autoComplete="one-time-code" value={code} onChange={(e) => setCode(e.target.value)} />
            </Field>
            <Button disabled={!code}
              onClick={() => run(async () => setCodes((await post<{ recoveryCodes: string[] }>('/api/auth/2fa/recovery-codes', { code })).recoveryCodes))}>
              New recovery codes
            </Button>
          </div>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(180px,1fr))] items-end gap-3 border-t border-line pt-4">
            <Field label="Password (to turn off)">
              <Input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} />
            </Field>
            <Button variant="danger" disabled={!code || !password}
              onClick={() => run(async () => { await post('/api/auth/2fa/disable', { code, password }) })}>
              Turn off
            </Button>
          </div>
        </div>
      )}
      <div className="mt-3"><ErrorText error={error} /></div>
    </Card>
  )
}
