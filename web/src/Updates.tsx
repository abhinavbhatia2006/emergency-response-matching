import { useEffect, useRef, useState } from 'react'
import { api, message } from './api'
import { Modal } from './Forms'

type Update = { id: number; submissionId: number; action: string; createdAt: string }

export function Updates() {
  const [open, setOpen] = useState(false)
  const [items, setItems] = useState<Update[]>([])
  const [error, setError] = useState('')
  const [unread, setUnread] = useState(false)
  const [desktop, setDesktop] = useState(false)
  const [warning, setWarning] = useState('')
  const alerts = useRef(false)
  const showDesktop = typeof Notification !== 'undefined' && window.isSecureContext
  useEffect(() => {
    let active = true,
      loading = false,
      queued = false
    let previous: Set<number> | undefined
    const sync = async () => {
      if (loading) {
        queued = true
        return
      }
      loading = true
      try {
        const list = await api<Update[]>('account/updates')
        if (!active) return
        setItems(list)
        setError('')
        if (previous && list.some((row) => !previous!.has(row.id))) {
          window.dispatchEvent(new Event('submission-updated'))
          setUnread(true)
          if (alerts.current && document.hidden) {
            try {
              new Notification('Sahara', {
                body: 'A submission has changed. Open Sahara for details.',
                tag: 'sahara',
              })
            } catch {
              setWarning('Desktop alerts are unavailable on this device.')
              alerts.current = false
              setDesktop(false)
            }
          }
        }
        previous = new Set(list.map((row) => row.id))
      } catch (e) {
        if (active) setError(message(e))
      } finally {
        loading = false
        if (queued && active) {
          queued = false
          void sync()
        }
      }
    }
    void sync()
    const stream = typeof EventSource === 'undefined' ? null : new EventSource('/api/account/stream')
    if (stream) stream.onmessage = sync
    const timer = setInterval(sync, 30000)
    document.addEventListener('visibilitychange', sync)
    return () => {
      active = false
      stream?.close()
      clearInterval(timer)
      document.removeEventListener('visibilitychange', sync)
    }
  }, [])
  async function toggle() {
    setWarning('')
    if (!alerts.current) {
      try {
        if ((await Notification.requestPermission()) !== 'granted') {
          setWarning('Allow notifications in your browser settings.')
          return
        }
      } catch {
        setWarning('This browser does not support desktop alerts.')
        return
      }
    }
    alerts.current = !alerts.current
    setDesktop(alerts.current)
  }
  return (
    <>
      <button onClick={() => setOpen(true)} aria-label="Recent updates">
        Updates{unread ? ' •' : ''}
      </button>
      {open && (
        <Modal
          title="Recent updates"
          close={() => {
            setOpen(false)
            setUnread(false)
          }}
        >
          {showDesktop && (
            <>
              <button aria-pressed={desktop} onClick={toggle}>
                {desktop ? 'Turn off desktop alerts' : 'Enable desktop alerts'}
              </button>
              <small>Alerts work while this tab is open and in the background.</small>
            </>
          )}
          {warning && <p role="status">{warning}</p>}
          {error ? (
            <p role="alert">{error}</p>
          ) : !items.length ? (
            <p>No updates yet.</p>
          ) : (
            <ol className="inbox">
              {items.map((row) => (
                <li key={row.id}>
                  <strong>Submission #{row.submissionId}</strong> ·{' '}
                  {row.action.toLowerCase().replaceAll('_', ' ')}
                  <small>{new Date(row.createdAt).toLocaleString()}</small>
                </li>
              ))}
            </ol>
          )}
        </Modal>
      )}
    </>
  )
}
