import { useState, useEffect, useRef } from 'react'
import { createRoot } from 'react-dom/client'
import { api, ApiError, message } from './api'
import {
  age,
  available,
  code,
  items,
  parseCode,
  priorities,
  states,
  type User,
  type Stats,
  type RequestRow,
  type Supply,
  type Log,
  type Selection,
} from './domain'
import { Brand, Icon } from './Icons'
import { Login, Modal, Options, Intake, AccountForm, useSubmit } from './Forms'
import { Details, Timeline, Badge } from './Details'
import './style.css'
import { Portal, Board } from './Community'
import { Coverage } from './Map'

import { Protection, Settings } from './Protection'
import { Reports } from './Reports'

const pages = {
  grid: 'Overview',
  review: 'Review queue',
  requests: 'Requests',
  supplies: 'Supplies',
  pin: 'Coverage map',
  history: 'Activity',
  reports: 'Reports',
  team: 'Team',
}
type Page = keyof typeof pages
type Dialog = 'request' | 'supply' | 'account' | 'password' | Selection | null
type Snapshot = { jobs: RequestRow[]; supplies: Supply[]; events: Log[]; team: User[]; stats?: Stats }
const size = 25

function Console({ user, leave }: { user: User; leave: (notice?: string) => void }) {
  const [page, setPage] = useState<Page>('grid')
  const [modal, setModal] = useState<Dialog>(null)
  const [recovery, setRecovery] = useState<{ login: string; code: string }>()
  const [prefix, setPrefix] = useState('')
  const [menu, setMenu] = useState(false)
  const [filters, setFilters] = useState<Record<string, string>>({})
  const [cursors, setCursors] = useState<number[]>([])
  const [data, setData] = useState<Snapshot>()
  const [error, setError] = useState('')
  const [toast, setToast] = useState('')
  const [cycle, setCycle] = useState(0)
  const [updated, setUpdated] = useState<Date>()
  const { busy, alert, run } = useSubmit()
  const generation = useRef(0)
  const write = user.role !== 'OBSERVER'
  const home = page === 'grid',
    stock = page === 'supplies'
  function navigate(next: Page, filter: Record<string, string> = {}) {
    setPage(next)
    setData(undefined)
    setCursors([])
    setFilters(filter)
    setMenu(false)
    setError('')
  }
  function refresh() {
    setCycle((c) => c + 1)
  }
  function done(text: string) {
    setModal(null)
    setToast(text)
    refresh()
  }
  useEffect(() => {
    if (toast) {
      const t = setTimeout(() => setToast(''), 4500)
      return () => clearTimeout(t)
    }
  }, [toast])
  useEffect(() => {
    const id = ++generation.current
    let running = false
    async function load() {
      if (running || document.hidden) return
      running = true
      const query = new URLSearchParams({ limit: String(size + 1) })
      for (const [k, v] of Object.entries(filters)) if (v) query.set(k, v)
      if (cursors.length) query.set('before', String(cursors.at(-1)))
      try {
        const [jobs, supplies, events, team, stats] = await Promise.all([
          home || page === 'requests' ? api<RequestRow[]>('requests?' + (home ? 'limit=8' : query)) : [],
          stock ? api<Supply[]>('supplies?' + query) : [],
          home || page === 'history' ? api<Log[]>('events?' + (home ? 'limit=7' : query)) : [],
          page === 'team' ? api<User[]>('team?prefix=' + encodeURIComponent(prefix)) : [],
          home ? api<Stats>('summary') : undefined,
        ])
        if (id === generation.current) {
          setData({ jobs, supplies, events, team, stats })
          setUpdated(new Date())
          setError('')
        }
      } catch (e) {
        if (id === generation.current) setError(message(e))
      } finally {
        running = false
      }
    }
    void load()
    const timer = setInterval(load, 10000)
    document.addEventListener('visibilitychange', load)
    return () => {
      generation.current++
      clearInterval(timer)
      document.removeEventListener('visibilitychange', load)
    }
  }, [page, filters, cursors, cycle, prefix])
  const rows = stock ? data?.supplies : page === 'history' ? data?.events : data?.jobs
  const stats = data?.stats
  const active = stats ? stats.waiting + stats.reserved + stats.dispatched : 0
  const breakdown = stats
    ? [
        { name: 'Waiting', n: stats.waiting, state: 'WAITING' },
        { name: 'Reserved', n: stats.reserved, state: 'RESERVED' },
        { name: 'In transit', n: stats.dispatched, state: 'DISPATCHED' },
      ]
    : []
  function filter(key: string, label: string, values: Record<string, string>) {
    return (
      <select
        aria-label={label}
        value={filters[key] || ''}
        onChange={(e) => navigate(page, { ...filters, [key]: e.target.value })}
      >
        <option value="">{label}</option>
        <Options options={values} />
      </select>
    )
  }
  return (
    <div className="shell">
      {menu && <button className="shade" onClick={() => setMenu(false)} aria-label="Close menu" />}
      <aside className={'sidebar ' + (menu ? 'show' : '')}>
        <Brand />
        <small className="eyebrow">Operations</small>
        <nav>
          {(Object.keys(pages) as Page[])
            .filter((key) => (key !== 'team' || user.role === 'ADMIN') && (key !== 'review' || write))
            .map((key) => (
              <button
                key={key}
                aria-current={page === key ? 'page' : undefined}
                onClick={() => navigate(key)}
              >
                <Icon name={key} />
                {pages[key]}
              </button>
            ))}
        </nav>
        <Protection />
        <div className="identity">
          <span>{user.login[0].toUpperCase()}</span>
          <div>
            {user.login}
            <small>{user.role.toLowerCase()}</small>
          </div>
        </div>
        <button
          onClick={() => {
            setMenu(false)
            setModal('password')
          }}
        >
          <Icon name="key" />
          Change password
        </button>
        <button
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
      </aside>
      <main>
        <header>
          <button className="bare mobile" aria-label="Menu" onClick={() => setMenu(true)}>
            <Icon name="menu" />
          </button>
          <form
            className="search"
            onSubmit={(e) => {
              e.preventDefault()
              const value = String(new FormData(e.currentTarget).get('id'))
              const target = parseCode(value, stock ? 'supplies' : 'requests')
              if (target) {
                setModal(target)
                e.currentTarget.reset()
              } else setToast('Enter a reference such as RQ-0001 or SP-0001.')
            }}
          >
            <Icon name="search" />
            <input
              aria-label="Find by reference"
              name="id"
              placeholder="Find by ID, e.g. RQ-0001"
              required
            />
          </form>
          <div className="sync">
            <i className={error ? 'off' : ''} />
            {error
              ? 'Offline'
              : updated
                ? 'Synced ' + updated.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
                : 'Connecting'}
          </div>
          <button className="bare" aria-label="Refresh" onClick={refresh}>
            <Icon name="refresh" size={16} />
          </button>
        </header>
        <section className="workspace">
          <div className="heading">
            <div>
              <h1>{home ? 'Dispatch overview' : pages[page]}</h1>
            </div>
            <div className="actions">
              {page === 'team' ? (
                <button className="primary" onClick={() => setModal('account')}>
                  <Icon name="plus" />
                  Add member
                </button>
              ) : (
                write && (
                  <>
                    <button onClick={() => setModal('supply')}>
                      <Icon name="supplies" />
                      Add supply
                    </button>
                    <button className="primary" onClick={() => setModal('request')}>
                      <Icon name="plus" />
                      New request
                    </button>
                  </>
                )
              )}
            </div>
          </div>
          {error && (
            <div className="alert" role="alert">
              {error} {data ? 'Showing last known data.' : ''}
            </div>
          )}
          {alert}
          {home && stats && (
            <>
              <div className="dispatch">
                <section className="volume">
                  <div className="volume-title">
                    <h2>
                      {active.toLocaleString()} active {active === 1 ? 'request' : 'requests'}
                    </h2>
                    <button className="link" onClick={() => navigate('requests', { window: 'TODAY' })}>
                      {stats.deliveredToday.toLocaleString()} delivered today
                    </button>
                  </div>
                  <div className="proportion" aria-hidden="true">
                    {breakdown
                      .filter((row) => row.n > 0)
                      .map((row) => (
                        <span key={row.state} className={'phase-' + row.state} style={{ flex: row.n }} />
                      ))}
                  </div>
                  <div className="breakdown">
                    {breakdown.map((row) => (
                      <button key={row.state} onClick={() => navigate('requests', { state: row.state })}>
                        <i className={'phase-' + row.state} />
                        {row.name} <b>{row.n.toLocaleString()}</b>
                      </button>
                    ))}
                  </div>
                </section>
                <section className="attention">
                  <h2>Needs attention</h2>
                  {stats.urgent > 0 && (
                    <button
                      className="urgent-link"
                      onClick={() => navigate('requests', { state: 'WAITING', priority: 'URGENT' })}
                    >
                      <b>{stats.urgent}</b>Urgent and waiting
                      <Icon name="next" size={14} />
                    </button>
                  )}
                  {write && stats.pending > 0 && (
                    <button onClick={() => navigate('review')}>
                      <b>{stats.pending}</b>Awaiting review
                      <Icon name="next" size={14} />
                    </button>
                  )}
                  {stats.overdue > 0 && (
                    <button onClick={() => navigate('requests', { window: 'OVERDUE' })}>
                      <b>{stats.overdue}</b>Waiting over 15 min
                      <Icon name="next" size={14} />
                    </button>
                  )}
                  {stats.stale > 0 && (
                    <button onClick={() => navigate('requests', { window: 'STALE' })}>
                      <b>{stats.stale}</b>Reserved over 30 min
                      <Icon name="next" size={14} />
                    </button>
                  )}
                  {!(stats.urgent || stats.overdue || stats.stale || (write && stats.pending)) && (
                    <p>
                      <Icon name="check" />
                      No outstanding alerts
                    </p>
                  )}
                </section>
              </div>
              <div className="supply-line">
                <button className="link" onClick={() => navigate('supplies', { available: 'true' })}>
                  <Icon name="supplies" size={16} />
                  {stats.availableSites} available {stats.availableSites === 1 ? 'listing' : 'listings'}
                </button>
                <button className="link" onClick={() => navigate('pin')}>
                  View map
                  <Icon name="arrow" size={14} />
                </button>
              </div>
            </>
          )}
          {(stock || page === 'requests') && (
            <div className="filters">
              {filter('item', 'All items', items)}
              {stock ? (
                filter('available', 'All availability', { true: 'Available only' })
              ) : (
                <>
                  {filter('state', 'All statuses', states)}
                  {filter('priority', 'All priorities', priorities)}
                  {filter('window', 'Any time', {
                    OVERDUE: 'Waiting over 15 min',
                    STALE: 'Reserved over 30 min',
                    TODAY: 'Delivered today (UTC)',
                  })}
                </>
              )}
              <button className="link" onClick={() => navigate(page)}>
                Reset
              </button>
            </div>
          )}
          {page === 'reports' && (
            <Reports admin={user.role === 'ADMIN'} write={write} cycle={cycle} open={setModal} />
          )}
          {page === 'review' && <Board mode="review" cycle={cycle} />}
          {page === 'pin' && <Coverage open={setModal} cycle={cycle} />}
          {page !== 'review' && !data && !error && <p role="status">Loading records…</p>}
          {data && (
            <div className={home ? 'overview' : ''}>
              {(home || stock || page === 'requests') && (
                <section className="panel">
                  {home && (
                    <div className="split">
                      <h2>Latest requests</h2>
                      <button className="link" onClick={() => navigate('requests')}>
                        View all
                        <Icon name="next" size={14} />
                      </button>
                    </div>
                  )}
                  {rows?.length ? (
                    <div className="table">
                      <table>
                        <thead>
                          <tr>
                            <th>{stock ? 'Provider' : 'Request'}</th>
                            <th>Item</th>
                            <th>{stock ? 'Available' : 'Priority'}</th>
                            <th>Status</th>
                            {!home && <th>Created</th>}
                            <th />
                          </tr>
                        </thead>
                        <tbody>
                          {(stock ? data.supplies : data.jobs).slice(0, size).map((r) => {
                            const ref: Selection = { kind: stock ? 'supplies' : 'requests', id: r.id }
                            return (
                              <tr key={r.id} onClick={() => setModal(ref)}>
                                <td>
                                  <button className="rowlink">{r.label}</button>
                                  <small>
                                    {code(ref)} · {r.location.site}
                                  </small>
                                </td>
                                <td>
                                  {'quantity' in r ? r.quantity + ' × ' : ''}
                                  {items[r.item]}
                                </td>
                                {'state' in r ? (
                                  <>
                                    <td>
                                      <Badge value={r.priority} />
                                    </td>
                                    <td>
                                      <Badge value={r.state} />
                                    </td>
                                  </>
                                ) : (
                                  <>
                                    <td>
                                      {available(r)} / {r.total}
                                    </td>
                                    <td>
                                      <Badge
                                        value={!r.active ? 'PAUSED' : available(r) ? 'ACTIVE' : 'EMPTY'}
                                      />
                                    </td>
                                  </>
                                )}
                                {!home && (
                                  <td title={new Date(r.createdAt).toLocaleString()}>
                                    {age(r.createdAt)}
                                  </td>
                                )}
                                <td>
                                  <Icon name="next" size={14} />
                                </td>
                              </tr>
                            )
                          })}
                        </tbody>
                      </table>
                    </div>
                  ) : (
                    <div className="empty">
                      <Icon name={stock ? 'supplies' : 'requests'} size={30} />
                      <h3>No {stock ? 'supplies' : 'requests'} here</h3>
                      <p>
                        {Object.values(filters).some(Boolean)
                          ? 'Try adjusting your filters.'
                          : write
                            ? stock
                              ? 'Add a provider to make stock available.'
                              : 'Create a request to start matching.'
                            : 'Records will appear here when added.'}
                      </p>
                    </div>
                  )}
                </section>
              )}
              {(home || page === 'history') && (
                <section className="panel">
                  <div className="split">
                    <h2>{home ? 'Recent activity' : 'Event log'}</h2>
                    {home && (
                      <button className="link" onClick={() => navigate('history')}>
                        View all
                        <Icon name="next" size={14} />
                      </button>
                    )}
                  </div>
                  <Timeline events={data.events.slice(0, size)} open={setModal} />
                </section>
              )}
              {page === 'team' && (
                <section className="panel">
                  <div className="member">
                    <input
                      aria-label="Search users"
                      maxLength={40}
                      placeholder="Find by username prefix"
                      value={prefix}
                      onChange={(e) => setPrefix(e.target.value)}
                    />
                    {data.team.length > 100 && (
                      <small>Showing the first 100 accounts. Narrow your search.</small>
                    )}
                    {!data.team.length && <small>No accounts found.</small>}
                  </div>
                  {data.team.slice(0, 100).map((person) => (
                    <div key={person.login} className="member">
                      <b>{person.login}</b>
                      <small>
                        {person.role} · {person.enabled ? 'Active' : 'Suspended'}
                      </small>
                      {person.login !== user.login && person.enabled && (
                        <button
                          disabled={busy}
                          onClick={() =>
                            run(async () => {
                              if (
                                !window.confirm(
                                  'Confirm you verified the identity of ' +
                                    person.login +
                                    ' before issuing a recovery code.',
                                )
                              )
                                return
                              const result = await api<{ code: string }>(
                                'team/' + person.login + '/recovery',
                                {},
                              )
                              setRecovery({ login: person.login, code: result.code })
                            })
                          }
                        >
                          Issue recovery code
                        </button>
                      )}
                      {person.login !== user.login && (
                        <button
                          disabled={busy}
                          onClick={() =>
                            run(async () => {
                              if (
                                !window.confirm(
                                  (person.enabled ? 'Suspend ' : 'Restore ') + person.login + '?',
                                )
                              )
                                return
                              await api('team/' + person.login, { enabled: !person.enabled })
                              refresh()
                            })
                          }
                        >
                          {person.enabled ? 'Suspend' : 'Restore'}
                        </button>
                      )}
                    </div>
                  ))}
                </section>
              )}
            </div>
          )}
          {rows && !home && (cursors.length > 0 || rows.length > size) && (
            <div className="pager">
              <button
                disabled={!cursors.length}
                onClick={() => {
                  setData(undefined)
                  setCursors(cursors.slice(0, -1))
                }}
              >
                Previous
              </button>
              <span>Page {cursors.length + 1}</span>
              <button
                disabled={rows.length <= size}
                onClick={() => {
                  setData(undefined)
                  setCursors([...cursors, rows[size - 1].id])
                }}
              >
                Next
              </button>
            </div>
          )}
        </section>
      </main>
      {recovery && (
        <Modal title={'Recovery for ' + recovery.login} close={() => setRecovery(undefined)}>
          <p>
            Share this single-use code privately with the verified account holder. It expires in 15
            minutes.
          </p>
          <input
            aria-label="Recovery code"
            readOnly
            value={recovery.code}
            onFocus={(e) => e.target.select()}
          />
        </Modal>
      )}
      {toast && (
        <div className="toast" role="status">
          {toast}
        </div>
      )}
      {modal &&
        (typeof modal === 'string' ? (
          <Modal
            close={() => setModal(null)}
            title={
              {
                account: 'Add team member',
                password: 'Change password',
                request: 'New request',
                supply: 'Add supply',
              }[modal]
            }
          >
            {modal === 'account' || modal === 'password' ? (
              <AccountForm
                add={modal === 'account'}
                done={() =>
                  modal === 'password'
                    ? leave('Password changed. Sign in again.')
                    : done('Team member added.')
                }
              />
            ) : (
              <Intake
                supply={modal === 'supply'}
                done={(entry) => {
                  refresh()
                  setModal({ kind: modal === 'supply' ? 'supplies' : 'requests', id: entry.id })
                }}
              />
            )}
          </Modal>
        ) : (
          <Details
            key={modal.kind + modal.id}
            selection={modal}
            close={() => setModal(null)}
            write={write}
            open={setModal}
            done={() => done('Record updated.')}
          />
        ))}
    </div>
  )
}

function App() {
  const [user, setUser] = useState<User | null>()
  const [notice, setNotice] = useState('')
  function leave(text = '') {
    setUser(null)
    setNotice(text)
  }
  useEffect(() => {
    api<User>('session')
      .then(setUser)
      .catch((e) => leave(e instanceof ApiError && e.status === 401 ? '' : message(e)))
    const expired = () => leave('Your session ended. Sign in again.')
    window.addEventListener('expired', expired)
    return () => window.removeEventListener('expired', expired)
  }, [])
  if (user === undefined)
    return (
      <div className="loading">
        <Brand />
      </div>
    )
  if (user?.enrollmentRequired)
    return (
      <main className="login">
        <section>
          <Brand />
          <h1>Protect your account</h1>
          <p>Set up an authenticator before opening the dispatch workspace.</p>
          <Settings enrollment />
          <button
            onClick={async () => {
              await api('session', null)
              leave()
            }}
          >
            Sign out
          </button>
        </section>
      </main>
    )
  if (user?.role === 'REQUESTER' || user?.role === 'PROVIDER')
    return <Portal user={user} leave={leave} />
  return user ? <Console user={user} leave={leave} /> : <Login done={setUser} notice={notice} />
}
createRoot(document.getElementById('root')!).render(<App />)
