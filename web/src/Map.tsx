import { useEffect, useRef, useState } from 'react'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import { api, message } from './api'
import { code, items, type Point, type Selection, type RequestRow, type Supply } from './domain'
import './map.css'

type Pin = Point &
  Selection & {
    label: string
    site: string
    item: keyof typeof items
    units: number
    status: string
    radiusKm: number
  }
type Extent = { west: number; east: number; north: number; south: number }
type Source = 'GRID' | 'OSM' | 'LOCAL'
type Props = {
  location?: Point
  onPick?: (point: Point) => void
  pins?: Pin[]
  open?: (selection: Selection) => void
  onMove?: (bounds: Extent) => void
  fit?: boolean
}
function CoordinateMap({ location, onPick, pins, open, onMove, fit }: Props) {
  const container = useRef<HTMLDivElement>(null)
  const map = useRef<L.Map | null>(null)
  const [source, setSource] = useState<Source>('GRID')
  const [streets, setStreets] = useState(false)
  const [error, setError] = useState('')
  const [centre, setCentre] = useState('')
  const fitted = useRef(false)
  const callbacks = useRef({ onMove, onPick, open })
  callbacks.current = { onMove, onPick, open }
  useEffect(() => {
    const m = L.map(container.current!, {
      minZoom: 2,
      maxZoom: 18,
      maxBounds: [
        [-85.0511, -180],
        [85.0511, 180],
      ],
      maxBoundsViscosity: 1,
      scrollWheelZoom: false,
    })
    map.current = m
    m.setView([20, 0], 2)
    m.attributionControl.setPrefix(false)
    L.control.scale({ imperial: false }).addTo(m)
    const update = () => {
      const c = m.getCenter()
      setCentre(c.lat.toFixed(4) + ', ' + c.lng.toFixed(4))
      const b = m.getBounds()
      callbacks.current.onMove?.({
        west: Math.max(-180, b.getWest()),
        east: Math.min(180, b.getEast()),
        north: Math.min(90, b.getNorth()),
        south: Math.max(-90, b.getSouth()),
      })
    }
    m.on('moveend', update)
    m.on('click', (e) => {
      if (Math.abs(e.latlng.lng) <= 180)
        callbacks.current.onPick?.({ lat: e.latlng.lat, lon: e.latlng.lng })
    })
    const resize = new ResizeObserver(() => m.invalidateSize())
    resize.observe(container.current!)
    const c = m.getCenter()
    setCentre(c.lat.toFixed(4) + ', ' + c.lng.toFixed(4))
    api<{ tiles: Source }>('maps')
      .then(({ tiles }) => {
        setSource(tiles)
        setStreets(tiles === 'LOCAL')
      })
      .catch(() => setError('Map configuration unavailable.'))
    return () => {
      resize.disconnect()
      m.remove()
      map.current = null
    }
  }, [])
  useEffect(() => {
    const m = map.current!
    if (!streets || source === 'GRID') return
    const url =
      source === 'OSM' ? 'https://tile.openstreetmap.org/{z}/{x}/{y}.png' : '/tiles/{z}/{x}/{y}.png'
    const layer = L.tileLayer(url, {
      attribution:
        '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap contributors</a>',
      noWrap: true,
      maxZoom: 18,
      referrerPolicy: 'strict-origin-when-cross-origin',
    })
    layer.on('tileerror', () =>
      setError('Some street tiles are unavailable. Verify coordinates manually.'),
    )
    layer.addTo(m)
    return () => {
      layer.remove()
    }
  }, [streets, source])
  useEffect(() => {
    const m = map.current!
    if (!location || Math.abs(location.lat) > 85.0511 || Math.abs(location.lon) > 180) return
    const point = L.latLng(location.lat, location.lon)
    m.setView(point, Math.max(13, m.getZoom()), { animate: false })
    const marker = L.circleMarker(point, {
      radius: 8,
      color: '#fff',
      weight: 3,
      fillColor: '#007960',
      fillOpacity: 1,
    }).addTo(m)
    return () => {
      marker.remove()
    }
  }, [location?.lat, location?.lon])
  useEffect(() => {
    if (!pins?.length) return
    const m = map.current!
    const group = L.layerGroup().addTo(m)
    const points: L.LatLngTuple[] = []
    for (const pin of pins) {
      if (Math.abs(pin.lat) > 85.0511) continue
      const point: L.LatLngTuple = [pin.lat, pin.lon]
      points.push(point)
      const color = pin.kind === 'requests' ? '#b5451e' : '#007862'
      if (pin.radiusKm && fit)
        L.circle(point, { radius: pin.radiusKm * 1000, color, weight: 1, fillOpacity: 0.06 }).addTo(
          group,
        )
      const marker = L.circleMarker(point, {
        radius: 8,
        color: '#fff',
        weight: 2,
        fillOpacity: 1,
        fillColor: color,
      })
      const label = document.createElement('span')
      label.textContent = code(pin) + ' · ' + pin.site
      marker.bindTooltip(label)
      marker.on('click', () => callbacks.current.open?.(pin))
      marker.addTo(group)
    }
    if (points.length && (!fitted.current || fit)) {
      fitted.current = true
      const bounds = L.latLngBounds(points)
      if (fit && pins[0].radiusKm) bounds.extend(L.latLng(points[0]).toBounds(pins[0].radiusKm * 2000))
      m.fitBounds(bounds, { padding: [24, 24], maxZoom: 14, animate: false })
    }
    return () => {
      group.remove()
    }
  }, [pins, fit])
  return (
    <div className="atlas">
      <div
        className="mapview"
        ref={container}
        aria-label={onPick ? 'Choose a point on the map' : 'Relief coverage map'}
      />
      <small>
        Centre · {centre} {onPick ? ' · Tap to drop a pin' : ''}
      </small>
      {source === 'OSM' && (
        <label className="tiles-toggle">
          <input
            type="checkbox"
            checked={streets}
            onChange={(e) => {
              setError('')
              setStreets(e.target.checked)
            }}
          />
          Show streets · sends viewed area to OpenStreetMap
        </label>
      )}
      {error && <small role="alert">{error}</small>}
      {((location && Math.abs(location.lat) > 85.0511) ||
        pins?.some((pin) => Math.abs(pin.lat) > 85.0511)) && (
        <small>Polar coordinates outside the street projection are shown as text only.</small>
      )}
    </div>
  )
}

export function Picker({
  coords,
  set,
}: {
  coords: { lat: string; lon: string }
  set: (c: { lat: string; lon: string }) => void
}) {
  const p = coords.lat && coords.lon ? { lat: +coords.lat, lon: +coords.lon } : undefined
  return (
    <CoordinateMap
      location={p}
      onPick={(point) => set({ lat: point.lat.toFixed(6), lon: point.lon.toFixed(6) })}
    />
  )
}

export function RecordMap({ row, supplies = [] }: { row: RequestRow | Supply; supplies?: Supply[] }) {
  const pins: Pin[] = [row, ...supplies].map((entry) => ({
    ...entry.location,
    id: entry.id,
    label: entry.label,
    item: entry.item,
    kind: 'state' in entry ? 'requests' : 'supplies',
    units: 'quantity' in entry ? entry.quantity : entry.total,
    status: 'state' in entry ? entry.state : entry.active ? 'ACTIVE' : 'PAUSED',
    radiusKm: 'state' in entry ? entry.radiusKm : 0,
  }))
  return <CoordinateMap pins={pins} fit />
}

export function Coverage({ open, cycle }: { open: (s: Selection) => void; cycle: number }) {
  const [bounds, setBounds] = useState<Extent>()
  const [item, setItem] = useState('')
  const [pins, setPins] = useState<Pin[]>([])
  const [error, setError] = useState('')
  useEffect(() => {
    let live = true,
      running = false
    async function load() {
      if (running || document.hidden) return
      running = true
      const query = new URLSearchParams()
      for (const [key, value] of Object.entries(bounds || {})) query.set(key, String(value))
      if (item) query.set('item', item)
      try {
        const results = await api<Pin[]>('coverage?' + query)
        if (live) {
          setPins(results)
          setError('')
        }
      } catch (e) {
        if (live) setError(message(e))
      } finally {
        running = false
      }
    }
    const start = setTimeout(load, 200)
    const interval = setInterval(load, 15000)
    return () => {
      live = false
      clearTimeout(start)
      clearInterval(interval)
    }
  }, [item, bounds, cycle])
  const limited = ['requests', 'supplies'].some((k) => pins.filter((p) => p.kind === k).length > 150)
  return (
    <section className="panel coverage">
      <div className="split">
        <div className="legend">
          <span>Requests</span>
          <span>Available supplies</span>
        </div>
        <select aria-label="Map item" value={item} onChange={(e) => setItem(e.target.value)}>
          <option value="">All items</option>
          {Object.entries(items).map(([k, name]) => (
            <option key={k} value={k}>
              {name}
            </option>
          ))}
        </select>
      </div>
      {error && <p role="alert">{error}</p>}
      {limited && <p>Showing a limited set. Zoom in or filter by item.</p>}
      <div className="atlas-grid">
        <CoordinateMap pins={pins} open={open} onMove={setBounds} />
        <div className="pinlist">
          <small>{pins.length} visible records</small>
          {pins.map((pin) => (
            <button className={pin.kind} key={code(pin)} onClick={() => open(pin)}>
              <span>
                {code(pin)} · {pin.label}
              </span>
              <small>
                {pin.units} × {items[pin.item]} · {pin.site}
              </small>
            </button>
          ))}
        </div>
      </div>
    </section>
  )
}
