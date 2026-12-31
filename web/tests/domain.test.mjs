import test from 'node:test'
import assert from 'node:assert/strict'
import { code, parseCode, actions, offset, available } from '../src/domain.ts'

test('record references round trip across queues', () => {
  for (const kind of ['requests', 'supplies']) {
    const record = { kind, id: 783 }
    assert.deepEqual(parseCode(code(record), 'requests'), record)
  }
  assert.equal(parseCode('123foo', 'requests'), null)
  assert.equal(parseCode('0', 'supplies'), null)
})
test('delivery and cancellation protect dispatched goods', () => {
  assert.deepEqual(actions('DISPATCHED'), ['DELIVER', 'RETURN'])
  assert.deepEqual(actions('DELIVERED'), [])
  assert.equal(available({ total: 100, reserved: 10, delivered: 55 }), 35)
})
test('distance plot wraps across the date line', () => {
  const { x, y } = offset({ lat: 0, lon: 179.99 }, { lat: 0, lon: -179.99 })
  assert.ok(x > 2.22 && x < 2.23)
  assert.equal(Math.abs(y), 0)
})
test('dispatchers can change sources only before pickup', () => {
  assert.ok(actions('RESERVED').includes('SWAP'))
  for (const state of ['WAITING', 'DISPATCHED', 'DELIVERED', 'CANCELLED'])
    assert.ok(!actions(state).includes('SWAP'))
})
