const paths = {
  review: 'M3 4h18v16H3z M7 12l3 3 7-7',
  grid: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  requests: 'M8 5H5v16h14V5h-3 M9 3h6v4H9z M9 12h6m-6 4h4',
  supplies: 'M3 7l9-5 9 5v10l-9 5-9-5z M3 7l9 5 9-5m-9 5v10M7 5l9 5',
  reports: 'M3 3v18h18M8 17v-5m5 5V6m5 11V9',
  history: 'M3 11a9 9 0 1 1 2 7M3 4v7h6M12 7v5l4 2',
  team: 'M3 21v-2a6 6 0 0 1 12 0v2M9 3a4 4 0 1 0 .01 8A4 4 0 0 0 9 3M16 4q6 3 0 7m1 3q5 1 5 6',
  plus: 'M12 4v16M4 12h16',
  x: 'M6 6l12 12M18 6L6 18',
  next: 'M9 5l7 7-7 7',
  search: 'M10 3a7 7 0 1 0 .01 14A7 7 0 0 0 10 3M15 15l6 6',
  refresh: 'M3 12a9 9 0 0 1 16-6l2 3m0-6v6h-6M21 12a9 9 0 0 1-16 6l-2-3m0 6v-6h6',
  truck:
    'M2 17V5h12v12H8m6-9h4l4 5v4h-2m-6 0h2M4 17a2 2 0 1 0 4 0 2 2 0 1 0-4 0M16 17a2 2 0 1 0 4 0 2 2 0 1 0-4 0',
  check: 'M4 12l5 5L20 6',
  clock: 'M12 3a9 9 0 1 0 .01 18A9 9 0 0 0 12 3M12 7v5l3 2',
  pin: 'M12 22s8-8 8-13a8 8 0 0 0-16 0c0 5 8 13 8 13ZM12 6a3 3 0 1 0 .01 6A3 3 0 0 0 12 6',
  exit: 'M10 4H4v16h6m-1-8h12m-4-4 4 4-4 4',
  key: 'M14 3a6 6 0 0 0-5 9l-6 6v3h4l1-3h3l2-3A6 6 0 1 0 14 3Z M16 7h.2',
  menu: 'M3 6h18M3 12h18M3 18h18',
  arrow: 'M4 12h16m-6-6 6 6-6 6',
}
export type IconName = keyof typeof paths
export function Icon({ name, size = 18 }: { name: IconName; size?: number }) {
  return (
    <svg
      aria-hidden="true"
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      strokeLinecap="round"
      strokeLinejoin="round"
    >
      <path d={paths[name]} />
    </svg>
  )
}
export function Brand() {
  return (
    <div className="brand">
      <svg aria-hidden="true" viewBox="0 0 40 40" width="36" height="36" fill="currentColor">
        <path d="M14 3h12v11H14zM26 14h11v12H26zM14 26h12v11H14zM3 14h11v12H3z" />
        <path d="M16 20l4-4 4 4-4 4z" opacity=".55" />
      </svg>
      Sahara
    </div>
  )
}
