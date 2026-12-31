import { useEffect, useRef, useState, type ReactNode, type FormEvent } from 'react'
import { api, message } from './api'
import { items, priorities, type User, type Entry, type Supply } from './domain'
import { Brand, Icon } from './Icons'
import { Picker } from './Map'

export function useSubmit() {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function run(task: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setError('')
    try {
      await task()
    } catch (e) {
      setError(message(e))
    } finally {
      setBusy(false)
    }
  }
  function submit(task: (values: Record<string, string>) => Promise<void>) {
    return (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault()
      const values = Object.fromEntries(new FormData(event.currentTarget)) as Record<string, string>
      void run(() => task(values))
    }
  }
  return {
    busy,
    run,
    submit,
    alert: error ? (
      <div className="alert" role="alert">
        {error}
      </div>
    ) : null,
  }
}

export function Modal({
  title,
  close,
  children,
}: {
  title: string
  close: () => void
  children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const el = ref.current!
    el.showModal()
    return () => el.close()
  }, [])
  return (
    <dialog ref={ref} onCancel={close} aria-label={title}>
      <div className="modal-head">
        <h2>{title}</h2>
        <button className="bare" aria-label="Close" onClick={close}>
          <Icon name="x" />
        </button>
      </div>
      {children}
    </dialog>
  )
}

export function Options({ options }: { options: Record<string, string> }) {
  return (
    <>
      {Object.entries(options).map(([value, text]) => (
        <option key={value} value={value}>
          {text}
        </option>
      ))}
    </>
  )
}

export function Login({ done, notice }: { done: (user: User) => void; notice: string }) {
  const { submit, busy, alert, run } = useSubmit()
  const [recovery, setRecovery] = useState(false)
  const [email, setEmail] = useState(false)
  const [requested, setRequested] = useState(false)
  const login = useRef<HTMLInputElement>(null)
  useEffect(() => {
    if (recovery)
      void api<boolean>('mail')
        .then(setEmail)
        .catch(() => setEmail(false))
  }, [recovery])
  const [role, setRole] = useState('')
  const [show, setShow] = useState(false)
  const [registered, setRegistered] = useState(false)
  const [recovered, setRecovered] = useState(false)
  if (recovery)
    return (
      <main className="login">
        <section>
          <Brand />
          <form
            onSubmit={submit(async (data) => {
              await api('recover', data)
              setRecovered(true)
              setRecovery(false)
            })}
          >
            <h1>Reset password</h1>
            <p>
              Enter your recovery key or a 15-minute code from your operations lead
              {email ? ' or verified email' : ''}.
            </p>
            <label>
              Username
              <input
                ref={login}
                name="login"
                autoComplete="username"
                required
                onChange={() => setRequested(false)}
              />
            </label>
            {email &&
              (requested ? (
                <p role="status">If you have a verified email, check your inbox for a 15-minute code.</p>
              ) : (
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => {
                    if (login.current?.reportValidity())
                      void run(async () => {
                        await api('forgot', { login: login.current?.value })
                        setRequested(true)
                      })
                  }}
                >
                  Request email code
                </button>
              ))}
            <label>
              Recovery code
              <input name="code" autoComplete="one-time-code" required />
            </label>
            <label>
              New password
              <input
                type="password"
                name="password"
                minLength={14}
                maxLength={64}
                autoComplete="new-password"
                required
              />
            </label>
            {alert}
            <button disabled={busy} className="primary">
              Reset password
            </button>
            <button type="button" onClick={() => setRecovery(false)}>
              Back to sign in
            </button>
          </form>
          <footer>Sahara · Relief coordination</footer>
        </section>
        <aside className="art" style={{ background: '#102f3a' }} />
      </main>
    )
  return (
    <main className="login">
      <section>
        <Brand />
        <form
          key={role}
          onSubmit={submit(async (data) => {
            if (role) {
              await api('register', { ...data, role })
              setRegistered(true)
              setRole('')
              return
            }
            done(await api<User>('session', data))
          })}
        >
          <div>
            <h1>
              {role ? (role === 'PROVIDER' ? 'Offer supplies' : 'Request help') : 'Sign in to Sahara'}
            </h1>
            <p>
              {role
                ? 'Create a ' + (role === 'PROVIDER' ? 'provider' : 'requester') + ' account.'
                : 'Track a request, offer supplies or manage dispatch.'}
            </p>
          </div>
          {alert ||
            (registered ? (
              <div className="notice" role="status">
                Account created. Sign in to continue.
              </div>
            ) : (
              notice && (
                <div role="status" className="notice">
                  {notice}
                </div>
              )
            ))}
          <label>
            Username
            <input
              name="login"
              autoComplete="username"
              autoCapitalize="none"
              required
              pattern={role ? '[a-z][a-z0-9._\\-]{2,39}' : undefined}
              maxLength={40}
            />
          </label>
          {role && (
            <small>
              Start with a lowercase letter. Use 3–40 lowercase letters, digits, periods, underscores or
              hyphens.
            </small>
          )}
          <div className="password">
            <label htmlFor="password">Password</label>
            <button type="button" className="link" aria-pressed={show} onClick={() => setShow(!show)}>
              {show ? 'Hide password' : 'Show password'}
            </button>
            <input
              type={show ? 'text' : 'password'}
              id="password"
              name="password"
              autoComplete={role ? 'new-password' : 'current-password'}
              required
              minLength={role ? 14 : 1}
              maxLength={64}
            />
          </div>
          {!role && (
            <details>
              <summary>Use authenticator or backup code</summary>
              <label>
                Second factor
                <input name="code" autoComplete="one-time-code" maxLength={64} />
              </label>
            </details>
          )}
          {role && <small>Use 14–64 characters. Keep your password private.</small>}
          {recovered && <p className="notice">Password reset. Sign in again.</p>}
          {!role && (
            <button type="button" className="link" onClick={() => setRecovery(true)}>
              Forgot password?
            </button>
          )}
          <button className="primary" disabled={busy}>
            {busy ? 'Please wait…' : role ? 'Create account' : 'Sign in'}
            <Icon name="arrow" />
          </button>
          {role ? (
            <button type="button" className="link" onClick={() => setRole('')}>
              Back to sign in
            </button>
          ) : (
            <div className="new-account">
              <p className="muted">Create an account</p>
              <div className="pair signup">
                <button
                  type="button"
                  onClick={() => {
                    setRole('REQUESTER')
                    setRegistered(false)
                  }}
                >
                  Request help
                </button>
                <button
                  type="button"
                  onClick={() => {
                    setRole('PROVIDER')
                    setRegistered(false)
                  }}
                >
                  Offer supplies
                </button>
              </div>
            </div>
          )}
        </form>
        <footer>For immediate danger, contact local emergency services.</footer>
      </section>
      <aside className="art" aria-hidden="true">
        <svg viewBox="0 0 700 850" preserveAspectRatio="xMidYMid slice">
          <defs>
            <pattern
              id="grid"
              width="42"
              height="42"
              patternUnits="userSpaceOnUse"
              patternTransform="rotate(12)"
            >
              <path d="M0 0H42V42H0Z" stroke="#609993" fill="none" opacity=".22" />
            </pattern>
            <pattern
              id="blocks"
              width="106"
              height="66"
              patternUnits="userSpaceOnUse"
              patternTransform="rotate(-33)"
            >
              <path d="M2 2H76V30H2Z M80 2H104V30H80Z M2 34H104V64H2Z" fill="#275258" opacity=".55" />
            </pattern>
          </defs>
          <rect width="700" height="850" fill="#12343d" />
          <rect width="700" height="850" fill="url(#blocks)" />
          <path
            d="M-30 10L400 30L213 300L52 353L-30 550Z M480 850L460 620L750 480V900Z"
            fill="#245550"
          />
          <rect width="700" height="850" fill="url(#grid)" />
          <path
            d="M600-20C460 211 702 253 395 432S203 591 302 900"
            fill="none"
            stroke="#0a2938"
            strokeWidth="66"
          />
          <g stroke="#61918c" strokeWidth="3" fill="none" opacity=".52">
            <path d="M-30 562L189 410L343 417L750 146M86 900L159 665L618 359L740 390M65-50L219 233L508 672L737 803M-60 209L322 295L507 171L700 191" />
            <circle cx="349" cy="416" r="210" />
            <circle cx="349" cy="416" r="270" strokeDasharray="3 10" />
          </g>
          <path
            d="M133 270L219 233L343 417L418 367L478 455L567 401L633 502"
            fill="none"
            stroke="#76ebc8"
            strokeWidth="5"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
          {[
            [133, 270],
            [343, 417],
            [633, 502],
          ].map(([x, y], i) => (
            <g key={x} transform={'translate(' + x + ' ' + y + ')'}>
              <circle r={i === 1 ? 63 : 31} fill="#65e6bb" opacity=".16" />
              <circle r={i === 1 ? 36 : 12} fill="#7beac5" stroke="#113441" strokeWidth="5" />
              {i === 1 && <path d="M-16 0H16M0-16V16" stroke="#113441" strokeWidth="10" />}
            </g>
          ))}
        </svg>
      </aside>
    </main>
  )
}

export function TravelFields() {
  const [count, setCount] = useState(0)
  return (
    <details>
      <summary>Verified travel times (optional)</summary>
      <p>
        Use recent estimates from dispatch. Confirmed routes take priority for 30 minutes within the
        search radius.
      </p>
      {Array.from({ length: count }, (_, i) => (
        <div className="pair" key={i}>
          <label>
            Supply reference
            <input
              name={'source' + i}
              placeholder="SP-0001"
              pattern="([Ss][Pp]-)?[0-9]+"
              maxLength={18}
              required
            />
          </label>
          <label>
            Travel minutes
            <input name={'minutes' + i} type="number" min={1} max={1440} required />
          </label>
        </div>
      ))}
      <div className="actions">
        {count < 8 && (
          <button type="button" onClick={() => setCount(count + 1)}>
            Add route
          </button>
        )}
        {count > 0 && (
          <button type="button" onClick={() => setCount(count - 1)}>
            Remove last route
          </button>
        )}
      </div>
    </details>
  )
}

export function routeValues(data: Record<string, string>) {
  const routes = []
  for (let i = 0; data['source' + i]; i++)
    routes.push({
      supplyId: Number(data['source' + i].replace(/^SP-/i, '')),
      minutes: Number(data['minutes' + i]),
    })
  return routes.length ? routes : undefined
}

export function Intake({
  supply,
  done,
  community = false,
}: {
  supply: boolean
  done: (entry: Entry) => void
  community?: boolean
}) {
  const { submit, busy, alert } = useSubmit()
  const last = useRef({ payload: '', key: '' })
  const [item, setItem] = useState(Object.keys(items)[0])
  const [quantity, setQuantity] = useState(1)
  const [parts, setParts] = useState(1)
  const divisible = community && !supply && !['BED_NIGHT', 'PASSENGER_SEAT'].includes(item)
  const count = divisible && quantity >= parts ? parts : 1
  const [gps, setGps] = useState('')
  const [showMap, setShowMap] = useState(false)
  const [coords, setCoords] = useState({ lat: '', lon: '' })
  function locate() {
    if (!navigator.geolocation) return setGps('Enter coordinates manually.')
    setGps('Locating…')
    navigator.geolocation.getCurrentPosition(
      ({ coords }) => {
        setCoords({ lat: coords.latitude.toFixed(6), lon: coords.longitude.toFixed(6) })
        setGps('Check the coordinates before submitting.')
      },
      () => setGps('Location unavailable. Enter coordinates manually.'),
      { timeout: 8000 },
    )
  }
  return (
    <form
      onSubmit={submit(async (d) => {
        const body = {
          label: d.label.trim(),
          item: d.item,
          location: { site: d.site.trim(), lat: +d.lat, lon: +d.lon },
          ...(supply
            ? {
                total: +d.quantity,
                expiresAt: d.deadline ? new Date(d.deadline).toISOString() : undefined,
              }
            : {
                quantity: +d.quantity,
                priority: d.priority,
                radiusKm: +d.radius,
                routes: community ? undefined : routeValues(d),
              }),
        }
        const input = community ? { body, contact: d.contact.trim() } : body
        const payload = JSON.stringify({ input, count })
        if (last.current.payload !== payload) last.current = { payload, key: crypto.randomUUID() }
        if (count > 1) {
          const entries = await api<Entry[]>(
            'mine/requests/deliveries?count=' + count,
            input,
            last.current.key,
          )
          done(entries[0])
          return
        }
        done(
          await api<Entry>(
            (community ? 'mine/' : '') + (supply ? 'supplies' : 'requests'),
            input,
            last.current.key,
          ),
        )
      })}
    >
      <label>
        {supply ? 'Provider or depot' : 'Request title'}
        <input
          name="label"
          maxLength={count > 1 ? 74 : 80}
          required
          placeholder={supply ? 'e.g. West distribution centre' : 'e.g. Meals for evacuation centre'}
        />
      </label>
      <div className="pair">
        <label>
          Item
          <select
            name="item"
            onChange={(e) => {
              setItem(e.target.value)
              setParts(1)
            }}
          >
            <Options options={items} />
          </select>
        </label>
        <label>
          {supply ? 'Units available' : 'Units needed'}
          <input
            name="quantity"
            onChange={(e) => {
              setQuantity(+e.target.value)
              setParts(1)
            }}
            type="number"
            defaultValue={1}
            min={1}
            max={supply ? 1000000 : 10000}
            required
          />
        </label>
      </div>
      {!community && !supply && <TravelFields />}
      {divisible && quantity >= 2 && (
        <label>
          Delivery preference
          <select value={count} onChange={(e) => setParts(+e.target.value)}>
            <option value={1}>One complete delivery</option>
            {[2, 3, 4]
              .filter((n) => n <= quantity)
              .map((n) => (
                <option key={n} value={n}>
                  {n} independent deliveries
                </option>
              ))}
          </select>
          {count > 1 && (
            <small>
              Submit{' '}
              {Array.from(
                { length: count },
                (_, i) => Math.floor(quantity / count) + (i < quantity % count ? 1 : 0),
              ).join(' + ')}{' '}
              units as separate requests. Each can be approved, delivered or cancelled independently.
            </small>
          )}
        </label>
      )}
      {supply && (
        <label>
          Pickup deadline (optional, local time)
          <input type="datetime-local" name="deadline" />
          <small>Expired offers cannot be reserved or dispatched.</small>
        </label>
      )}
      {!supply && (
        <div className="pair">
          <label>
            Priority
            <select name="priority" defaultValue="NORMAL">
              <Options options={priorities} />
            </select>
          </label>
          <label>
            Radius (km)
            <input name="radius" type="number" defaultValue={25} min={1} max={250} required />
          </label>
        </div>
      )}
      <label>
        Site or landmark
        <input name="site" maxLength={100} required placeholder="Use a public meeting point" />
      </label>
      <div className="pair">
        {(['lat', 'lon'] as const).map((key, i) => (
          <label key={key}>
            {i ? 'Longitude' : 'Latitude'}
            <input
              name={key}
              type="number"
              value={coords[key]}
              step="any"
              min={i ? -180 : -90}
              max={i ? 180 : 90}
              required
              onChange={(e) => setCoords({ ...coords, [key]: e.target.value })}
            />
          </label>
        ))}
      </div>
      <div>
        <button type="button" className="link" onClick={locate}>
          <Icon name="pin" size={16} />
          Use my location
        </button>
        <small role="status">{gps}</small>
        <button type="button" className="link" onClick={() => setShowMap(!showMap)}>
          {showMap ? 'Hide map' : 'Pick on map'}
        </button>
        {showMap && <Picker coords={coords} set={setCoords} />}
      </div>
      {community && (
        <label>
          Callback number or email
          <input name="contact" maxLength={100} required placeholder="For the dispatch team only" />
        </label>
      )}
      <small>
        Use public landmarks and omit personal or medical details from the title and site.{' '}
        {community ? 'Dispatchers review your submission before matching.' : ''}
      </small>
      {alert}
      <button className="primary" disabled={busy}>
        {community ? 'Submit for review' : supply ? 'Register supply' : 'Create request'}
      </button>
    </form>
  )
}

export function StockForm({
  row,
  done,
  community = false,
}: {
  row: Supply
  done: () => void
  community?: boolean
}) {
  const { submit, busy, alert } = useSubmit()
  return (
    <form
      onSubmit={submit(async (d) => {
        await api((community ? 'mine/' : '') + 'supplies/' + row.id, {
          version: row.version,
          total: +d.total,
          active: d.active === 'yes',
        })
        done()
      })}
    >
      <label>
        Lifetime units, including delivered
        {community && <small>Submit additional units above the approved total as a new offer.</small>}
        <input
          name="total"
          type="number"
          min={Math.max(1, row.reserved + row.delivered)}
          max={1000000}
          defaultValue={row.total}
          required
        />
      </label>
      <label>
        Matching
        <select name="active" defaultValue={row.active ? 'yes' : 'no'}>
          <option value="yes">Active</option>
          <option value="no">Paused</option>
        </select>
      </label>
      <small>Pausing prevents new matches. Existing reservations stay in place.</small>
      {alert}
      <button className="primary" disabled={busy}>
        Update inventory
      </button>
    </form>
  )
}

export function AccountForm({ add, done }: { add: boolean; done: () => void }) {
  const { submit, busy, alert } = useSubmit()
  return (
    <form
      onSubmit={submit(async (data) => {
        await api(add ? 'team' : 'password', data)
        done()
      })}
    >
      {add ? (
        <>
          <label>
            Username
            <input name="login" pattern="[a-z][a-z0-9._\-]{2,39}" autoComplete="off" required />
          </label>
          <small>
            3–40 lowercase letters, digits, periods, underscores or hyphens. Start with a letter.
          </small>
          <label>
            Access
            <select name="role">
              <option value="OBSERVER">Observer · read only</option>
              <option value="DISPATCHER">Dispatcher · manage relief</option>
              <option value="ADMIN">Admin · full access</option>
            </select>
          </label>
        </>
      ) : (
        <label>
          Current password
          <input name="current" type="password" autoComplete="current-password" required />
        </label>
      )}
      <label>
        New password
        <input
          name="password"
          minLength={14}
          maxLength={64}
          autoComplete="new-password"
          type="password"
          required
        />
      </label>
      <small>
        14–64 characters.{' '}
        {add ? 'Share through a secure channel.' : 'Changing your password ends all your sessions.'}
      </small>
      {alert}
      <button disabled={busy} className="primary">
        {add ? 'Create account' : 'Change password'}
      </button>
    </form>
  )
}
