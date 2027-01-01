import { useEffect, useRef, useState } from 'react'
import { api, message } from './api'
import { Modal } from './Forms'
import { useStream } from './updatesTransport'

type Update = { id: number; submissionId: number; action: string; createdAt: string }

export function Updates() {
  const [open, setOpen] = useState(false)
  const [items, setItems] = useState<Update[]>([])
  const [error, setError] = useState('')
  const [unread, setUnread] = useState(false)
  const [desktop, setDesktop] = useState(false)
  const [warning, setWarning] = useState('')
  const alerts = useRef(false)
  const [push, setPush] = useState<{ key: string | null; subscribed: boolean }>()
  const [saving, setSaving] = useState(false)
  useEffect(() => {
    if (open && 'serviceWorker' in navigator && 'PushManager' in window)
      void api<{ key: string | null; subscribed: boolean }>('account/push')
        .then(setPush)
        .catch((e) => setWarning(message(e)))
  }, [open])
  async function togglePush() {
    if (!push || saving) return
    setSaving(true)
    setWarning('')
    try {
      if (push.subscribed) {
        await api('account/push', null)
        setPush({ ...push, subscribed: false })
        const registration = await navigator.serviceWorker.getRegistration('/')
        const existing = await registration?.pushManager.getSubscription()
        await existing?.unsubscribe()
        return
      }
      if (!push.key || (await Notification.requestPermission()) !== 'granted') {
        setWarning('Allow notifications in your browser settings.')
        return
      }
      await navigator.serviceWorker.register('/alerts.js')
      const registration = await navigator.serviceWorker.ready
      const subscription = await registration.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: push.key,
      })
      await api('account/push', { endpoint: subscription.endpoint })
      alerts.current = false
      setDesktop(false)
      setPush({ ...push, subscribed: true })
    } catch (e) {
      setWarning(
        e instanceof DOMException
          ? 'This browser could not activate background alerts. Check site permissions.'
          : message(e),
      )
    } finally {
      setSaving(false)
    }
  }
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
    const stream = useStream(location.hostname, typeof EventSource !== 'undefined')
      ? new EventSource('/api/account/stream')
      : null
    if (stream) stream.onmessage = sync
    const timer = setInterval(sync, stream ? 30000 : 5000)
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
          {showDesktop && (push?.key || push?.subscribed) && (
            <>
              <button onClick={togglePush} disabled={saving} aria-pressed={push.subscribed}>
                {push.subscribed ? 'Disable background alerts' : 'Enable background alerts'}
              </button>
              <small>
                Receive a generic notification on this device, even after closing this tab. Alerts end
                when your session ends.
              </small>
            </>
          )}
          {showDesktop && !push?.subscribed && (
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
