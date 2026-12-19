import { useEffect } from 'react'
import { usePlaidLink } from 'react-plaid-link'
import { post } from './api'

const LINK_TOKEN_KEY = 'liq_link_token'
const LINK_UPDATE_KEY = 'liq_link_update'

/** Asks the server for a Link token. With institutionId, Link opens in update mode to fix a broken login. */
export async function startLink(institutionId?: number) {
  const { linkToken } = await post<{ linkToken: string }>('/api/plaid/link-token', institutionId ? { institutionId } : {})
  // Kept for OAuth banks, which leave the app and come back to /oauth.
  sessionStorage.setItem(LINK_TOKEN_KEY, linkToken)
  if (institutionId) sessionStorage.setItem(LINK_UPDATE_KEY, String(institutionId))
  else sessionStorage.removeItem(LINK_UPDATE_KEY)
  return linkToken
}

export function storedLink() {
  const token = sessionStorage.getItem(LINK_TOKEN_KEY)
  const update = sessionStorage.getItem(LINK_UPDATE_KEY)
  return { token, updateInstitutionId: update ? Number(update) : undefined }
}

/** Opens Plaid Link as soon as it is ready, then reports back. Render it only while linking. */
export function PlaidLauncher({ token, updateInstitutionId, receivedRedirectUri, onDone, onExit }: {
  token: string
  updateInstitutionId?: number
  receivedRedirectUri?: string
  onDone: () => void
  onExit: (error?: string) => void
}) {
  const { open, ready } = usePlaidLink({
    token,
    receivedRedirectUri,
    onSuccess: async (publicToken, metadata) => {
      try {
        if (updateInstitutionId) {
          await post(`/api/plaid/institutions/${updateInstitutionId}/repaired`)
        } else {
          await post('/api/plaid/exchange', { publicToken, institutionName: metadata.institution?.name })
        }
        sessionStorage.removeItem(LINK_TOKEN_KEY)
        onDone()
      } catch (e) {
        onExit(e instanceof Error ? e.message : String(e))
      }
    },
    onExit: (err) => onExit(err?.display_message || err?.error_message || undefined),
  })

  useEffect(() => {
    if (ready) open()
  }, [ready, open])

  return null
}
