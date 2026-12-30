import { useEffect, useState } from 'react'
import { api, message } from './api'
import { code, items, type Selection } from './domain'
import { useSubmit } from './Forms'

type Blocked = { requestId: number; since: string; failures: number }
type Demand = {
  day: string
  item: keyof typeof items
  requests: number
  units: number
  waiting: number
  delivered: number
  cancelled: number
}

export function Reports({
  write,
  cycle,
  open,
}: {
  write: boolean
  cycle: number
  open: (selection: Selection) => void
}) {
  const [period, setPeriod] = useState('7')
  const [blocked, setBlocked] = useState<Blocked[]>([])
  const [report, setReport] = useState<Demand[]>()
  const [error, setError] = useState('')
  const { busy, alert, run } = useSubmit()
  useEffect(() => {
    let current = true
    setReport(undefined)
    Promise.all([
      api<Blocked[]>('operations/blocked'),
      api<Demand[]>('operations/demand?days=' + period),
    ])
      .then(([jobs, rows]) => {
        if (current) {
          setBlocked(jobs)
          setReport(rows)
          setError('')
        }
      })
      .catch((e) => {
        if (current) setError(message(e))
      })
    return () => {
      current = false
    }
  }, [period, cycle])
  return (
    <>
      {error && (
        <p role="alert" className="alert">
          {error}
        </p>
      )}
      {alert}
      {blocked.length > 0 && (
        <section className="panel split">
          <h2>Matching stopped</h2>
          <p>Investigate before retrying. Showing the oldest 100 or fewer.</p>
          {blocked.map((b) => (
            <div className="row" key={b.requestId}>
              <button className="link" onClick={() => open({ kind: 'requests', id: b.requestId })}>
                {code({ kind: 'requests', id: b.requestId })}
              </button>
              <span>
                {b.failures} failures · {new Date(b.since).toLocaleString()}
              </span>
              {write && (
                <button
                  disabled={busy}
                  onClick={() =>
                    run(async () => {
                      await api('operations/blocked/' + b.requestId + '/retry', {})
                      setBlocked((old) => old.filter((row) => row.requestId !== b.requestId))
                    })
                  }
                >
                  Retry matching
                </button>
              )}
            </div>
          ))}
        </section>
      )}
      <section className="panel">
        <div className="split">
          <h2>Demand by intake date</h2>
          <select
            aria-label="Reporting period"
            value={period}
            onChange={(e) => setPeriod(e.target.value)}
          >
            {[7, 30, 90].map((d) => (
              <option key={d} value={d}>
                Last {d} days
              </option>
            ))}
          </select>
        </div>
        {!report ? (
          !error && <p className="split">Loading…</p>
        ) : !report.length ? (
          <p className="split">No requests in this period.</p>
        ) : (
          <div className="table">
            <table>
              <thead>
                <tr>
                  {[
                    'Date (UTC)',
                    'Item',
                    'Requests',
                    'Units requested',
                    'Waiting',
                    'Delivered',
                    'Cancelled',
                  ].map((h) => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {report.map((r) => (
                  <tr key={r.day + r.item}>
                    <td>{r.day}</td>
                    <td>{items[r.item]}</td>
                    <td>{r.requests}</td>
                    <td>{r.units}</td>
                    <td>{r.waiting}</td>
                    <td>{r.delivered}</td>
                    <td>{r.cancelled}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  )
}
