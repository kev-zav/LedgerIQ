import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { PlaidLauncher, storedLink } from '../plaid'
import { ErrorText, Page } from '../ui'

/** OAuth banks (Chase, Capital One, Citi…) send you back here to finish connecting. */
export default function OAuthReturn() {
  const navigate = useNavigate()
  const { token, updateInstitutionId } = storedLink()
  const [error, setError] = useState<string>()

  if (!token) {
    return (
      <Page title="Connecting">
        <p className="text-muted">This connection session expired. Start again from Accounts.</p>
      </Page>
    )
  }
  return (
    <Page title="Finishing up…">
      <p className="text-muted">Completing the connection with your bank.</p>
      <ErrorText error={error} />
      <PlaidLauncher
        token={token}
        updateInstitutionId={updateInstitutionId}
        receivedRedirectUri={window.location.href}
        onDone={() => navigate('/accounts', { replace: true })}
        onExit={(e) => (e ? setError(e) : navigate('/accounts', { replace: true }))}
      />
    </Page>
  )
}
