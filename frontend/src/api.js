// Backend calls shared by the dashboard. fetchImpl is injectable so the error paths can be tested.

export const BACKEND_UNREACHABLE = 'Cannot reach the backend. Start Spring Boot on http://localhost:8080 and try again.'

// The backend stops a repair run after its time budget (5 min) plus one in-flight model call and verification;
// the browser gives up a little later so the page can never stay on "Running repair..." forever.
export const REPAIR_CLIENT_TIMEOUT_MS = 10 * 60 * 1000

export const request = async (url, options = {}, fetchImpl = fetch) => {
  let response
  try {
    response = await fetchImpl(url, { credentials: 'include', ...options })
  } catch (fetchError) {
    if (fetchError?.name === 'AbortError') throw fetchError
    throw new Error(BACKEND_UNREACHABLE)
  }
  const data = await response.json().catch(() => null)
  if (!response.ok) {
    // The Vite proxy answers with a non-JSON 5xx when the backend is not running.
    const message = data?.error
      || (data === null && response.status >= 500 ? BACKEND_UNREACHABLE : `Request failed (HTTP ${response.status})`)
    const requestError = new Error(message)
    requestError.status = response.status
    requestError.data = data || {}
    throw requestError
  }
  return data ?? {}
}

/**
 * Runs one self-healing request. Always resolves, never rejects: either { result } (any backend status,
 * including failures returned as HTTP 422) or { error } with a message to show.
 */
export const runSelfHealing = async (body, { fetchImpl = fetch, timeoutMs = REPAIR_CLIENT_TIMEOUT_MS } = {}) => {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), timeoutMs)
  try {
    const result = await request('/api/self-healing/run', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal: controller.signal,
    }, fetchImpl)
    return { result }
  } catch (requestError) {
    if (requestError?.name === 'AbortError') {
      return { error: `No response from the backend after ${Math.round(timeoutMs / 60000)} minutes. Check the backend console, then try again.` }
    }
    if (requestError.data?.status && requestError.data.attempts) {
      return { result: requestError.data }
    }
    return { error: requestError.message || 'The repair request failed.' }
  } finally {
    clearTimeout(timer)
  }
}
