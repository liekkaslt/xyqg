import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { test } from 'node:test'

const source = readFileSync(new URL('../xyqg-vue3/src/composables/useCoreWaitlist.js', import.meta.url), 'utf8')
  .replace(/^import\s+[\s\S]*?\bfrom\s+['"][^'"]+['"];?\s*$/gm, '')
  .replace('export function useCoreWaitlist', 'function useCoreWaitlist')
const queued = { status: 'WAITING', registrationId: '9007199254742001', position: 2, waiting: 3, orderId: null }
const processing = { ...queued, status: 'PROCESSING', position: 0, orderId: '9007199254741001', traceId: '9007199254742001' }
const voucher = { id: '42' }
function page(overrides = {}) {
  let now = 100000, unmount
  const calls = { joins: 0, cancels: [], reads: 0, orders: [], stock: 0, info: [], warnings: [], success: [], routes: [] }
  const context = {
    ref: value => ({ value }), onUnmounted: fn => { unmount = fn },
    Date: class extends Date { static now() { return now } }, setTimeout: (fn, ms) => { now += ms; fn() },
    ElMessage: { success: text => calls.success.push(text), info: text => calls.info.push(text), warning: text => calls.warnings.push(text) },
    joinWaitlist: async () => { calls.joins++; return { success: true, data: { ...queued } } },
    getCurrentWaitlist: async () => { calls.reads++; return { success: true, data: { ...queued } } },
    cancelWaitlist: async (id, registration) => { calls.cancels.push(registration); return { success: true, data: { ...queued, status: 'CANCELED' } } },
    userStore: { token: 'session' }, router: { push: path => calls.routes.push(path) },
    refreshStock: async () => { calls.stock++ }, onOrder: (id, order) => calls.orders.push(order),
    ...overrides
  }
  vm.createContext(context)
  vm.runInContext(source + '\nglobalThis.page = useCoreWaitlist({ userStore, router, refreshStock, onOrder })', context)
  return { ...context.page, context, calls, dispose: () => unmount() }
}
async function flush() { for (let i = 0; i < 100; i++) await Promise.resolve() }

test('signup waits without inventing an order or resubmitting after poll budget', async () => {
  const p = page(); await p.joinWaitlist(voucher); await flush()
  assert.equal(p.calls.joins, 1); assert.equal(p.calls.orders.length, 0)
  assert.equal(p.waitResults.value['42'].registrationId, queued.registrationId)
  assert.equal(p.waitResults.value['42'].status, 'WAITING'); assert.equal(p.waitPolling.value['42'], false)
  assert.ok(p.calls.reads > 0); assert.equal(p.calls.cancels.length, 0)
})
test('lost signup response queries the accepted registration without another join', async () => {
  const p = page();p.context.joinWaitlist = async () => { p.calls.joins++; throw new Error('response lost') }
  await p.joinWaitlist(voucher); await flush()
  assert.equal(p.calls.joins, 1); assert.equal(p.waitResults.value['42'].registrationId, queued.registrationId)
  assert.equal(p.calls.warnings.length, 0)
})
test('a new allocation uses the existing order result without claiming another coupon', async () => {
  const p = page(); p.context.getCurrentWaitlist = async () => ({ success: true, data: { ...processing, status: 'CREATED' } })
  await p.joinWaitlist(voucher);await flush()
  assert.equal(p.calls.joins, 1);assert.equal(p.waitResults.value['42'].status, 'CREATED')
  assert.equal(p.calls.orders.at(-1).orderId, processing.orderId);assert.equal(p.calls.cancels.length, 0)
})
test('exit before allocation shows canceled and preserves the registration string', async () => {
  const p = page();p.waitResults.value['42'] = { ...queued }
  await p.cancelWaitlist(voucher)
  assert.equal(p.waitResults.value['42'].status, 'CANCELED');assert.equal(p.calls.cancels[0], queued.registrationId)
  assert.equal(p.calls.orders.length, 0);assert.ok(p.calls.info.includes('已退出候补'))
})
test('exit losing to allocation shows processing instead of reporting a successful exit', async () => {
  const p = page();p.waitResults.value['42'] = { ...queued }
  p.context.cancelWaitlist = async () => ({ success: true, data: { ...processing } })
  p.context.getCurrentWaitlist = async () => ({ success: true, data: { ...processing, status: 'CREATED' } })
  await p.cancelWaitlist(voucher);await flush()
  assert.equal(p.waitResults.value['42'].status, 'CREATED');assert.equal(p.calls.orders.at(-1).orderId, processing.orderId)
  assert.ok(!p.calls.info.includes('已退出候补'));assert.equal(p.calls.joins, 0)
})
test('lost exit response recovers the already allocated order', async () => {
  const p = page();p.waitResults.value['42'] = { ...queued }
  p.context.cancelWaitlist = async () => { throw new Error('response lost') }
  p.context.getCurrentWaitlist = async () => ({ success: true, data: { ...processing, status: 'CREATED' } })
  await p.cancelWaitlist(voucher)
  assert.equal(p.waitResults.value['42'].status, 'CREATED');assert.equal(p.calls.joins, 0)
})
test('an older query response cannot overwrite a completed exit', async () => {
  const p = page();p.waitResults.value['42'] = { ...queued };let release
  p.context.getCurrentWaitlist = () => new Promise(resolve => { release = resolve })
  const old = p.checkWaitlist(voucher);await p.cancelWaitlist(voucher)
  release({ success: true, data: { ...queued } });await old
  assert.equal(p.waitResults.value['42'].status, 'CANCELED')
})
test('anonymous signup navigates to login without sending a signup', async () => {
  const p = page({ userStore: { token: '' } });await p.joinWaitlist(voucher)
  assert.equal(p.calls.joins, 0);assert.equal(p.calls.routes[0], '/register')
})
test('unmount prevents a late query from writing page state', async () => {
  const p = page();let release
  p.context.getCurrentWaitlist = () => new Promise(resolve => { release = resolve })
  const query = p.checkWaitlist(voucher);p.dispose();release({ success: true, data: { ...queued } });await query
  assert.equal(p.waitResults.value['42'], undefined)
})
test('stock refresh failure preserves a successful allocated order', async () => {
  const q = page({ refreshStock: async () => { throw new Error('inventory unavailable') },
    getCurrentWaitlist: async () => ({ success: true, data: { ...processing, status: 'CREATED' } }) })
  await q.viewWaitlist(voucher)
  assert.equal(q.waitResults.value['42'].status, 'CREATED');assert.equal(q.calls.orders.at(-1).orderId, processing.orderId)
  assert.equal(q.calls.warnings.length, 1)
})
test('queue rejection with no accepted registration is not displayed as queued', async () => {
  const p = page();p.context.joinWaitlist = async () => ({ success: false, errorMsg: '候补人数已满' })
  p.context.getCurrentWaitlist = async () => ({ success: true, data: null })
  await p.joinWaitlist(voucher)
  assert.equal(p.waitResults.value['42'], null);assert.equal(p.calls.orders.length, 0)
  assert.ok(p.calls.warnings.includes('候补人数已满'));assert.equal(p.waitBusy.value['42'], false)
})

const coreSource = readFileSync(new URL('../xyqg-vue3/src/composables/useCoreSeckill.js', import.meta.url), 'utf8')
  .replace(/^import\s+(?:['"][^'"]+['"]|[\s\S]*?\bfrom\s+['"][^'"]+['"]);?\s*$/gm, '')
  .replace('export function useCoreSeckill', 'function useCoreSeckill')
function combinedPage() {
  const unmounts = []
  const context = {
    ref: value => ({ value }), onUnmounted: fn => unmounts.push(fn),
    ElMessage: { info() {}, success() {}, warning() {}, error() {} }, ElMessageBox: { alert: async () => {} },
    userStore: { token: 'session' }, router: { push() {} }, refreshStock: async () => {},
    getCurrentCoreOrder: async () => ({ success: true, data: null }),
    getCoreResult: async () => ({ success: true, data: { ...processing, status: 'CREATED' } }),
    getCurrentWaitlist: async () => ({ success: true, data: { ...processing } }),
    cancelCoreOrder: async () => ({ success: true, data: { ...processing, status: 'CANCELED', reason: '用户取消' } }),
  }
  vm.createContext(context)
  vm.runInContext(coreSource + '\n' + source + `
    const core = useCoreSeckill({ userStore, router, refreshStock, onResult: (id, result) => wait.syncOrderResult(id, result) })
    const wait = useCoreWaitlist({ userStore, router, refreshStock, onOrder: core.rememberCoreResult })
    globalThis.page = { core, wait }
  `, context)
  return { ...context.page, context, dispose: () => unmounts.forEach(fn => fn()) }
}
test('a late old-order query cannot overwrite a new successful allocation', async () => {
  const p = combinedPage();p.core.rememberCoreResult('42', processing);let release
  p.context.getCoreResult = () => new Promise(resolve => { release = resolve })
  const old = p.core.checkCoreResult(voucher)
  const next = { ...processing, orderId: '9007199254900001', status: 'CREATED' }
  p.core.rememberCoreResult('42', next)
  release({ success: true, data: { ...processing, status: 'CANCELED' } });const visible = await old
  assert.equal(p.core.coreResults.value['42'].orderId, next.orderId)
  assert.equal(visible.status, 'CREATED');assert.equal(p.core.purchasedMap.value['42'], true)
})
test('older same-order reads cannot downgrade the latest query result', async () => {
  const p = combinedPage();p.core.rememberCoreResult('42', processing);const releases = []
  p.context.getCoreResult = () => new Promise(resolve => releases.push(resolve))
  const first = p.core.checkCoreResult(voucher), second = p.core.checkCoreResult(voucher)
  releases[1]({ success: true, data: { ...processing, status: 'CREATED' } });await second
  releases[0]({ success: true, data: { ...processing } });await first
  assert.equal(p.core.coreResults.value['42'].status, 'CREATED');assert.equal(p.core.purchasedMap.value['42'], true)
})
test('a late empty current-order response cannot erase an accepted allocation', async () => {
  const p = combinedPage();let release
  p.context.getCurrentCoreOrder = () => new Promise(resolve => { release = resolve })
  const old = p.core.checkCoreResult(voucher);p.core.rememberCoreResult('42', processing)
  release({ success: true, data: null });await old
  assert.equal(p.core.coreResults.value['42'].orderId, processing.orderId)
})
test('cancel synchronizes the matching waitlist and invalidates its in-flight query', async () => {
  const p = combinedPage();await p.wait.checkWaitlist(voucher);let release
  p.context.getCurrentWaitlist = () => new Promise(resolve => { release = resolve })
  const old = p.wait.checkWaitlist(voucher);await p.core.cancelPendingCore(voucher)
  release({ success: true, data: { ...processing } });await old
  assert.equal(p.core.coreResults.value['42'].status, 'CANCELED')
  assert.equal(p.wait.waitResults.value['42'].status, 'CANCELED')
  assert.equal(p.wait.waitResults.value['42'].registrationId, processing.registrationId)
  assert.equal(p.wait.waitResults.value['42'].reason, '用户取消')
})
test('cancel losing to creation synchronizes both sections to success', async () => {
  const p = combinedPage();await p.wait.checkWaitlist(voucher)
  p.context.cancelCoreOrder = async () => ({ success: true, data: { ...processing, status: 'CREATED' } })
  await p.core.cancelPendingCore(voucher)
  assert.equal(p.core.purchasedMap.value['42'], true);assert.equal(p.wait.waitResults.value['42'].status, 'CREATED')
})
test('a late cancellation response cannot replace a newer waitlist order', async () => {
  const p = combinedPage();await p.wait.checkWaitlist(voucher);let release
  p.context.cancelCoreOrder = () => new Promise(resolve => { release = resolve })
  const cancel = p.core.cancelPendingCore(voucher)
  const next = { ...processing, orderId: '9007199254900001', registrationId: '9007199254901001', status: 'CREATED' }
  p.context.getCurrentWaitlist = async () => ({ success: true, data: next });await p.wait.checkWaitlist(voucher)
  release({ success: true, data: { ...processing, status: 'CANCELED' } });await cancel
  assert.equal(p.core.coreResults.value['42'].orderId, next.orderId)
  assert.equal(p.wait.waitResults.value['42'].registrationId, next.registrationId)
  assert.equal(p.wait.waitResults.value['42'].status, 'CREATED')
})
test('an old order result cannot cancel a new waiting registration', async () => {
  const p = combinedPage();p.wait.waitResults.value['42'] = { ...queued, registrationId: '9007199254901001' }
  p.core.rememberCoreResult('42', { ...processing, status: 'CANCELED' })
  assert.equal(p.wait.waitResults.value['42'].status, 'WAITING')
  assert.equal(p.wait.waitResults.value['42'].registrationId, '9007199254901001')
})
test('unmount prevents an old core query from updating either section', async () => {
  const p = combinedPage();await p.wait.checkWaitlist(voucher);let release
  p.context.getCoreResult = () => new Promise(resolve => { release = resolve })
  const old = p.core.checkCoreResult(voucher);p.dispose()
  release({ success: true, data: { ...processing, status: 'CREATED' } });await old
  assert.equal(p.core.coreResults.value['42'].status, 'PROCESSING')
  assert.equal(p.wait.waitResults.value['42'].status, 'PROCESSING')
})
