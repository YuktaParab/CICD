import { test } from 'node:test'
import assert from 'node:assert/strict'
import { BACKEND_UNREACHABLE, runSelfHealing } from './api.js'

const jsonResponse = (status, body) => ({
  ok: status >= 200 && status < 300,
  status,
  json: async () => body,
})

const body = {
  buildLog: '',
  repository: 'owner/repo',
  branch: 'self-healing-demo',
  commitSha: 'a'.repeat(40),
  workingDirectory: 'D:/CI-CD-Workspace/owner/repo',
}

test('a successful repair resolves with the backend result', async () => {
  const outcome = await runSelfHealing(body, { fetchImpl: async () => jsonResponse(200, { status: 'SUCCESS', attempts: [] }) })
  assert.deepEqual(outcome, { result: { status: 'SUCCESS', attempts: [] } })
})

test('the selected checkout identity and user-entered build log are sent unchanged', async () => {
  const pasted = { ...body, buildLog: "code.java:3: error: ';' expected" }
  let sent
  await runSelfHealing(pasted, {
    fetchImpl: async (_url, options) => {
      sent = JSON.parse(options.body)
      return jsonResponse(200, { status: 'UNVERIFIED', attempts: [] })
    },
  })
  assert.deepEqual(sent, pasted)
})

test('an empty build log is sent as empty for automatic failure detection', async () => {
  let sent
  await runSelfHealing(body, {
    fetchImpl: async (_url, options) => {
      sent = JSON.parse(options.body)
      return jsonResponse(422, { status: 'UNVERIFIED', attempts: [] })
    },
  })
  assert.equal(sent.buildLog, '')
})

test('a structured repair failure (HTTP 422) resolves as a result, not as success', async () => {
  const failure = { status: 'REPAIR_FAILED', attempts: [{ attemptNumber: 1, status: 'REPAIR_FAILED' }] }
  const outcome = await runSelfHealing(body, { fetchImpl: async () => jsonResponse(422, failure) })
  assert.equal(outcome.result.status, 'REPAIR_FAILED')
  assert.equal(outcome.error, undefined)
})

test('a backend error message is surfaced', async () => {
  const outcome = await runSelfHealing(body, { fetchImpl: async () => jsonResponse(400, { error: 'Working directory is not allowed.' }) })
  assert.deepEqual(outcome, { error: 'Working directory is not allowed.' })
})

test('network failure and a stopped backend behind the Vite proxy resolve with a clear message', async () => {
  const network = await runSelfHealing(body, { fetchImpl: async () => { throw new TypeError('Failed to fetch') } })
  assert.deepEqual(network, { error: BACKEND_UNREACHABLE })
  const proxy = await runSelfHealing(body, {
    fetchImpl: async () => ({ ok: false, status: 500, json: async () => { throw new SyntaxError('not JSON') } }),
  })
  assert.deepEqual(proxy, { error: BACKEND_UNREACHABLE })
})

test('a request that never answers is aborted and resolves instead of hanging', async () => {
  const neverAnswers = (url, options) => new Promise((resolve, reject) => {
    options.signal.addEventListener('abort', () => {
      const abort = new Error('aborted')
      abort.name = 'AbortError'
      reject(abort)
    })
  })
  const outcome = await runSelfHealing(body, { fetchImpl: neverAnswers, timeoutMs: 50 })
  assert.match(outcome.error, /No response from the backend/)
})
