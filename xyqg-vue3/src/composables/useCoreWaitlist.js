import { ref, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { joinWaitlist, getCurrentWaitlist, cancelWaitlist } from '@/api/voucher'

export function useCoreWaitlist({ userStore, router, refreshStock, onOrder }) {
  const waitResults = ref({})
  const waitBusy = ref({})
  const waitPolling = ref({})
  const versions = {}
  let disposed = false
  onUnmounted(() => { disposed = true })
  const sleep = ms => new Promise(resolve => setTimeout(resolve, ms))
  const nextVersion = v => (versions[String(v.id)] = (versions[String(v.id)] || 0) + 1)
  const syncOrderResult = (voucherId, order) => {
    const key = String(voucherId), entry = waitResults.value[key]
    if (disposed || !entry?.orderId || !order?.orderId || String(entry.orderId) !== String(order.orderId)
      || !['PROCESSING', 'CREATED', 'CANCELED'].includes(order.status)) return
    // Also invalidate in-flight waitlist reads. No callback: synchronization must not form a loop.
    nextVersion({ id: voucherId })
    waitResults.value[key] = { ...entry, status: order.status, reason: order.reason, position: 0 }
  }
  const remember = (v, value, ticket = nextVersion(v)) => {
    if (disposed || ticket !== versions[String(v.id)]) return false
    waitResults.value[String(v.id)] = value
    if (value?.orderId) onOrder(v.id, {
      orderId: value.orderId, voucherId: String(v.id), status: value.status, reason: value.reason
    })
    return true
  }
  const refresh = async () => {
    try { if (!disposed) await refreshStock() }
    catch { if (!disposed) ElMessage.warning('库存刷新失败，可稍后查看候补结果') }
  }
  const checkWaitlist = async v => {
    const ticket = nextVersion(v)
    const response = await getCurrentWaitlist(v.id)
    if (!response?.success) throw new Error(response?.errorMsg || '候补结果暂不可用')
    return remember(v, response.data, ticket) ? response.data : waitResults.value[String(v.id)]
  }
  const poll = async v => {
    const key = String(v.id)
    if (waitPolling.value[key]) return
    waitPolling.value[key] = true
    const until = Date.now() + 20000
    try {
      while (!disposed && Date.now() < until) {
        await sleep(1500)
        if (disposed) return
        let value
        try { value = await checkWaitlist(v) } catch { continue }
        if (!value || !['WAITING', 'PROCESSING'].includes(value.status)) {
          if (value?.status === 'CREATED') ElMessage.success('候补领取成功')
          await refresh()
          return
        }
      }
    } finally { waitPolling.value[key] = false }
  }
  const join = async v => {
    if (!userStore.token) { ElMessage.warning('请先登录'); router.push('/register'); return }
    const key = String(v.id)
    if (waitBusy.value[key]) return
    waitBusy.value[key] = true
    try {
      let value
      try {
        const response = await joinWaitlist(v.id)
        if (!response?.success) throw new Error(response?.errorMsg || '报名结果待确认')
        value = response.data
      } catch (error) {
        // A lost response must query the accepted signup, never create another registration.
        value = await checkWaitlist(v).catch(() => null)
        if (!value || !['WAITING', 'PROCESSING', 'CREATED'].includes(value.status)) throw error
      }
      remember(v, value)
      if (value?.status === 'CREATED') ElMessage.success('优惠券已领取成功')
      else if (value?.status === 'WAITING') ElMessage.success('已加入候补，可刷新查看进度')
      else ElMessage.info('已分配库存，正在处理')
      await refresh()
      if (['WAITING', 'PROCESSING'].includes(value?.status)) void poll(v)
    } catch (error) { if (!disposed) ElMessage.warning(error.message || '候补报名结果待确认') }
    finally { waitBusy.value[key] = false }
  }
  const cancel = async v => {
    const key = String(v.id), last = waitResults.value[key]
    if (!last?.registrationId || waitBusy.value[key]) return
    waitBusy.value[key] = true
    try {
      let value
      try {
        const response = await cancelWaitlist(v.id, last.registrationId)
        if (!response?.success) throw new Error(response?.errorMsg || '退出结果待确认')
        value = response.data
      } catch { value = await checkWaitlist(v) }
      remember(v, value)
      if (value?.status === 'CANCELED' && !value.orderId) ElMessage.info('已退出候补')
      else if (value?.orderId) {
        ElMessage.info(value.status === 'CREATED' ? '优惠券已领取成功' : '库存已分配，请查看领取结果')
        if (value.status === 'PROCESSING') void poll(v)
      } else ElMessage.info('已刷新当前候补状态')
      await refresh()
    } catch (error) { if (!disposed) ElMessage.warning(error.message || '退出结果待确认，请刷新查看') }
    finally { waitBusy.value[key] = false }
  }
  const view = async v => {
    const key = String(v.id)
    if (waitBusy.value[key]) return
    waitBusy.value[key] = true
    try { await checkWaitlist(v); await refresh() }
    catch (error) { if (!disposed) ElMessage.warning(error.message || '候补结果暂不可用') }
    finally { waitBusy.value[key] = false }
  }
  return { waitResults, waitBusy, waitPolling, checkWaitlist, syncOrderResult, joinWaitlist: join, cancelWaitlist: cancel, viewWaitlist: view }
}
