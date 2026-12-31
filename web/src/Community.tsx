import { Updates } from './Updates'
import { Protection } from './Protection'
import { useEffect, useState } from 'react'
import { Brand, Icon } from './Icons'
import { api, message } from './api'
import { age, code, items, priorities, type User, type RequestRow, type Supply } from './domain'
import { AccountForm, Modal, Intake, StockForm, useSubmit, TravelFields, routeValues } from './Forms'
import { Badge } from './Details'

type Card = {
  id: number
  kind: 'REQUEST' | 'SUPPLY'
  owner: string
  contact: string
  body: RequestRow | Supply
  decision: 'PENDING' | 'APPROVED' | 'DECLINED' | 'WITHDRAWN'
  note: string
  createdAt: string
  requestId: number | null
  supplyId: number | null
  state: RequestRow['state'] | null
  version: number
  total: number
  reserved: number
  delivered: number
  active: boolean
}
type Pickup = { pickupId: number } & Pick<RequestRow, 'id' | 'supplyId' | 'item' | 'quantity' | 'state'>
const decisions = {
  PENDING: 'Awaiting review',
  DECLINED: 'Declined',
  WITHDRAWN: 'Withdrawn',
  APPROVED: 'Approved',
}

const statusHelp = {
  WAITING: 'We’re looking for a provider with enough stock in your area.',
  RESERVED: 'Stock is set aside. Wait for the dispatch team to confirm the handoff.',
  DISPATCHED: 'Your supplies are on the way. Keep your phone or email available.',
  DELIVERED: 'The dispatch team has confirmed delivery.',
  CANCELLED: 'This request is closed.',
}
const confirmText: Record<string, string> = {
  Approve: 'Approve submission',
  Decline: 'Decline submission',
  Withdraw: 'Withdraw submission',
  'Cancel request': 'Yes, cancel request',
}

function Submission({ card, review, refresh }: { card: Card; review: boolean; refresh: () => void }) {
  const [action, setAction] = useState('')
  const { busy, alert, submit } = useSubmit()
  const { body, decision, supplyId, requestId, state } = card
  const deadline = 'expiresAt' in body && body.expiresAt ? new Date(body.expiresAt) : undefined
  const expired = !!deadline && deadline.getTime() <= Date.now()
  const stock = card.total - card.reserved - card.delivered
  function close() {
    setAction('')
    refresh()
  }
  return (
    <article className="panel submission">
      <div className="split">
        <span className="eyebrow">
          {card.kind} #{card.id} · {age(card.createdAt)}
        </span>
        {state ? (
          <Badge value={state} />
        ) : supplyId ? (
          <Badge
            value={expired ? 'EXPIRED' : card.active ? (stock > 0 ? 'ACTIVE' : 'EMPTY') : 'PAUSED'}
          />
        ) : (
          <b>{decisions[decision]}</b>
        )}
      </div>
      <h2>{body.label}</h2>
      {!review && state && <p className="next-step">{statusHelp[state]}</p>}
      {!review && decision === 'PENDING' && (
        <p className="next-step">The dispatch team will check your details before matching.</p>
      )}
      <p>
        {'quantity' in body ? body.quantity : (card.total ?? body.total)} × {items[body.item]}{' '}
        {'priority' in body ? ' · ' + priorities[body.priority] + ' · ' + body.radiusKm + ' km' : ''}
      </p>
      <p>{body.location.site}</p>
      {deadline && <p>Pickup deadline · {deadline.toLocaleString()}</p>}
      <details>
        <summary>Location and callback details</summary>
        <p>
          Latitude {body.location.lat} · Longitude {body.location.lon}
        </p>
        <p>{card.contact}</p>
      </details>
      {review && <p className="notice">Submitted by {card.owner}</p>}
      {card.note && <p className="notice">Dispatch team · {card.note}</p>}
      {requestId && <small>Request {code({ kind: 'requests', id: requestId })}</small>}
      {supplyId && (
        <p>
          {code({ kind: 'supplies', id: supplyId })} · {expired ? 0 : stock} available · {card.reserved}{' '}
          reserved · {card.delivered} delivered
        </p>
      )}
      <div className="actions">
        {review ? (
          <>
            <button className="primary" disabled={expired} onClick={() => setAction('Approve')}>
              Approve
            </button>
            <button onClick={() => setAction('Decline')}>Decline</button>
          </>
        ) : (
          <>
            {decision === 'PENDING' && <button onClick={() => setAction('Withdraw')}>Withdraw</button>}
            {(state === 'WAITING' || state === 'RESERVED') && (
              <button onClick={() => setAction('Cancel request')}>Cancel request</button>
            )}
            {supplyId && !expired && (
              <button onClick={() => setAction('Manage inventory')}>Manage inventory</button>
            )}
          </>
        )}
      </div>
      {action && (
        <Modal title={action + ' · #' + card.id} close={() => setAction('')}>
          {action === 'Manage inventory' ? (
            <StockForm
              community
              row={{
                ...body,
                id: supplyId!,
                active: card.active,
                total: card.total,
                reserved: card.reserved,
                delivered: card.delivered,
                version: card.version,
              }}
              done={close}
            />
          ) : (
            <form
              onSubmit={submit(async (d) => {
                if (review)
                  await api('review/' + card.id, {
                    approve: action === 'Approve',
                    note: d.note,
                    routes: routeValues(d),
                  })
                else if (requestId)
                  await api('mine/requests/' + requestId + '/cancel', {
                    version: card.version,
                    reason: d.note,
                  })
                else await api('mine/' + card.id + '/withdraw', {})
                close()
              })}
            >
              <strong>
                {body.label} · {body.location.site}
              </strong>
              <p>
                {review
                  ? 'Verify the contact, location and quantity first. Your note will be visible to the account holder.'
                  : 'This will close your submission.'}
              </p>
              {review && action === 'Approve' && card.kind === 'REQUEST' && <TravelFields />}
              {(review || requestId) && (
                <label>
                  {review ? 'Decision note' : 'Reason'}
                  <input name="note" required maxLength={200} />
                </label>
              )}
              {alert}
              <div className="actions">
                <button type="button" onClick={() => setAction('')}>
                  Back
                </button>
                <button className={action === 'Approve' ? 'primary' : 'danger'} disabled={busy}>
                  {confirmText[action]}
                </button>
              </div>
            </form>
          )}
        </Modal>
      )}
    </article>
  )
}

export function Board({ mode, cycle = 0 }: { mode: 'review' | 'mine' | 'pickups'; cycle?: number }) {
  const [rows, setRows] = useState<(Card | Pickup)[]>()
  const [pages, setPages] = useState<number[]>([])
  const [update, setUpdate] = useState(0)
  const [error, setError] = useState('')
  const review = mode === 'review'
  useEffect(() => {
    let live = true,
      busy = false
    async function load() {
      if (document.hidden || busy) return
      busy = true
      const url = mode === 'pickups' ? 'mine/supplies/pickups' : mode
      try {
        const result = await api<(Card | Pickup)[]>(
          url + (pages.length ? (review ? '?after=' : '?before=') + pages.at(-1) : ''),
        )
        if (live) {
          setRows(result)
          setError('')
        }
      } catch (e) {
        if (live) setError(message(e))
      } finally {
        busy = false
      }
    }
    void load()
    const timer = setInterval(load, 10000)
    window.addEventListener('submission-updated', load)
    document.addEventListener('visibilitychange', load)
    return () => {
      live = false
      clearInterval(timer)
      window.removeEventListener('submission-updated', load)
      document.removeEventListener('visibilitychange', load)
    }
  }, [mode, cycle, pages, update])
  function go(next: number[]) {
    setRows(undefined)
    setPages(next)
  }
  return (
    <>
      {error && <div className="alert">{error}</div>}
      {!rows && !error && <p>Loading…</p>}
      {rows && rows.length === 0 && (
        <div className="panel empty">
          <Icon name="requests" size={32} />
          <h3>
            {review
              ? 'Review queue clear'
              : mode === 'pickups'
                ? 'No pickups scheduled'
                : 'No submissions yet'}
          </h3>
          <p>
            {review
              ? 'New requests and offers will appear here.'
              : mode === 'pickups'
                ? 'Reserved and dispatched stock will appear here.'
                : 'New submissions and status updates will appear here.'}
          </p>
        </div>
      )}
      <div className="cards">
        {rows?.slice(0, 25).map((row) =>
          'body' in row ? (
            <Submission
              key={row.id}
              card={row}
              review={review}
              refresh={() => setUpdate((v) => v + 1)}
            />
          ) : (
            <article key={row.pickupId} className="panel submission">
              <Badge value={row.state} />
              <h3>
                {row.quantity} × {items[row.item]}
              </h3>
              <p>
                {code({ kind: 'supplies', id: row.supplyId! })} · Pickup for{' '}
                {code({ kind: 'requests', id: row.id })}
              </p>
              <small>Coordinate handoff with the dispatch team.</small>
            </article>
          ),
        )}
      </div>
      {rows && (pages.length > 0 || rows.length > 25) && (
        <div className="pager">
          <button disabled={!pages.length} onClick={() => go(pages.slice(0, -1))}>
            Previous
          </button>
          <button
            disabled={rows.length <= 25}
            onClick={() => go([...pages, 'pickupId' in rows[24] ? rows[24].pickupId : rows[24].id])}
          >
            Next
          </button>
        </div>
      )}
    </>
  )
}

export function Portal({ user, leave }: { user: User; leave: (notice?: string) => void }) {
  const provider = user.role === 'PROVIDER'
  const [mode, setMode] = useState<'mine' | 'pickups'>('mine')
  const [cycle, setCycle] = useState(0)
  const [modal, setModal] = useState('')
  const { run, alert } = useSubmit()
  return (
    <main className="portal">
      <header>
        <Brand />
        <span>{user.login}</span>
        <button
          className="bare"
          aria-label="Change password"
          onClick={() => setModal('Change password')}
        >
          <Icon name="key" />
        </button>
        <button
          className="bare"
          onClick={() =>
            run(async () => {
              await api('session', null)
              leave()
            })
          }
        >
          <Icon name="exit" />
          Sign out
        </button>
      </header>
      <section className="workspace">
        {alert}
        <div className="heading">
          <div>
            <small className="eyebrow">{provider ? 'Provider' : 'Requester'} workspace</small>
            <h1>{provider ? 'My supplies' : 'My requests'}</h1>
          </div>
          <button
            className="primary"
            onClick={() => setModal(provider ? 'Offer supplies' : 'Request help')}
          >
            <Icon name="plus" />
            {provider ? 'Offer supplies' : 'Request help'}
          </button>
        </div>
        <p className="notice">
          {provider
            ? 'Only offer stock that is ready for collection. Dispatchers will confirm availability before matching.'
            : 'Sahara coordinates relief supplies. For immediate danger, contact local emergency services. Submission does not guarantee delivery.'}
        </p>
        <div className="actions portal-nav">
          <Protection />
          <Updates />
          {provider && (
            <>
              <button aria-pressed={mode === 'mine'} onClick={() => setMode('mine')}>
                My offers
              </button>
              <button aria-pressed={mode === 'pickups'} onClick={() => setMode('pickups')}>
                Active pickups
              </button>
            </>
          )}
          <button className="link" onClick={() => setCycle((c) => c + 1)}>
            <Icon name="refresh" size={14} />
            Refresh
          </button>
        </div>
        <Board key={mode + cycle} mode={mode} />
      </section>
      {modal && (
        <Modal title={modal} close={() => setModal('')}>
          {modal === 'Change password' ? (
            <AccountForm add={false} done={() => leave('Password changed. Sign in again.')} />
          ) : (
            <Intake
              supply={provider}
              community
              done={() => {
                setMode('mine')
                setCycle((v) => v + 1)
                setModal('')
              }}
            />
          )}
        </Modal>
      )}
    </main>
  )
}
