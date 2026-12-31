import { useEffect, useState } from 'react'
import { api, message } from './api'
import { RecordMap } from './Map'
import {
  actions,
  age,
  available,
  code,
  distance,
  items,
  priorities,
  states,
  offset,
  type RequestRow,
  type Supply,
  type Selection,
  type Log,
} from './domain'
import { Modal, Options, StockForm, useSubmit } from './Forms'
import { Icon } from './Icons'

type Open = (row: Selection) => void
export function Badge({ value }: { value: string }) {
  const labels: Record<string, string> = {
    ...states,
    ...priorities,
    ACTIVE: 'Active',
    PAUSED: 'Paused',
    EMPTY: 'Depleted',
  }
  return <span className={'badge ' + value}>{labels[value]}</span>
}
export function Timeline({ events, open }: { events: Log[]; open: Open }) {
  return (
    <div className="timeline">
      {events.length === 0 ? (
        <p>No activity recorded.</p>
      ) : (
        events.map((e) => {
          const row: Selection | null = e.requestId
            ? { kind: 'requests', id: e.requestId }
            : e.supplyId
              ? { kind: 'supplies', id: e.supplyId }
              : null
          return (
            <article key={e.id}>
              <span className={'dot ' + e.action} />
              <div>
                <strong>{e.action.replaceAll('_', ' ').toLowerCase()}</strong>
                {row && (
                  <button className="link mono" onClick={() => open(row)}>
                    {code(row)}
                  </button>
                )}
                <small>
                  {e.actor}
                  {e.detail ? ' · ' + e.detail : ''}
                  {e.requestId && e.supplyId ? ' · ' + code({ id: e.supplyId, kind: 'supplies' }) : ''}
                </small>
              </div>
              <time title={new Date(e.occurredAt).toLocaleString()}>{age(e.occurredAt)}</time>
            </article>
          )
        })
      )}
    </div>
  )
}
const verbs: Record<string, string> = {
  PRIORITY: 'Change priority',
  RETURN: 'Confirm return',
  DISPATCH: 'Confirm dispatch',
  DELIVER: 'Confirm delivery',
  SWAP: 'Switch suppliers',
  RELEASE: 'Release and requeue',
  CANCEL: 'Cancel request',
}
const descriptions: Record<string, string> = {
  PRIORITY: 'Record the verified change to the situation.',
  RETURN:
    'Use only after all units have physically returned to their providers in usable condition. This will return stock and seek a different source.',
  DISPATCH:
    'Verify the route and collection with every provider. Confirm only when all goods leave together.',
  DELIVER:
    'Confirm receipt at the destination. This will consume the reserved units and close the request.',
  SWAP: 'Confirm that nothing has left the current suppliers. Switch all sources only if other suppliers can cover the entire request. Otherwise keep the reservation.',
  RELEASE:
    'This returns the reservation and excludes all current sources from future matches for this request.',
  CANCEL: 'This permanently closes the request and returns any reserved units.',
}
function Match({ job, supply, open }: { job: RequestRow; supply: Supply; open: Open }) {
  const delta = offset(job.location, supply.location)
  const scale = 62 / Math.max(0.001, Math.hypot(delta.x, delta.y))
  const x = 80 + scale * delta.x,
    y = 80 + scale * delta.y
  return (
    <div className="match">
      <svg
        viewBox="0 0 160 160"
        role="img"
        aria-label="Relative bearing from request to supply, north up"
      >
        <circle cx="80" cy="80" r="62" />
        <circle cx="80" cy="80" r="31" />
        <path d="M80 18V142M18 80H142" />
        <text x="76" y="12">
          N
        </text>
        <path className="route" d={'M80 80L' + x + ' ' + y} />
        <circle className="origin" cx="80" cy="80" r="6" />
        <rect x={x - 5} y={y - 5} width="10" height="10" />
      </svg>
      <div>
        <small>Assigned supply · {distance(job.distanceM!)} direct</small>
        <button className="link" onClick={() => open({ kind: 'supplies', id: supply.id })}>
          {supply.label}
          <Icon name="next" size={14} />
        </button>
        <span>{supply.location.site}</span>
        <small>
          {supply.location.lat}, {supply.location.lon}
        </small>
      </div>
    </div>
  )
}
type Part = { supply: Supply; quantity: number; distanceM: number }
type Detail = { row: RequestRow | Supply; events: Log[]; parts: Part[]; contact?: string }
export function Details({
  selection,
  close,
  write,
  open,
  done,
}: {
  selection: Selection
  close: () => void
  write: boolean
  open: Open
  done: () => void
}) {
  const [data, setData] = useState<Detail>()
  const [error, setError] = useState('')
  const [rev, setRev] = useState(0)
  const [action, setAction] = useState('')
  const [viewMap, setViewMap] = useState(false)
  const { busy, alert, submit } = useSubmit()
  const path = selection.kind + '/' + selection.id
  function refresh() {
    setRev((v) => v + 1)
    setAction('')
    setError('')
    setData(undefined)
  }
  useEffect(() => {
    let current = true
    async function load() {
      const [row, events] = await Promise.all([
        api<RequestRow | Supply>(path),
        api<Log[]>(
          'events?' + (selection.kind === 'requests' ? 'request' : 'supply') + '=' + selection.id,
        ),
      ])
      const parts =
        'supplyId' in row && row.supplyId
          ? await api<Part[]>(path + '/allocations?version=' + row.version)
          : []
      const info = write
        ? await api<{ contact: string }[]>(
            'review/contact?' +
              (selection.kind === 'requests' ? 'request' : 'supply') +
              '=' +
              selection.id,
          )
        : []
      if (current) setData({ row, events, parts, contact: info[0]?.contact })
    }
    load().catch((e) => {
      if (current) setError(message(e))
    })
    return () => {
      current = false
    }
  }, [path, rev])
  const row = data?.row
  useEffect(() => {
    if (!row || !('state' in row) || row.state !== 'WAITING' || action || viewMap) return
    const timer = setInterval(async () => {
      if (document.hidden) return
      try {
        const latest = await api<RequestRow>(path)
        if (latest.version !== row.version) setRev((v) => v + 1)
      } catch (e) {
        setError(message(e))
      }
    }, 4000)
    return () => clearInterval(timer)
  }, [row, action, viewMap, path])
  return (
    <Modal title={code(selection)} close={close}>
      {error ? (
        <p className="alert">{error}</p>
      ) : !row ? (
        <p>Loading…</p>
      ) : (
        <>
          <div className="row">
            <h2>{row.label}</h2>
            <button className="bare" onClick={refresh} aria-label="Refresh details">
              <Icon name="refresh" />
            </button>
          </div>
          <p>
            {row.location.site} · {row.location.lat}, {row.location.lon}
          </p>
          {data?.contact && <p className="notice">Callback · {data.contact}</p>}
          <details onToggle={(e) => setViewMap(e.currentTarget.open)}>
            <summary>View location on map</summary>
            {viewMap && <RecordMap row={row} supplies={data?.parts.map((p) => p.supply)} />}
          </details>
          {'state' in row ? (
            <>
              <div className="row">
                <Badge value={row.state} />
                <Badge value={row.priority} />
              </div>
              <p>
                {row.quantity} × {items[row.item]} · {row.radiusKm} km radius
              </p>
              {data?.parts.map((part) => (
                <div key={part.supply.id}>
                  <strong>
                    {part.quantity} × {items[row.item]}
                    {!part.supply.active && row.state === 'RESERVED' ? ' · Supply paused' : ''}
                  </strong>
                  {part.supply.expiresAt && (
                    <small>Pickup deadline · {new Date(part.supply.expiresAt).toLocaleString()}</small>
                  )}
                  <Match job={{ ...row, distanceM: part.distanceM }} supply={part.supply} open={open} />
                </div>
              ))}
              {data && data.parts.length > 1 && (
                <p className="notice">
                  This is one combined handoff. Confirm every pickup before dispatch. Release or return
                  applies to all sources.
                </p>
              )}
              {row.state === 'WAITING' && (
                <p className="notice">
                  Looking for enough active stock inside the search radius. Check nearby stock if the
                  wait continues.
                </p>
              )}
              {write &&
                (!action ? (
                  <div className="actions">
                    {[...actions(row.state), ...(row.state === 'WAITING' ? ['PRIORITY'] : [])].map(
                      (a, i) => (
                        <button
                          key={a}
                          className={a === 'CANCEL' ? 'danger' : i === 0 ? 'primary' : ''}
                          onClick={() => setAction(a)}
                        >
                          {verbs[a]}
                        </button>
                      ),
                    )}
                  </div>
                ) : (
                  <form
                    onSubmit={submit(async (d) => {
                      if (action === 'PRIORITY')
                        await api(path + '/priority', {
                          priority: d.priority,
                          version: row.version,
                          reason: d.reason,
                        })
                      else await api(path, { action, version: row.version, reason: d.reason || '' })
                      done()
                    })}
                  >
                    <p>{descriptions[action]}</p>
                    {action === 'PRIORITY' && (
                      <label>
                        New priority
                        <select name="priority" required defaultValue="">
                          <option disabled value="">
                            Choose a different priority
                          </option>
                          <Options
                            options={Object.fromEntries(
                              Object.entries(priorities).filter(([key]) => key !== row.priority),
                            )}
                          />
                        </select>
                      </label>
                    )}
                    <label>
                      {['SWAP', 'RELEASE', 'CANCEL', 'RETURN', 'PRIORITY'].includes(action)
                        ? 'Reason'
                        : 'Handoff note (optional)'}
                      <input
                        name="reason"
                        required={['SWAP', 'RELEASE', 'CANCEL', 'RETURN', 'PRIORITY'].includes(action)}
                        maxLength={action === 'PRIORITY' ? 200 : 240}
                      />
                    </label>
                    {alert}
                    <div className="actions">
                      <button type="button" onClick={refresh}>
                        Back
                      </button>
                      <button className="primary" disabled={busy}>
                        {verbs[action]}
                      </button>
                    </div>
                  </form>
                ))}
            </>
          ) : (
            <>
              {row.expiresAt && <p>Pickup deadline · {new Date(row.expiresAt).toLocaleString()}</p>}
              <Badge
                value={
                  row.expiresAt && Date.parse(row.expiresAt) <= Date.now()
                    ? 'EXPIRED'
                    : !row.active
                      ? 'PAUSED'
                      : available(row)
                        ? 'ACTIVE'
                        : 'EMPTY'
                }
              />
              <p>
                {items[row.item]} · {available(row)} available · {row.reserved} reserved ·{' '}
                {row.delivered} delivered
              </p>
              {write && (!row.expiresAt || Date.parse(row.expiresAt) > Date.now()) && (
                <StockForm row={row} done={done} />
              )}
            </>
          )}
          <h3>Recent activity</h3>
          <Timeline events={data!.events} open={open} />
        </>
      )}
    </Modal>
  )
}
