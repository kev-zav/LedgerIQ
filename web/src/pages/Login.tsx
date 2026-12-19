import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { auth, get, post } from '../api'
import { Button, ErrorText, Field, Input } from '../ui'

export default function Login() {
  const navigate = useNavigate()
  const [setup, setSetup] = useState<boolean | null>(null)
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const [needsCode, setNeedsCode] = useState(false)
  const [error, setError] = useState<unknown>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    get<{ setupRequired: boolean }>('/api/auth/status')
      .then((s) => setSetup(s.setupRequired))
      .catch((e) => {
        setError(e)
        setSetup(false)
      })
  }, [])

  async function submit(e: React.FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      const s = await post<{ token?: string; twoFactorRequired?: boolean }>(
        setup ? '/api/auth/setup' : '/api/auth/login',
        { email, password, code: needsCode ? code : undefined },
      )
      if (s.twoFactorRequired) {
        setNeedsCode(true)
        return
      }
      auth.set(s.token!)
      navigate('/', { replace: true })
    } catch (err) {
      setError(err)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="flex min-h-screen items-center justify-center px-5">
      <form onSubmit={submit} className="flex w-full max-w-sm flex-col gap-5">
        <div className="flex items-center gap-2.5">
          <span aria-hidden="true" className="h-7 w-7 rounded-[9px] bg-accent" />
          <span className="text-lg font-semibold tracking-[-0.01em]">LedgerIQ</span>
        </div>
        <div>
          <h1 className="text-[26px] font-medium tracking-[-0.02em]">{setup ? 'Create your account' : 'Welcome back'}</h1>
          <p className="mt-1 text-muted">
            {setup ? 'This is a private app with one owner: you. Choose a strong password.' : 'Sign in to see your money.'}
          </p>
        </div>
        <Field label="Email">
          <Input type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
        </Field>
        <Field label="Password" hint={setup ? 'At least 12 characters.' : undefined}>
          <Input
            type="password"
            autoComplete={setup ? 'new-password' : 'current-password'}
            required
            minLength={setup ? 12 : undefined}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
          />
        </Field>
        {needsCode && (
          <Field label="Code from your authenticator app" hint="Or one of your recovery codes.">
            <Input autoFocus inputMode="numeric" autoComplete="one-time-code" value={code} onChange={(e) => setCode(e.target.value)} placeholder="123 456" />
          </Field>
        )}
        <ErrorText error={error} />
        <Button type="submit" variant="primary" disabled={busy || setup === null}>
          {busy ? 'One moment…' : setup ? 'Create account' : needsCode ? 'Verify' : 'Sign in'}
        </Button>
      </form>
    </div>
  )
}
