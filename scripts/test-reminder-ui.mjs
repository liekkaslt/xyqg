import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'
import { createSseParser, connectNoticeStream } from '../xyqg-vue3/src/utils/notice-stream.js'
import { createNoticeSession } from '../xyqg-vue3/src/utils/notice-session.js'

const flush = async () => { for (let n = 0; n < 30; n++) await Promise.resolve() }
function session(overrides = {}) {
  let token = 'one', seq = '5', unread = 2
  const calls = { summaries: 0, reads: [], states: [], popups: [], timers: [], stopped: false }
  let hooks
  const api = {
    getToken: () => token,
    summary: async () => { calls.summaries++; return { success: true, data: { unread, latestSequence: seq } } },
    newer: async params => { calls.reads.push(params); return { success: true, data: { items: [], hasMore: false } } },
    connect: opts => { hooks = opts; return () => { calls.stopped = true } },
    onState: count => calls.states.push(count), onToast: notice => calls.popups.push(notice),
    interval: () => 1, clear: () => {}, later: fn => { calls.timers.push(fn); return calls.timers.length }, cancelLater: () => {},
    ...overrides
  }
  const manager = createNoticeSession(api)
  return { ...manager, calls, api, hint: () => hooks.onHint(), ready: () => hooks.onReady(), changeToken: value => { token = value }, state: (value, count) => { seq = value; unread = count } }
}
test('initial login loads the unread badge without replaying old popups', async () => {
  const p = session();await flush();assert.deepEqual(p.calls.states, [2]);assert.equal(p.calls.popups.length, 0);assert.equal(p.calls.reads.length, 0);p.stop()
})
test('new notices follow the user delivery sequence even if their global ID is smaller', async () => {
  const p = session({ newer: async () => ({ success: true, data: { items: [{ id: '7', sequence: '6', read: false }], hasMore: false } }) })
  await flush();p.state('6', 3);p.hint();await flush();assert.equal(p.calls.popups.length, 1);assert.equal(p.calls.popups[0].id, '7')
  p.hint();await flush();assert.equal(p.calls.popups.length, 1);p.stop()
})
test('session change discards a late response from the previous account', async () => {
  let release;const p = session({ summary: () => new Promise(resolve => { release = resolve }) })
  p.changeToken('two');p.stop();release({ success: true, data: { unread: 99, latestSequence: '100' } });await flush()
  assert.equal(p.calls.states.length, 0);assert.equal(p.calls.popups.length, 0);assert.equal(p.calls.stopped, true)
})
test('hint bursts merge into one pending refresh', async () => {
  let resolveFirst, calls = 0
  const q = session({ summary: () => { calls++;return calls === 1 ? new Promise(resolve => { resolveFirst = resolve }) : Promise.resolve({ success: true, data: { unread: 1, latestSequence: '1' } }) } })
  q.hint();q.hint();q.ready();assert.equal(calls, 1)
  resolveFirst({ success: true, data: { unread: 0, latestSequence: '0' } });await flush();assert.equal(q.calls.timers.length, 1)
  q.calls.timers.shift()();await flush();assert.equal(calls, 2);q.stop()
})
test('large backlogs are fetched in bounded pages and popup count stays bounded', async () => {
  let calls = 0
  const p = session({ newer: async params => { calls++;const start = BigInt(params.after);return { success: true, data: { items: Array.from({ length: 20 }, (_, i) => ({ id: String(start + BigInt(i + 1)), sequence: String(start + BigInt(i + 1)), read: false })), hasMore: true } } } })
  await flush();p.hint();await flush();assert.equal(calls, 3);assert.equal(p.calls.popups.length, 3);assert.equal(p.calls.timers.length, 1);p.stop()
})
test('a read-state hint updates the badge without another popup', async () => {
  const p = session();await flush();p.state('5', 0);p.hint();await flush();assert.equal(p.calls.states.at(-1), 0);assert.equal(p.calls.popups.length, 0);p.stop()
})
test('SSE parsing supports partial CRLF frames, comments and multiline data', () => {
  const events = [], parse = createSseParser(event => events.push(event))
  parse(': ping\r\nevent: notice-cha');parse('nged\r\ndata: 第一行\r');parse('\ndata: 第二行\r\n\r\n')
  assert.deepEqual(events, [{ event: 'notice-changed', data: '第一行\n第二行' }])
})
test('oversized SSE frames are rejected', () => { const parse = createSseParser(() => {});assert.throws(() => parse('x'.repeat(65537))) })
test('stream authentication uses a header and ready/hint callbacks are parsed', async () => {
  let request, ready = 0, hints = 0
  const stop = connectNoticeStream({ token: 'private-token', onReady: () => { ready++ }, onHint: () => { hints++ }, fetcher: async (url, opts) => {
    request = { url, opts }
    return new Response('event: ready\ndata: {}\n\nevent: notice-changed\ndata: {}\n\n', { headers: { 'Content-Type': 'text/event-stream' } })
  } })
  await flush();stop();assert.equal(request.url, '/api/notices/stream');assert.equal(request.opts.headers.Authorization, 'private-token');assert.equal(ready, 1);assert.equal(hints, 1)
})
test('unauthorized streams stop reconnecting', async () => {
  let calls = 0, unauthorized = 0
  const stop = connectNoticeStream({ token: 'expired', onReady() {}, onHint() {}, onUnauthorized: () => unauthorized++, fetcher: async () => { calls++;return new Response('', { status: 401 }) } })
  await flush();stop();assert.equal(calls, 1);assert.equal(unauthorized, 1)
})

// Execute the real component script with controlled lifecycle hooks and delayed network responses.
function inbox() {
  const source = fs.readFileSync(new URL('../xyqg-vue3/src/views/notices/MyNotices.vue', import.meta.url), 'utf8')
  const body = source.match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
  const user = { token: 'one' }, pending = [], navigations = [], warnings = []
  let dispose, tokenChanged
  const context = vm.createContext({
    ref: value => ({ value }), useRouter: () => ({ push: path => navigations.push(path) }),
    useUserStore: () => user, useNoticeStore: () => ({ refresh: async () => {} }),
    watch: (value, callback) => { tokenChanged = callback }, onUnmounted: callback => { dispose = callback },
    getNotices: async () => ({ success: true, data: { items: [], hasMore: false } }),
    readNotice: id => new Promise((resolve, reject) => pending.push({ id, resolve, reject })),
    ElMessage: { warning: message => warnings.push(message) }
  })
  vm.runInContext(body + '\nglobalThis.openNotice = open;', context)
  return { user, pending, navigations, warnings, open: context.openNotice, unmount: () => dispose(),
    login: token => { user.token = token; tokenChanged() } }
}
test('a completed read opens the activity and marks the current message read', async () => {
  const p = inbox(), item = { id: '9007199254740993', voucherId: '42', read: false }
  const action = p.open(item);p.pending[0].resolve({ success: true });await action
  assert.equal(item.read, true);assert.deepEqual(p.navigations, ['/voucherDetail/42'])
})
test('an unmounted inbox cannot navigate when its read response arrives late', async () => {
  const p = inbox(), action = p.open({ id: '1', voucherId: '42' })
  p.unmount();p.pending[0].resolve({ success: true });await action
  assert.deepEqual(p.navigations, []);assert.deepEqual(p.warnings, [])
})
test('a failed read from an unmounted inbox cannot show a stale warning', async () => {
  const p = inbox(), action = p.open({ id: '1', voucherId: '42' })
  p.unmount();p.pending[0].reject(new Error('late failure'));await action
  assert.deepEqual(p.navigations, []);assert.deepEqual(p.warnings, [])
})
test('only the latest message-opening intent can navigate after out-of-order responses', async () => {
  const p = inbox(), a = p.open({ id: '1', voucherId: '42' }), b = p.open({ id: '2', voucherId: '43' })
  p.pending[1].resolve({ success: true });await b;p.pending[0].resolve({ success: true });await a
  assert.deepEqual(p.navigations, ['/voucherDetail/43'])
})
test('switching away and back to the same token still invalidates an earlier read', async () => {
  const p = inbox(), action = p.open({ id: '1', voucherId: '42' })
  p.login('two');p.login('one');p.pending[0].resolve({ success: true });await action
  assert.deepEqual(p.navigations, []);assert.deepEqual(p.warnings, [])
})
test('an outdated failed opening cannot overwrite the current opening with a warning', async () => {
  const p = inbox(), a = p.open({ id: '1', voucherId: '42' }), b = p.open({ id: '2', voucherId: '43' })
  p.pending[1].resolve({ success: true });await b;p.pending[0].reject(new Error('old failure'));await a
  assert.deepEqual(p.navigations, ['/voucherDetail/43']);assert.deepEqual(p.warnings, [])
})
