import '@/styles/core-seckill.css'
import { ref, onUnmounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  issueSeckillAccessToken,
  submitCoreSeckill,
  getCoreResult,
  getCurrentCoreOrder,
  cancelCoreOrder
} from '@/api/voucher'

export function useCoreSeckill({ refreshStock, userStore, router, onWaitlistOffer = () => {}, onResult = () => {} }) {
  const coreResults = ref({})
  const coreBusy = ref({})
  const coreResultBusy = ref({})
  const purchasedMap = ref({})
  const versions = {}
  const nextVersion = id => (versions[String(id)] = (versions[String(id)] || 0) + 1)
  let disposed = false
  onUnmounted(() => {
    disposed = true
  })
  const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
  const refreshVoucherStock = async () => {
    if (disposed) return
    try {
      await refreshStock()
    } catch {
      if (!disposed) ElMessage.warning('库存刷新失败，可点击查看结果重试')
    }
  }
  const rememberCoreResult = (voucherId, result, ticket) => {
    if (disposed || (ticket !== undefined && ticket !== versions[String(voucherId)])) return false
    nextVersion(voucherId)
    coreResults.value[String(voucherId)] = result
    purchasedMap.value[String(voucherId)] = result?.status === 'CREATED'
    onResult(voucherId, result)
    return true
  }

  const checkCoreResult = async (v) => {
    const key = String(v.id), ticket = nextVersion(v.id)
    const last = coreResults.value[key]
    let res
    try {
      res = last?.orderId
        ? await getCoreResult(v.id, last.orderId)
        : await getCurrentCoreOrder(v.id)
    } catch (error) {
      if (disposed || ticket !== versions[key]) return coreResults.value[key]
      throw error
    }
    if (disposed || ticket !== versions[key]) return coreResults.value[key]
    if (!res?.success) throw new Error(res?.errorMsg || '查询失败，请稍后重试')
    rememberCoreResult(v.id, res.data, ticket)
    return coreResults.value[key]
  }

  const pollCoreResult = async (v) => {
    const until = Date.now() + 15000
    while (!disposed && Date.now() < until) {
      await sleep(1000)
      if (disposed) return
      try {
        const result = await checkCoreResult(v)
        if (result?.status === 'CREATED') {
          ElMessage.success('抢券成功')
          return
        }
        if (result?.status === 'CANCELED') {
          ElMessage.warning(result.reason || '本次抢券已取消')
          return
        }
      } catch {
        // A polling timeout must never cancel or resubmit an accepted order.
      }
    }
    if (!disposed)
      ElMessage.info('请求仍在处理中，可点击查看结果；停止查询不会取消抢券')
  }

  const submitCore = async (v) => {
    if (!userStore.token) {
      ElMessage.warning('请先登录')
      router.push('/register')
      return
    }
    if (coreBusy.value[String(v.id)]) return
    coreBusy.value[String(v.id)] = true
    try {
      const current = await checkCoreResult(v)
      if (current?.status === 'CREATED') return
      if (current?.status === 'PROCESSING') {
        await pollCoreResult(v)
        return
      }
      const credential = await issueSeckillAccessToken(v.id)
      if (!credential?.success || !credential.data)
        throw new Error(credential?.errorMsg || '获取令牌失败')
      try {
        const res = await submitCoreSeckill(v.id, String(credential.data))
        if (!res?.success) throw new Error(res?.errorMsg || '暂时无法抢券')
        if (res.data?.status === 'WAITLIST_AVAILABLE') {
          onWaitlistOffer(v)
          ElMessage.info(res.data.reason || '库存不足，可加入候补')
          return
        }
        rememberCoreResult(v.id, res.data)
      } catch (e) {
        // The HTTP response may have been lost after Redis reserved stock.
        const recovered = await getCurrentCoreOrder(v.id)
        if (!recovered?.success || !recovered.data) throw e
        rememberCoreResult(v.id, recovered.data)
      }
      const result = coreResults.value[String(v.id)]
      if (result?.status === 'CREATED') ElMessage.success('抢券成功')
      else if (result?.status === 'CANCELED')
        ElMessage.warning(result.reason || '本次抢券已取消')
      else {
        ElMessage.info(
          result?.deliveryStatus === 'UNKNOWN'
            ? '发送结果正在确认，请勿重复提交'
            : '已受理，正在处理'
        )
        await pollCoreResult(v)
      }
    } catch (e) {
      ElMessage.error(e.message || '暂时无法抢券，请稍后查看结果')
    } finally {
      await refreshVoucherStock()
      coreBusy.value[String(v.id)] = false
    }
  }

  const cancelPendingCore = async (v) => {
    const result = coreResults.value[String(v.id)]
    if (!result?.orderId) return
    try {
      const res = await cancelCoreOrder(v.id, result.orderId)
      if (!res?.success) throw new Error(res?.errorMsg || '取消结果待确认')
      // A late cancellation response belongs only to the request it canceled.
      const current = coreResults.value[String(v.id)]
      if (disposed || (current?.orderId && String(current.orderId) !== String(result.orderId))) return
      rememberCoreResult(v.id, res.data)
      await refreshVoucherStock()
      ElMessage.info(
        res.data.status === 'CREATED'
          ? '订单已创建，无法取消待处理请求'
          : '已取消，库存释放由后台确认'
      )
    } catch (e) {
      ElMessage.warning(e.message || '取消结果待确认，请查看结果')
    }
  }

  const viewCoreResult = async (v) => {
    const key = String(v.id)
    if (coreResultBusy.value[key]) return
    coreResultBusy.value[key] = true
    try {
      const result = await checkCoreResult(v)
      await refreshVoucherStock()
      if (disposed) return
      if (!result) {
        ElMessage.info('暂无抢券记录')
        return
      }
      const statusText =
        {
          PROCESSING: '处理中，请勿重复提交',
          CREATED: '抢券成功',
          CANCELED: '本次抢券已取消'
        }[result.status] || '状态确认中'
      const details = [
        '优惠券：' + v.title,
        '订单号：' + result.orderId,
        '结果：' + statusText,
        result.reason ? '说明：' + result.reason : ''
      ]
        .filter(Boolean)
        .join('\n')
      await ElMessageBox.alert(details, '抢券结果', {
        confirmButtonText: '知道了',
        customClass: 'core-result-dialog'
      }).catch(() => {})
    } catch (e) {
      ElMessage.warning(e.message || '暂时无法查询')
    } finally {
      coreResultBusy.value[key] = false
    }
  }

  return {
    coreResults,
    coreBusy,
    coreResultBusy,
    purchasedMap,
    checkCoreResult,
    rememberCoreResult,
    submitCore,
    cancelPendingCore,
    viewCoreResult
  }
}
