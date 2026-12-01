// Exercise the actual ShopDetail script with mocked HTTP and a virtual clock.
import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { test } from 'node:test'

const source = readFileSync(new URL('../xyqg-vue3/src/composables/useCoreSeckill.js', import.meta.url), 'utf8')
  .replace(/^import\s+(?:['"][^'"]+['"]|[\s\S]*?\bfrom\s+['"][^'"]+['"]);?\s*$/gm, '').replace('export function useCoreSeckill', 'function useCoreSeckill')

function page(overrides = {}) {
  let now = 100000
  const calls = { submit: 0, token: 0, cancel: 0, success: 0, stock: 0, offers: 0, dialogs: [], warnings: [], errors: [] }
  const pending = { orderId: '9007199254740993', voucherId: '42', status: 'PROCESSING', deliveryStatus: 'CONFIRMED' }
  const context = {
    ref: (value) => ({ value }), computed: (f) => ({ get value() { return f() } }),
    onMounted: () => {}, onUnmounted: () => {},
    useRouter: () => ({ push() {} }), useRoute: () => ({ params: { id: '1' } }),
    useUserStore: () => ({ token: 'test-session' }),
    onWaitlistOffer: () => { calls.offers++ },
    Date: class extends Date { static now() { return now } },
    setTimeout: (fn, ms) => { now += ms; fn() }, console,
    ElMessage: { success() { calls.success++ }, info() {}, warning(message) { calls.warnings.push(message) }, error(message) { calls.errors.push(message) } },
    ElMessageBox: { alert: async (message, title) => { calls.dialogs.push({ message, title }) } },
    getVoucherList: async () => { calls.stock++; return { success: true, data: [{ id: '42', title: '测试券', stock: '98' }] } },
    getCurrentCoreOrder: async () => ({ success: true, data: null }),
    issueSeckillAccessToken: async () => { calls.token++; return { success: true, data: 'T1' } },
    submitCoreSeckill: async () => { calls.submit++; return { success: true, data: pending } },
    getCoreResult: async () => ({ success: true, data: { ...pending, status: 'CREATED' } }),
    cancelCoreOrder: async () => { calls.cancel++; return { success: true, data: { ...pending, status: 'CANCELED' } } },
    ...overrides,
  }
  vm.createContext(context)
  vm.runInContext(source + `
    const vouchers = ref([])
    globalThis.page = { ...useCoreSeckill({
      userStore: useUserStore(), router: useRouter(),
      onWaitlistOffer,
      refreshStock: async () => {
        const res = await getVoucherList('1')
        if (!res?.success || !Array.isArray(res.data)) throw new Error('inventory unavailable')
        vouchers.value = res.data
      }
    }), vouchers }
  `, context)
  context.page.vouchers.value = [{ id: '42', title: '测试券', stock: '99' }]
  return { ...context.page, calls, pending, context }
}

test('successful order preserves the original string ID', async () => {
  const p = page()
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 1)
  assert.equal(p.calls.token, 1)
  assert.equal(p.calls.success, 1)
  assert.equal(p.coreResults.value['42'].orderId, '9007199254740993')
  assert.equal(p.purchasedMap.value['42'], true)
  assert.equal(p.vouchers.value[0].stock, '98')
  assert.equal(p.calls.stock, 1)
})
test('sold out offers waitlist without inventing an order, polling or resubmitting', async () => {
  const p = page()
  p.context.submitCoreSeckill = async () => { p.calls.submit++; return { success: true, data: { status: 'WAITLIST_AVAILABLE', reason: '库存不足，可加入候补' } } }
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 1); assert.equal(p.calls.offers, 1)
  assert.equal(p.coreResults.value['42'], null);assert.equal(p.calls.cancel, 0);assert.equal(p.calls.stock, 1)
})

test('lost submit response recovers the accepted order without another submit', async () => {
  const p = page()
  let currentCalls = 0
  p.context.getCurrentCoreOrder = async () => ({
    success: true, data: ++currentCalls === 1 ? null : p.pending,
  })
  p.context.submitCoreSeckill = async () => { p.calls.submit++; throw new Error('HTTP timeout') }
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 1)
  assert.equal(p.calls.token, 1)
  assert.equal(p.coreResults.value['42'].status, 'CREATED')
})

test('an existing pending request is queried without consuming another credential', async () => {
  const p = page()
  p.context.getCurrentCoreOrder = async () => ({ success: true, data: p.pending })
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 0)
  assert.equal(p.calls.token, 0)
  assert.equal(p.calls.success, 1)
})

test('poll budget expiry neither cancels nor resubmits and is not reported as success', async () => {
  const p = page()
  p.context.getCoreResult = async () => ({ success: true, data: p.pending })
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 1)
  assert.equal(p.calls.cancel, 0)
  assert.equal(p.calls.success, 0)
  assert.equal(p.coreResults.value['42'].status, 'PROCESSING')
  assert.equal(p.coreBusy.value['42'], false)
  await p.cancelPendingCore({ id: '42' })
  assert.equal(p.calls.cancel, 1)
  assert.equal(p.coreResults.value['42'].status, 'CANCELED')
})

test('cancel losing to order creation displays the committed result', async () => {
  const p = page()
  p.coreResults.value['42'] = p.pending
  p.context.cancelCoreOrder = async () => ({ success: true, data: { ...p.pending, status: 'CREATED' } })
  await p.cancelPendingCore({ id: '42' })
  assert.equal(p.purchasedMap.value['42'], true)
})


test('an immediately created order also refreshes inventory', async () => {
  const p = page()
  p.context.submitCoreSeckill = async () => ({ success: true, data: { ...p.pending, status: 'CREATED' } })
  await p.submitCore({ id: '42' })
  assert.equal(p.vouchers.value[0].stock, '98')
  assert.equal(p.calls.stock, 1)
})

test('rechecking an existing order reloads server stock without subtracting it again', async () => {
  const p = page()
  p.context.getCurrentCoreOrder = async () => ({ success: true, data: { ...p.pending, status: 'CREATED' } })
  await p.submitCore({ id: '42' })
  await p.submitCore({ id: '42' })
  assert.equal(p.calls.submit, 0)
  assert.equal(p.calls.token, 0)
  assert.equal(p.vouchers.value[0].stock, '98')
})

test('inventory refresh failure preserves the successful order and previous stock', async () => {
  const p = page()
  p.context.getVoucherList = async () => ({ success: false, errorMsg: 'temporary outage' })
  await p.submitCore({ id: '42' })
  assert.equal(p.coreResults.value['42'].status, 'CREATED')
  assert.equal(p.purchasedMap.value['42'], true)
  assert.equal(p.vouchers.value[0].stock, '99')
  assert.equal(p.calls.success, 1)
  assert.equal(p.calls.errors.length, 0)
  assert.equal(p.calls.warnings.length, 1)
  assert.equal(p.coreBusy.value['42'], false)
})

test('view result displays order details and refreshes stock without placing an order', async () => {
  const p = page()
  p.coreResults.value['42'] = p.pending
  await p.viewCoreResult({ id: '42', title: '测试券' })
  assert.equal(p.calls.dialogs.length, 1)
  assert.match(p.calls.dialogs[0].message, /9007199254740993/)
  assert.match(p.calls.dialogs[0].message, /抢券成功/)
  assert.equal(p.vouchers.value[0].stock, '98')
  assert.equal(p.calls.submit, 0)
  assert.equal(p.calls.token, 0)
})

test('cancel refreshes released inventory from the server', async () => {
  const p = page()
  p.coreResults.value['42'] = p.pending
  p.context.getVoucherList = async () => ({ success: true, data: [{ id: '42', stock: '100' }] })
  await p.cancelPendingCore({ id: '42' })
  assert.equal(p.vouchers.value[0].stock, '100')
  assert.equal(p.purchasedMap.value['42'], false)
})
