export const items = {
  WATER_LITRE: 'Water (litres)',
  MEAL: 'Meals',
  HYGIENE_KIT: 'Hygiene kits',
  FIRST_AID_KIT: 'First aid kits',
  BLANKET: 'Blankets',
  BED_NIGHT: 'Bed nights',
  PASSENGER_SEAT: 'Passenger seats',
  POWER_BANK: 'Power banks',
}
export const states = {
  WAITING: 'Waiting',
  RESERVED: 'Reserved',
  DISPATCHED: 'In transit',
  DELIVERED: 'Delivered',
  CANCELLED: 'Cancelled',
}
export const priorities = { URGENT: 'Urgent', HIGH: 'High', NORMAL: 'Normal' }
export type User = {
  login: string
  role: 'ADMIN' | 'DISPATCHER' | 'OBSERVER' | 'REQUESTER' | 'PROVIDER'
  enabled: boolean
  enrollmentRequired?: boolean
}
export type Point = { lat: number; lon: number }
export type Entry = {
  id: number
  version: number
  label: string
  location: Point & { site: string }
  item: keyof typeof items
  createdAt: string
}
export type RequestRow = Entry & {
  quantity: number
  priority: keyof typeof priorities
  radiusKm: number
  state: keyof typeof states
  supplyId: number | null
  distanceM: number | null
  updatedAt: string
}
export type Supply = Entry & {
  expiresAt?: string | null
  total: number
  reserved: number
  delivered: number
  active: boolean
}
export type Log = {
  id: number
  actor: string
  action: string
  occurredAt: string
  requestId: number | null
  supplyId: number | null
  detail: string
}
export type Stats = {
  waiting: number
  reserved: number
  urgent: number
  dispatched: number
  deliveredToday: number
  availableSites: number
  overdue: number
  stale: number
  pending: number
}
export type Selection = { kind: 'requests' | 'supplies'; id: number }
export function available(s: Supply) {
  return s.total - s.reserved - s.delivered
}
export function code(row: Selection) {
  return (row.kind === 'requests' ? 'RQ' : 'SP') + '-' + String(row.id).padStart(4, '0')
}
export function distance(m: number) {
  return m < 1000 ? Math.round(m) + ' m' : (m / 1000).toFixed(1) + ' km'
}
export function age(date: string) {
  const m = Math.max(0, Math.floor((Date.now() - Date.parse(date)) / 60000))
  return m === 0
    ? 'Just now'
    : m < 60
      ? m + 'm ago'
      : m < 1440
        ? Math.floor(m / 60) + 'h ago'
        : Math.floor(m / 1440) + 'd ago'
}
export function actions(state: RequestRow['state']) {
  switch (state) {
    case 'WAITING':
      return ['CANCEL']
    case 'RESERVED':
      return ['DISPATCH', 'SWAP', 'RELEASE', 'CANCEL']
    case 'DISPATCHED':
      return ['DELIVER', 'RETURN']
    default:
      return []
  }
}
export function parseCode(input: string, kind: Selection['kind']): Selection | null {
  const match = input
    .trim()
    .toUpperCase()
    .match(/^(?:(RQ|SP)-?)?(\d+)$/)
  if (!match || !Number.isSafeInteger(+match[2]) || +match[2] < 1) return null
  return { kind: match[1] === 'RQ' ? 'requests' : match[1] === 'SP' ? 'supplies' : kind, id: +match[2] }
}
export function offset(origin: Point, point: Point) {
  const rad = Math.PI / 180
  const y1 = origin.lat * rad,
    y2 = point.lat * rad,
    dx = (point.lon - origin.lon) * rad
  const east = Math.cos(y2) * Math.sin(dx)
  const north = Math.cos(y1) * Math.sin(y2) - Math.sin(y1) * Math.cos(y2) * Math.cos(dx)
  const dot = Math.sin(y1) * Math.sin(y2) + Math.cos(y1) * Math.cos(y2) * Math.cos(dx)
  const norm = Math.hypot(east, north)
  const scale = norm === 0 ? 0 : (6371.009 * Math.atan2(norm, dot)) / norm
  return { x: east * scale, y: -north * scale }
}
