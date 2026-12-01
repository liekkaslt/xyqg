<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getActivityDetail, getActivityStock, getCoreMode } from '@/api/voucher'
import { useCoreSeckill } from '@/composables/useCoreSeckill'
import { useCoreWaitlist } from '@/composables/useCoreWaitlist'
import CoreWaitlistPanel from '@/components/CoreWaitlistPanel.vue'
import SaleReminderPanel from '@/components/SaleReminderPanel.vue'
import { useUserStore } from '@/stores'
import { formatCents as price } from '@/utils/money'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const detail = ref(null)
const inventory = ref(null)
const loading = ref(false)
const error = ref('')
const waitlistEnabled = ref(false)
const waitlistSupported = ref(false)
const waitlistSuggested = ref({})
let disposed = false
let clock
let loadVersion = 0
const now = ref(Date.now())
onUnmounted(() => {
  disposed = true
  clearInterval(clock)
})
const voucherId = computed(() => String(route.params.id))
const refreshStock = async (id = voucherId.value) => {
  const res = await getActivityStock(id)
  if (!res?.success) throw new Error(res?.errorMsg || '库存查询失败')
  if (!disposed && id === voucherId.value) inventory.value = res.data
}
const {
  coreResults,
  coreBusy,
  coreResultBusy,
  submitCore,
  cancelPendingCore,
  viewCoreResult,
  checkCoreResult,
  rememberCoreResult
} = useCoreSeckill({ refreshStock, userStore, router,
  onWaitlistOffer: v => { waitlistSuggested.value[String(v.id)] = true },
  onResult: (id, result) => syncOrderResult(id, result)
})
const { waitResults, waitBusy, checkWaitlist, syncOrderResult, joinWaitlist, cancelWaitlist, viewWaitlist } = useCoreWaitlist({
  userStore, router, refreshStock, onOrder: rememberCoreResult
})
const waitResult = computed(() => waitResults.value[voucherId.value])
const result = computed(() => coreResults.value[voucherId.value])
const busy = computed(() => coreBusy.value[voucherId.value])
const canClaim = computed(
  () =>
    detail.value?.status == 1 &&
    inventory.value?.available &&
    Number(inventory.value.stock) > 0 &&
    now.value >= new Date(detail.value.beginTime).getTime() &&
    now.value < new Date(detail.value.endTime).getTime() &&
    !busy.value &&
    waitResult.value?.status !== 'WAITING' &&
    !['CREATED', 'PROCESSING'].includes(result.value?.status)
)
const canJoinWaitlist = computed(() => waitlistEnabled.value && detail.value?.status == 1 && inventory.value?.available
  && now.value >= new Date(detail.value.beginTime).getTime() && now.value < new Date(detail.value.endTime).getTime()
  && !['CREATED','PROCESSING'].includes(result.value?.status)
  && (!waitResult.value || ['CANCELED','EXPIRED','INELIGIBLE'].includes(waitResult.value.status))
  && (Number(inventory.value.stock) < 1 || waitlistSuggested.value[voucherId.value]))
const time = (value) => (value ? String(value).replace('T', ' ') : '')
const load = async () => {
  const id = voucherId.value
  const version = ++loadVersion
  detail.value = null
  inventory.value = null
  loading.value = true
  error.value = ''
  try {
    let res
    for (let attempt = 0; attempt < 3; attempt++) {
      res = await getActivityDetail(id)
      if (res?.success || !res?.errorMsg?.includes('繁忙') || attempt === 2)
        break
      await new Promise((resolve) => setTimeout(resolve, 200))
      if (disposed || version !== loadVersion) return
    }
    if (!res?.success || !res.data)
      throw new Error(res?.errorMsg || '活动不存在')
    if (disposed || version !== loadVersion) return
    detail.value = res.data
    await refreshStock(id).catch(() =>
      ElMessage.warning('暂时无法查询库存，请稍后刷新')
    )
    if (disposed || version !== loadVersion) return
    const mode = await getCoreMode().catch(() => null)
    if (disposed || version !== loadVersion) return
    waitlistEnabled.value = !!mode?.data?.waitlistEnabled
    waitlistSupported.value = !!(mode?.data?.waitlistSupported || mode?.data?.waitlistEnabled)
    if (userStore.token) {
      const activity = detail.value
      await checkCoreResult(activity).catch(() => {})
      if (waitlistSupported.value && !disposed && version === loadVersion) await checkWaitlist(activity).catch(() => {})
    }
  } catch (e) {
    if (!disposed && version === loadVersion)
      error.value = e.message || '活动查询失败，请稍后重试'
  } finally {
    if (!disposed && version === loadVersion) loading.value = false
  }
}
onMounted(() => {
  clock = setInterval(() => {
    now.value = Date.now()
  }, 1000)
  load()
})
watch(voucherId, load)
</script>

<template>
  <main class="activity-page" v-loading="loading">
    <nav>
      <el-button text @click="router.back()">返回</el-button
      ><span>优惠券活动详情</span>
    </nav>
    <section v-if="error" class="activity-empty" role="alert">
      <p>{{ error }}</p>
      <el-button type="primary" @click="load">重新加载</el-button>
    </section>
    <template v-else-if="detail">
      <section class="activity-card">
        <p class="activity-label">限时抢券</p>
        <h1>{{ detail.title }}</h1>
        <p class="subtitle">{{ detail.subTitle }}</p>
        <div class="price">
          ￥{{ price(detail.payValue)
          }}<span>抵扣 ￥{{ price(detail.actualValue) }}</span>
        </div>
        <dl>
          <dt>活动时间</dt>
          <dd>{{ time(detail.beginTime) }} 至 {{ time(detail.endTime) }}</dd>
          <dt>参与条件</dt>
          <dd>
            {{
              detail.allowedLevels
                ? '会员等级：' + detail.allowedLevels
                : detail.minLevel != null && detail.minLevel !== ''
                  ? '最低会员等级：' + detail.minLevel
                  : '登录后可参与，每人限领一张'
            }}
          </dd>
          <dt>使用规则</dt>
          <dd class="rules">{{ detail.rules || '请咨询商家具体使用规则' }}</dd>
        </dl>
      </section>
      <section class="activity-card claim-card">
        <div class="stock">
          剩余
          <strong>{{
            inventory?.available ? inventory.stock : '暂不可用'
          }}</strong>
          张
        </div>
        <el-button
          link
          @click="
            refreshStock().catch(() =>
              ElMessage.warning('库存刷新失败，请稍后重试')
            )
          "
          >刷新库存</el-button
        >
        <el-button
          class="claim-button"
          type="primary"
          :disabled="!canClaim"
          :loading="busy"
          @click="submitCore(detail)"
        >
          {{
            waitResult?.status === 'WAITING'
              ? '候补排队中'
              : result?.status === 'CREATED'
              ? '已领取'
              : result?.status === 'PROCESSING'
                ? '正在处理'
                : '立即抢券'
          }}
        </el-button>
        <CoreWaitlistPanel v-if="waitlistSupported && (waitResult || canJoinWaitlist)" :result="waitResult" :busy="!!waitBusy[voucherId]"
          :can-join="!!canJoinWaitlist" @join="joinWaitlist(detail)" @refresh="viewWaitlist(detail)" @cancel="cancelWaitlist(detail)" />
        <SaleReminderPanel :activity="detail" @plan="p => { detail.beginTime = p.beginTime; detail.endTime = p.endTime }" />
        <div v-if="result" class="result" aria-live="polite">
          <p>订单号：{{ result.orderId }}</p>
          <p>
            {{
              result.status === 'CREATED'
                ? '抢券成功'
                : result.status === 'PROCESSING'
                  ? '处理中，请勿重复提交'
                  : result.reason || '本次抢券已取消'
            }}
          </p>
          <el-button
            link
            type="primary"
            :loading="coreResultBusy[voucherId]"
            @click="viewCoreResult(detail)"
            >查看结果</el-button
          >
          <el-button
            v-if="result.status === 'CREATED'"
            link
            type="primary"
            @click="router.push(`/orders/${result.orderId}`)"
            >查看订单</el-button
          >
          <el-button
            v-if="result.status === 'PROCESSING'"
            link
            type="warning"
            @click="cancelPendingCore(detail)"
            >取消本次请求</el-button
          >
        </div>
      </section>
    </template>
  </main>
</template>

<style scoped>
.activity-page {
  max-width: 780px;
  margin: 0 auto;
  padding: 20px 16px 64px;
  color: #303133;
}
nav {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 20px;
}
.activity-card {
  padding: 28px;
  margin-bottom: 18px;
  border: 1px solid #ececec;
  border-radius: 14px;
  background: white;
}
.activity-label {
  color: #f63;
  font-size: 14px;
  margin: 0 0 12px;
}
h1 {
  font-size: 25px;
  margin: 0 0 10px;
}
.subtitle {
  color: #606266;
}
.price {
  color: #f63;
  font-size: 32px;
  font-weight: 700;
  margin: 24px 0;
}
.price span {
  color: #909399;
  font-size: 14px;
  font-weight: 400;
  margin-left: 14px;
}
dl {
  display: grid;
  grid-template-columns: 80px 1fr;
  gap: 18px 12px;
  font-size: 14px;
  line-height: 1.8;
}
dt {
  color: #909399;
}
dd {
  margin: 0;
  overflow-wrap: anywhere;
}
.rules {
  white-space: pre-wrap;
}
.stock {
  display: inline-block;
  margin-right: 8px;
}
.stock strong {
  color: #f63;
}
.claim-button {
  width: 100%;
  margin: 22px 0 4px;
  height: 44px;
}
.result {
  margin-top: 18px;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.activity-empty {
  text-align: center;
  padding: 70px 16px;
}
</style>
