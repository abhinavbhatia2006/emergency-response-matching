export class ApiError extends Error {
  status: number
  constructor(message: string, status: number) {
    super(message)
    this.status = status
  }
}

export async function api<T>(path: string, body?: unknown, key?: string): Promise<T> {
  const method = body === undefined ? 'GET' : body === null ? 'DELETE' : 'POST'
  const response = await fetch('/api/' + path, {
    method,
    headers: {
      'X-Sahara': '1',
      'Sahara-API-Version': '1',
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(key ? { 'Idempotency-Key': key } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(15000),
  })
  if (
    response.status === 401 &&
    path !== 'session' &&
    path !== 'password' &&
    path !== 'account/authenticator/disable'
  )
    window.dispatchEvent(new Event('expired'))
  const data = await response.text()
  let value
  try {
    value = data ? JSON.parse(data) : null
  } catch {
    throw new ApiError('Unexpected server response.', response.status)
  }
  if (!response.ok)
    throw new ApiError(
      value?.detail ||
        (
          {
            400: 'Check the form fields.',
            401: 'Please sign in again.',
            403: 'You do not have access to this action.',
            404: 'Record not found.',
            409: 'The record changed. Refresh and try again.',
            429: 'Please wait a minute before trying again.',
            503: 'Service temporarily unavailable. Check the record before retrying a change.',
          } as Record<number, string>
        )[response.status] ||
        'Service unavailable. Try again.',
      response.status,
    )
  return value as T
}
export function message(error: unknown) {
  return error instanceof ApiError
    ? error.message
    : 'Unable to reach Sahara. Check your connection and retry.'
}
