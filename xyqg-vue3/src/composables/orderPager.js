export const newOrderPageState = () => ({
  items: [],
  loading: false,
  error: '',
  cursor: null,
  hasMore: false
})

// A response from an older filter or a destroyed page cannot overwrite the current page.
export function createOrderPager(state, fetchPage) {
  let generation = 0
  let filters = {}
  let controller
  let disposed = false

  const load = async (reset) => {
    if (disposed || (!reset && (state.loading || !state.hasMore))) return
    if (reset) {
      generation++
      controller?.abort()
      Object.assign(state, newOrderPageState())
    }
    const current = generation
    controller = new AbortController()
    state.loading = true
    state.error = ''
    try {
      const response = await fetchPage(
        {
          ...filters,
          limit: 10,
          ...(state.cursor ? { before: state.cursor } : {})
        },
        controller.signal
      )
      if (disposed || current !== generation) return
      if (!response?.success)
        throw new Error(response?.errorMsg || '订单加载失败，请重试')
      const page = response.data
      const existing = new Set(state.items.map((item) => item.orderId))
      state.items.push(
        ...page.items.filter((item) => !existing.has(item.orderId))
      )
      state.cursor = page.nextCursor || null
      state.hasMore = page.hasMore === true && !!state.cursor
    } catch (error) {
      if (
        !disposed &&
        current === generation &&
        error?.code !== 'ERR_CANCELED'
      ) {
        state.error = error?.message || '订单加载失败，请重试'
      }
    } finally {
      if (!disposed && current === generation) state.loading = false
    }
  }
  return {
    reload(params = {}) {
      filters = { ...params }
      return load(true)
    },
    more() {
      return load(false)
    },
    dispose() {
      disposed = true
      generation++
      controller?.abort()
    }
  }
}
