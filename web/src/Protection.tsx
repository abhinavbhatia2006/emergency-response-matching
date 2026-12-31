import { Email } from './Email'
import { useEffect, useState } from 'react'
import { api } from './api'
import { Modal, useSubmit } from './Forms'
import { Icon } from './Icons'

type Status = { enabled: boolean; recoveryKey: boolean; hasBackup: boolean; recovering: boolean }
export function Protection() {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button onClick={() => setOpen(true)}>
        <Icon name="key" />
        Account security
      </button>
      {open && (
        <Modal title="Account security" close={() => setOpen(false)}>
          <Settings />
        </Modal>
      )}
    </>
  )
}

export function Settings({ enrollment = false }: { enrollment?: boolean } = {}) {
  const { alert, busy, submit, run } = useSubmit()
  const [status, setStatus] = useState<Status>()
  const [secret, setSecret] = useState('')
  const [saved, setSaved] = useState<{ label: string; value: string }>()
  const [view, setView] = useState<'reset' | 'otp'>('otp')
  const refresh = async () => setStatus(await api<Status>('account/protection'))
  useEffect(() => {
    void run(refresh)
  }, [])
  return (
    <>
      {alert}
      {saved ? (
        <>
          <h3>{saved.label}</h3>
          <p>Save this code privately now. It works once and cannot be shown again.</p>
          <input
            aria-label={saved.label}
            readOnly
            value={saved.value}
            onFocus={(e) => e.target.select()}
          />
          <button onClick={() => (enrollment ? location.reload() : setSaved(undefined))}>
            I saved it
          </button>
        </>
      ) : secret ? (
        <form
          onSubmit={submit(async (data) => {
            const value = await api<{ backup: string }>('account/authenticator/confirm', data)
            setSaved({ label: 'Authenticator backup code', value: value.backup })
            setSecret('')
            await refresh()
          })}
        >
          <p>
            Add this key to your authenticator as a time-based account named Sahara. Enter a code within
            ten minutes.
          </p>
          <input aria-label="Setup key" readOnly value={secret} onFocus={(e) => e.target.select()} />
          <label>
            Six-digit code
            <input
              name="code"
              required
              inputMode="numeric"
              pattern="[0-9]{6}"
              autoComplete="one-time-code"
            />
          </label>
          <button className="primary" disabled={busy}>
            Verify and enable
          </button>
        </form>
      ) : (
        status && (
          <>
            {!enrollment && (
              <div className="actions">
                <button aria-pressed={view === 'otp'} onClick={() => setView('otp')}>
                  Authenticator
                </button>
                <button aria-pressed={view === 'reset'} onClick={() => setView('reset')}>
                  Password recovery
                </button>
              </div>
            )}
            <form
              key={view + status.enabled}
              onSubmit={submit(async (data) => {
                if (view === 'reset') {
                  const value = await api<{ code: string }>('account/reset-key', data)
                  setSaved({ label: 'Password recovery key', value: value.code })
                } else if (status.enabled) {
                  await api('account/authenticator/disable', data)
                  location.reload()
                } else {
                  const dataKey = await api<{ secret: string }>('account/authenticator', data)
                  setSecret(dataKey.secret)
                }
                await refresh()
              })}
            >
              <p>
                {view === 'reset'
                  ? (status.recoveryKey ? 'Creating a new key invalidates your current one. ' : '') +
                    'Use this key to reset a forgotten password. You will still need your second factor if enabled.'
                  : status.enabled
                    ? status.recovering
                      ? 'You used your backup. Within ten minutes, enter your password to disable the lost authenticator, then enroll a new one.'
                      : 'Two-step sign-in is on. Use your password and a fresh code to turn it off.'
                    : 'Add a second step to sign-in. Have an authenticator app ready.'}
              </p>
              <label>
                Current password
                <input
                  type="password"
                  required
                  maxLength={64}
                  autoComplete="current-password"
                  name="password"
                />
              </label>
              {view === 'otp' && status.enabled && !status.recovering && (
                <label>
                  Authenticator or backup code
                  <input name="code" required autoComplete="one-time-code" />
                </label>
              )}
              <button className="primary" disabled={busy}>
                {view === 'reset'
                  ? 'Create recovery key'
                  : status.enabled
                    ? 'Disable authenticator'
                    : 'Set up authenticator'}
              </button>
            </form>
            {!enrollment && <Email />}
          </>
        )
      )}
    </>
  )
}
