import test from 'node:test'
import assert from 'node:assert/strict'
import { useStream } from '../src/updatesTransport.ts'

test('Quick Tunnels use polling while normal deployments keep their live stream', () => {
  assert.equal(useStream('demo.trycloudflare.com', true), false)
  assert.equal(useStream('demo.example.org', false), false)
  assert.equal(useStream('demo.example.org', true), true)
  assert.equal(useStream('trycloudflare.com.example.org', true), true)
})
