import test from 'node:test'
import assert from 'node:assert/strict'
import { createOrderPager, newOrderPageState } from '../src/composables/orderPager.js'

const response = (ids, cursor = null) => ({ success: true, data: { items: ids.map(orderId => ({ orderId })), nextCursor: cursor, hasMore: !!cursor } })
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b }); return { promise, resolve, reject } }

test('preserves long cursor strings and sends the previous page boundary', async () => {
  const state = newOrderPageState(), calls = []
  const pager = createOrderPager(state, async params => { calls.push(params); return calls.length === 1 ? response(['2124887233478537218'], '2124887233478537218') : response(['2124871566662574081']) })
  await pager.reload(); await pager.more()
  assert.equal(calls[1].before, '2124887233478537218')
  assert.equal(state.items.length, 2); assert.equal(state.hasMore, false)
})
test('changed filters abort the old request and ignore its late response', async () => {
  const state = newOrderPageState(), pending = []
  const pager = createOrderPager(state, (params, signal) => { const d = deferred(); pending.push({ ...d, params, signal }); return d.promise })
  const old = pager.reload({ from: 'old' }), current = pager.reload({ from: 'new' })
  assert.equal(pending[0].signal.aborted, true)
  pending[1].resolve(response(['new'])); await current
  pending[0].resolve(response(['old'])); await old
  assert.deepEqual(state.items.map(x => x.orderId), ['new'])
  assert.equal(pending[1].params.before, undefined); assert.equal(state.loading, false)
})
test('duplicate load-more clicks issue only one request', async () => {
  const state = newOrderPageState(), d = deferred(); let calls = 0
  const pager = createOrderPager(state, () => ++calls === 1 ? Promise.resolve(response(['3'], '3')) : d.promise)
  await pager.reload(); const first = pager.more(); await pager.more(); assert.equal(calls, 2)
  d.resolve(response(['2'])); await first; assert.equal(state.items.length, 2)
})
test('failed next page retains cursor and items so retry does not skip orders', async () => {
  const state = newOrderPageState(); let calls = 0
  const pager = createOrderPager(state, async () => {
    calls++; if (calls === 1) return response(['3'], '3')
    if (calls === 2) throw new Error('temporary failure')
    return response(['2'])
  })
  await pager.reload(); await pager.more()
  assert.equal(state.error, 'temporary failure'); assert.equal(state.cursor, '3'); assert.equal(state.items.length, 1)
  await pager.more(); assert.equal(state.items.length, 2); assert.equal(state.error, '')
})
test('business failure is visible and reload clears obsolete results', async () => {
  const state = newOrderPageState(); let fail = false
  const pager = createOrderPager(state, async () => fail ? { success: false, errorMsg: '时间区间无效' } : response(['1']))
  await pager.reload(); fail = true; await pager.reload()
  assert.equal(state.error, '时间区间无效'); assert.deepEqual(state.items, [])
})
test('disposed pages ignore completion and release their request', async () => {
  const state = newOrderPageState(), d = deferred(); let signal
  const pager = createOrderPager(state, (_params, s) => { signal = s; return d.promise })
  const work = pager.reload(); pager.dispose(); d.resolve(response(['1'])); await work
  assert.equal(signal.aborted, true); assert.deepEqual(state.items, [])
})
