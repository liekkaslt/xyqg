import { readFileSync } from 'node:fs'
import vm from 'node:vm'
import assert from 'node:assert/strict'
import { test } from 'node:test'
import { imageUrl } from '../xyqg-vue3/src/utils/image-url.js'

const read = path => readFileSync(new URL('../xyqg-vue3/src/' + path, import.meta.url), 'utf8')
const stripImports = source => source.replace(/^import\s+(?:['"][^'"]+['"]|[\s\S]*?\bfrom\s+['"][^'"]+['"]);?\s*$/gm, '')

test('images resolve public, old stored and uploaded URLs consistently', () => {
  assert.equal(imageUrl('/imgs/uploads/17/example.png'), '/imgs/uploads/17/example.png')
  assert.equal(imageUrl('/src/assets/imgs/bd.png'), '/imgs/bd.png')
  assert.equal(imageUrl('src/assets/imgs/bd.png'), '/imgs/bd.png')
  assert.equal(imageUrl('https://example.test/image.jpg'), 'https://example.test/image.jpg')
})
test('missing avatar and unsafe URL schemes use the fallback', () => {
  for (const value of [undefined, null, '', 'javascript:alert(1)', '//example.test/image', '/imgs/../secret', '/imgs/a\\b'])
    assert.equal(imageUrl(value), '/imgs/icons/default-icon.png')
})
function api(path, exports) {
  const calls = []
  const request = Object.assign(config => { calls.push([config]); return config },
    Object.fromEntries(['get', 'post', 'put', 'delete'].map(method => [method, (...args) => { calls.push([method, ...args]); return {} }])))
  const context = { request }; vm.createContext(context)
  vm.runInContext(stripImports(read(path)).replace(/\bexport\s+(?=const|function)/g, '') + '\nglobalThis.api = {' + exports.join(',') + '}', context)
  return { calls, ...context.api }
}
test('hot-blog pagination and follow cursor reach Axios in its config argument', () => {
  const p = api('api/user.js', ['indexQueryHotBlogsScroll', 'queryFollowBlogs'])
  p.indexQueryHotBlogsScroll(3); p.queryFollowBlogs({ lastId: 123456, offset: 2 })
  assert.equal(p.calls[0].length, 3); assert.equal(p.calls[0][2].params.current, 3)
  assert.equal(p.calls[1][1], '/blog/of/follow'); assert.equal(p.calls[1][2].params.offset, 2)
})
test('shop search and image deletion preserve their query parameters', () => {
  const p = api('api/blog.js', ['queryShopsByName', 'deleteBlogImage'])
  p.queryShopsByName('茶餐厅'); p.deleteBlogImage('/imgs/uploads/17/example.png')
  assert.equal(p.calls[0][2].params.name, '茶餐厅')
  assert.equal(p.calls[1][0], 'delete'); assert.equal(p.calls[1].length, 3)
  assert.equal(p.calls[1][2].params.name, '/imgs/uploads/17/example.png')
})
test('clearing a session removes both the persisted token and personal data', () => {
  const context = { ref: value => ({ value }), defineStore: (_name, factory) => factory() }; vm.createContext(context)
  vm.runInContext(stripImports(read('stores/modules/user.js')).replace('export const useUserStore', 'const useUserStore') + '\nglobalThis.store = useUserStore', context)
  context.store.setToken('secret-session'); context.store.setUserInfo({ id: '17' }); context.store.clearSession()
  assert.equal(context.store.token.value, ''); assert.equal(Object.keys(context.store.userInfo.value).length, 0)
})
function profile(overrides = {}) {
  const calls = { clears: 0, navigation: [], errors: [], follow: [] }
  const context = {
    ref: value => ({ value }), reactive: value => value, onMounted() {},
    useRouter: () => ({ push: route => calls.navigation.push(route) }),
    useUserStore: () => ({ clearSession() { calls.clears++ } }),
    ElMessage: { error: message => calls.errors.push(message) },
    userLogout: async () => ({ success: true }),
    queryFollowBlogs: async params => { calls.follow.push(params); return { success: true, data: { list: [], minTime: 100, offset: 0 } } },
    ...overrides
  }
  vm.createContext(context)
  const source = read('views/info/InfoHtml.vue').match(/<script setup>([\s\S]*?)<\/script>/)[1]
  vm.runInContext(stripImports(source) + '\nglobalThis.profile = {logout, loggingOut, queryBlogsOfFollow, params, followLoading}', context)
  return { calls, ...context.profile }
}
test('logout waits for server revocation before clearing local credentials', async () => {
  let finish; const response = new Promise(resolve => { finish = resolve })
  const p = profile({ userLogout: () => response }); const pending = p.logout()
  assert.equal(p.calls.clears, 0); await p.logout(); assert.equal(p.calls.clears, 0)
  finish({ success: true }); await pending
  assert.equal(p.calls.clears, 1); assert.deepEqual(p.calls.navigation, ['/login']); assert.equal(p.loggingOut.value, false)
})
test('failed server logout remains retryable and is not reported as success', async () => {
  const p = profile({ userLogout: async () => ({ success: false, errorMsg: 'Redis unavailable' }) })
  await p.logout(); assert.equal(p.calls.clears, 0); assert.equal(p.calls.navigation.length, 0)
  assert.equal(p.calls.errors[0], 'Redis unavailable'); assert.equal(p.loggingOut.value, false)
})
test('network failure releases the logout button without losing the session', async () => {
  const p = profile({ userLogout: async () => { throw new Error('offline') } })
  await p.logout(); assert.equal(p.calls.clears, 0); assert.equal(p.loggingOut.value, false)
})
test('follow page sends its saved cursor to the follow endpoint', async () => {
  const p = profile(); p.params.minTime = 12345; p.params.offset = 3
  await p.queryBlogsOfFollow(false)
  assert.equal(p.calls.follow[0].lastId, 12345); assert.equal(p.calls.follow[0].offset, 3)
  assert.equal(p.params.minTime, 100); assert.equal(p.followLoading.value, false)
})

function transport() {
  const calls = { clears: 0, navigation: [] }, handlers = {}
  const store = { token: 'old-session', clearSession() { calls.clears++; this.token = '' } }
  const instance = { interceptors: {
    request: { use: callback => { handlers.request = callback } },
    response: { use: (success, failure) => { handlers.success = success; handlers.failure = failure } }
  } }
  class CanceledError extends Error { constructor(message) { super(message); this.code = 'ERR_CANCELED' } }
  const context = {
    axios: { create: () => instance, CanceledError, isCancel: error => error?.code === 'ERR_CANCELED' },
    useUserStore: () => store, ElMessage: { error() {} }, router: { push: route => calls.navigation.push(route) }
  }
  vm.createContext(context)
  vm.runInContext(stripImports(read('utils/request.js')).replace(/^export default instance\s*$/m, '').replace(/^export \{ baseURL \}\s*$/m, ''), context)
  return { store, calls, handlers }
}
test('old account response cannot populate a different account session', async () => {
  const p = transport(), config = p.handlers.request({ headers: {} })
  p.store.token = 'new-session'
  await assert.rejects(p.handlers.success({ status: 200, config, data: { private: 'old account' } }), error => error.code === 'ERR_CANCELED')
  assert.equal(p.calls.clears, 0)
})
test('old unauthorized response cannot log out a newer account', async () => {
  const p = transport(), config = p.handlers.request({ headers: {} })
  p.store.token = 'new-session'
  await assert.rejects(p.handlers.failure({ config, response: { status: 401 } }), error => error.code === 'ERR_CANCELED')
  assert.equal(p.store.token, 'new-session'); assert.equal(p.calls.navigation.length, 0)
})
test('anonymous request started before login cannot clear the new login', async () => {
  const p = transport(); p.store.token = ''
  const config = p.handlers.request({ headers: {} }); p.store.token = 'new-session'
  await assert.rejects(p.handlers.failure({ config, response: { status: 401 } }), error => error.code === 'ERR_CANCELED')
  assert.equal(p.calls.clears, 0)
})
test('current session unauthorized response clears credentials and requests login', async () => {
  const p = transport(), config = p.handlers.request({ headers: {} })
  await assert.rejects(p.handlers.failure({ config, response: { status: 401 } }))
  assert.equal(p.store.token, ''); assert.equal(p.calls.clears, 1); assert.deepEqual(p.calls.navigation, ['/login'])
})

function editor(overrides = {}) {
  const calls = { created: 0, success: 0, errors: [], warnings: [], navigation: [] }
  const context = {
    ref: value => ({ value }), reactive: value => value, onMounted() {},
    useRouter: () => ({ push: route => calls.navigation.push(route) }), useUserStore: () => ({}),
    FormData: class { append() {} }, console: { error() {} },
    ElMessage: { error: message => calls.errors.push(message), warning: message => calls.warnings.push(message), success() { calls.success++ } },
    uploadBlogImage: async () => ({ success: false, errorMsg: 'upload rejected' }),
    deleteBlogImage: async () => ({ success: false, errorMsg: 'delete rejected' }),
    createBlog: async () => { calls.created++; return { success: false, errorMsg: 'write rejected' } }, ...overrides
  }
  vm.createContext(context)
  const source = read('views/blog/BlogEdit.vue').match(/<script setup>([\s\S]*?)<\/script>/)[1]
  vm.runInContext(stripImports(source) + '\nglobalThis.editor = {fileSelected, deletePic, publishBlog, params, selectedShop, fileList}', context)
  context.editor.params.title = 'title'; context.editor.params.content = 'content'
  return { calls, ...context.editor }
}
const settled = () => new Promise(resolve => setImmediate(resolve))
test('rejected image upload cannot append an undefined image URL', async () => {
  const p = editor(); p.fileSelected({ target: { files: [{}] } }); await settled()
  assert.equal(p.fileList.value.length, 0); assert.equal(p.calls.errors[0], 'upload rejected')
})
test('rejected image deletion preserves the visible image', async () => {
  const p = editor(); p.fileList.value = ['/imgs/uploads/17/a.png']; p.deletePic(0); await settled()
  assert.equal(p.fileList.value.length, 1); assert.equal(p.calls.errors[0], 'delete rejected')
})
test('publishing requires a shop before making a write request', async () => {
  const p = editor(); p.fileList.value = ['/imgs/uploads/17/a.png']; await p.publishBlog()
  assert.equal(p.calls.created, 0); assert.equal(p.calls.warnings[0], '请选择关联商户')
})
test('failed blog write is never displayed as successful publication', async () => {
  const p = editor(); p.fileList.value = ['/imgs/uploads/17/a.png']; p.selectedShop.value = { id: '1' }
  await p.publishBlog(); assert.equal(p.calls.created, 1); assert.equal(p.calls.success, 0)
  assert.equal(p.calls.navigation.length, 0); assert.equal(p.calls.errors[0], 'write rejected')
})

test('repeated deletion of one image issues one request and cannot remove its neighbour', async () => {
  let requests = 0, finish
  const p = editor({ deleteBlogImage: () => { requests++; return new Promise(resolve => { finish = resolve }) } })
  p.fileList.value = ['/imgs/uploads/17/a.png', '/imgs/uploads/17/b.png']
  p.deletePic(0); p.deletePic(0); assert.equal(requests, 1)
  finish({ success: true }); await settled()
  assert.equal(p.fileList.value.length, 1); assert.equal(p.fileList.value[0], '/imgs/uploads/17/b.png')
})
test('concurrent deletion finds each image by identity after indexes change', async () => {
  const replies = new Map(), p = editor({ deleteBlogImage: name => new Promise(resolve => replies.set(name, resolve)) })
  p.fileList.value = ['/imgs/uploads/17/a.png', '/imgs/uploads/17/b.png']; p.deletePic(0); p.deletePic(1)
  replies.get('/imgs/uploads/17/a.png')({ success: true }); await settled()
  replies.get('/imgs/uploads/17/b.png')({ success: true }); await settled()
  assert.equal(p.fileList.value.length, 0)
})
test('double publication while the first request is in flight creates one request', async () => {
  let requests = 0, finish
  const p = editor({ createBlog: () => { requests++; return new Promise(resolve => { finish = resolve }) } })
  p.params.title = 'title'; p.params.content = 'content'; p.selectedShop.value = { id: '1' }; p.fileList.value = ['/imgs/uploads/17/a.png']
  const pending = p.publishBlog(); await p.publishBlog(); assert.equal(requests, 1)
  finish({ success: true }); await pending; assert.equal(p.calls.success, 1)
})
