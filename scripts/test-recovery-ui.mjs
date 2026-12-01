import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import vm from 'node:vm'

const ok = data => ({ success: true, data })
const flush = async () => { for (let i = 0; i < 40; i++) await Promise.resolve() }
const deferred = () => { let resolve; const promise = new Promise(r => { resolve = r }); return { promise, resolve } }
function page(overrides = {}) {
  const body = fs.readFileSync(new URL('../xyqg-vue3/src/views/orders/RecoveryOperations.vue', import.meta.url), 'utf8').match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
  const user = { token: 'one' }, calls = { failures: [], create: [], preview: [], pause: [] }
  let dispose, changed
  const context = vm.createContext({
    ref: value => ({ value }), useRouter: () => ({ push() {} }), useUserStore: () => user,
    watch: (getter, fn) => { changed = fn }, onMounted() {}, onUnmounted: fn => { dispose = fn },
    setInterval: () => 1, clearInterval() {}, AbortController,
    recoveryPermissions: async () => ok({ canManage: true, enabled: true }),
    recoveryOverview: async () => ok({ metrics: [], sharedQps: 2, enabled: true }),
    recoveryFailures: async params => { calls.failures.push(params); return ok({ items: [], hasMore: false, nextCursor: null }) },
    recoveryTasks: async () => ok({ items: [], hasMore: false, nextCursor: null }),
    previewRecovery: async ids => { calls.preview.push(ids); return ok(ids.map(id => ({ failureId: id, code: 'ELIGIBLE', reason: '有效', taskId: null }))) },
    createRecovery: async ids => { calls.create.push(ids); return ok(ids.map(id => ({ failureId: id, reason: '任务已保存' }))) },
    pauseRecovery: async (id, paused) => { calls.pause.push([id, paused]); return ok(null) }, ...overrides
  })
  vm.runInContext(body + '\nglobalThis.page={load,preview,create,toggle,selectionChanged,allowed,enabled,selected,previews,feedback,failures,tasks,metrics,moreFailures,moreTasks,nextTask};', context)
  return { ...context.page, calls, user, unmount: () => dispose(), login: token => { user.token = token; changed() } }
}
test('ordinary accounts see no private failure records or metrics', async () => {
  const p = page({ recoveryPermissions: async () => ok({ canManage: false }) });await p.load();assert.equal(p.allowed.value, false);assert.equal(p.calls.failures.length, 0);assert.equal(p.failures.value.length, 0)
})
test('actual string-encoded numeric metrics can render counter and duration cards', async () => {
  const p = page({ recoveryOverview: async () => ok({ sharedQps: '2', enabled: true, metrics: [
    { name: 'seckill.core.dlq.scan', tags: { result: 'success' }, count: '3.0', totalMillis: '0.0', maxMillis: '0.0' },
    { name: 'seckill.core.consume.duration', tags: { lane: 'normal' }, count: '2', totalMillis: '25.5', maxMillis: '20.25' }
  ] }) })
  await p.load()
  const [counter, duration] = p.metrics.value
  assert.equal(counter.count, 3)
  assert.equal(Boolean(counter.totalMillis), false)
  assert.equal((duration.totalMillis / Math.max(1, duration.count)).toFixed(1), '12.8')
  assert.equal(duration.maxMillis.toFixed(1), '20.3')
})
test('starting recovery requires an eligible preflight', async () => {
  const p = page();await p.load();p.selectionChanged([{ id: '1' }]);p.create();await flush();assert.equal(p.calls.create.length, 0)
})
test('large identifiers stay strings through selection, preview and task creation', async () => {
  const p = page();await p.load();p.selectionChanged([{ id: '9007199254740993' }]);p.preview();await flush();p.create();await flush();assert.equal(p.calls.create[0][0], '9007199254740993')
})
test('expired and existing-task entries are excluded from the creation request', async () => {
  const p = page({ previewRecovery: async () => ok([{ failureId: '1', code: 'EXPIRED' }, { failureId: '2', code: 'ELIGIBLE', taskId: '8' }, { failureId: '3', code: 'ELIGIBLE' }]) })
  await p.load();p.selectionChanged([{ id: '1' }, { id: '2' }, { id: '3' }]);p.preview();await flush();p.create();await flush();assert.deepEqual(Array.from(p.calls.create[0]), ['3'])
})
test('changing selection invalidates the old eligibility preview', async () => {
  const p = page();await p.load();p.selectionChanged([{ id: '1' }]);p.preview();await flush();p.selectionChanged([{ id: '2' }]);p.create();await flush();assert.equal(p.previews.value.length, 0);assert.equal(p.calls.create.length, 0)
})
test('a late preview cannot populate a different login session', async () => {
  const pending = deferred(), p = page({ previewRecovery: () => pending.promise });await p.load();p.selectionChanged([{ id: '1' }]);p.preview();p.login('two');pending.resolve(ok([{ failureId: '1', code: 'ELIGIBLE' }]));await flush();assert.equal(p.previews.value.length, 0)
})
test('unmounting discards a late task creation reply', async () => {
  const pending = deferred(), p = page({ createRecovery: () => pending.promise });await p.load();p.selectionChanged([{ id: '1' }]);p.preview();await flush();p.create();p.unmount();pending.resolve(ok([{ failureId: '1', reason: 'late' }]));await flush();assert.equal(p.feedback.value, '')
})
test('pause is committed by the server before the local state changes', async () => {
  const pending = deferred(), p = page({ pauseRecovery: () => pending.promise });await p.load();const task = { id: '1', paused: false };p.toggle(task);assert.equal(task.paused, false);pending.resolve(ok(null));await flush();assert.equal(task.paused, true);assert.match(p.feedback.value, /在途/)
})
test('loading more tasks does not fetch the exhausted first failure page again', async () => {
  const p = page();await p.load();p.moreTasks.value = true;p.nextTask.value = '99';await p.load(false);assert.equal(p.calls.failures.length, 1)
})
test('oversized selections cannot trigger preflight or submission', async () => {
  const p = page();await p.load();p.selectionChanged(Array.from({ length: 21 }, (_, n) => ({ id: String(n + 1) })));p.preview();p.create();await flush();assert.equal(p.calls.preview.length, 0);assert.equal(p.calls.create.length, 0)
})
test('refresh invalidates an in-flight action reply', async () => {
  const pending = deferred(), p = page({ createRecovery: () => pending.promise });await p.load();p.selectionChanged([{ id: '1' }]);p.preview();await flush();p.create();await p.load();pending.resolve(ok([{ failureId: '1', reason: 'late' }]));await flush();assert.equal(p.feedback.value, '')
})
