import { useEffect, useState } from 'react'
import { api } from './api'
import { useSubmit } from './Forms'

type Status = { available: boolean; verified: boolean; pending: boolean; alerts: boolean }

export function Email() {
  const { alert, run, submit, busy } = useSubmit()
  const [state, setState] = useState<Status>()
  const [remove, setRemove] = useState(false)
  async function refresh() {
    setState(await api<Status>('account/email'))
  }
  useEffect(() => {
    void run(refresh)
  }, [])
  if (!state) return alert
  if (!state.available && !state.pending && !state.verified) return null
  return (
    <details className="mail-settings">
      <summary>Recovery email{state.verified ? ' · Verified' : ''}</summary>
      {alert}
      {state.verified && state.available && (
        <button
          disabled={busy}
          onClick={() =>
            run(async () => {
              await api('account/email/alerts', { alerts: !state.alerts })
              await refresh()
            })
          }
        >
          {state.alerts ? 'Stop status emails' : 'Send status emails'}
        </button>
      )}
      {state.pending && (
        <form
          onSubmit={submit(async (data) => {
            await api('account/email/confirm', data)
            await refresh()
          })}
        >
          <label>
            Email verification code
            <input required name="code" autoComplete="one-time-code" />
          </label>
          <small>Check your inbox. The code expires after 15 minutes.</small>
          <button disabled={busy}>Verify email</button>
        </form>
      )}
      {(state.verified || state.pending) && state.available && (
        <button onClick={() => setRemove(!remove)}>{remove ? 'Cancel removal' : 'Remove email'}</button>
      )}
      <form
        key={String(remove) + String(state.pending) + String(state.verified)}
        onSubmit={submit(async (data) => {
          await api(remove || !state.available ? 'account/email/remove' : 'account/email', data)
          setRemove(false)
          await refresh()
        })}
      >
        {!remove && state.available && (
          <>
            <p>Verify an email address to recover your password. Status emails are optional.</p>
            <label>
              {state.verified ? 'Replacement email' : 'Email'}
              <input required name="email" type="email" autoComplete="email" maxLength={254} />
            </label>
          </>
        )}
        <label>
          Confirm password
          <input
            required
            name="password"
            type="password"
            autoComplete="current-password"
            maxLength={64}
          />
        </label>
        <button disabled={busy}>
          {remove || !state.available ? 'Confirm removal' : 'Send verification code'}
        </button>
      </form>
    </details>
  )
}
