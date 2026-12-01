<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { getReconciliation } from '@/api/reconciliation'

const router = useRouter()
const items = ref([])
const progress = ref([])
const loading = ref(false)
const error = ref('')
const status = ref('')
const voucher = ref('')
const all = ref(false)
const canViewAll = ref(false)
const enabled = ref(true)
const next = ref(null)
const hasMore = ref(false)
let controller
let sequence = 0
const labels = { PENDING: '待处理', PROCESSING: '处理中', RETRY: '等待重试', RESOLVED: '已核对', MANUAL: '待人工核对' }
const types = {
  ORDER_MISSING: '正式订单缺失', ORDER_CONFLICT: '订单状态冲突', PROCESS_MISSING: '处理流水缺失',
  INDEX_MISSING: '订单索引缺失', INDEX_CONFLICT: '订单索引冲突', INDEX_ORPHAN: '索引归属异常',
  REDIS_STATE: '预扣状态待同步', EXPIRED_RESERVATION: '预扣超时', PENDING_MISSING: '恢复队列成员缺失',
  RESERVATION_INVALID: '预扣记录异常', RESERVATION_IDENTITY_CONFLICT: '预扣归属冲突',
  UNROUTABLE_ORDER: '订单月表未注册', STOCK_MISSING: '库存记录缺失', STOCK_INVALID: '库存值异常',
  ORDER_ROUTE_CONFLICT: '订单物理月份冲突', PROCESS_STATE_INVALID: '处理流水状态异常',
  REDIS_KEY_INVALID: 'Redis 记录结构异常', WAITLIST_STATE_INVALID: '候补记录待核对'
}
const time = value => value?.replace('T', ' ') || '—'
async function load(reset = true) {
  const ticket = ++sequence
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  error.value = ''
  if (reset) { items.value = []; next.value = null; hasMore.value = false }
  try {
    if (voucher.value && !/^[1-9]\d*$/.test(voucher.value)) throw new Error('请输入有效的活动 ID')
    const response = await getReconciliation({
      all: all.value, limit: 20,
      ...(status.value ? { status: status.value } : {}),
      ...(voucher.value ? { voucherId: voucher.value } : {}),
      ...(!reset && next.value ? { before: next.value } : {})
    }, controller.signal)
    if (ticket !== sequence) return
    if (!response.success) throw new Error(response.errorMsg || '对账记录加载失败')
    const data = response.data
    items.value = reset ? data.items : [...items.value, ...data.items]
    progress.value = data.progress || []
    canViewAll.value = data.canViewAll
    enabled.value = data.enabled
    next.value = data.nextCursor
    hasMore.value = data.hasMore
  } catch (e) {
    if (ticket === sequence && e.code !== 'ERR_CANCELED') error.value = e.response?.data?.errorMsg || e.message || '加载失败，请重试'
  } finally { if (ticket === sequence) loading.value = false }
}
onMounted(() => load())
onUnmounted(() => { sequence++; controller?.abort() })
</script>

<template>
  <main class="reconcile-page">
    <header>
      <el-button text @click="router.push('/orders')">返回我的订单</el-button>
      <h1>对账记录</h1>
      <el-button v-if="canViewAll" text @click="router.push('/operations')">链路运维</el-button>
      <el-button :loading="loading" @click="load()">刷新</el-button>
    </header>
    <p>查看异常的处理进度和核对结果。默认显示当前账号的记录。</p>
    <el-alert v-if="!enabled" title="自动对账当前已关闭，下面为已有记录。" type="info" :closable="false" />
    <section class="filters">
      <el-select v-model="status" placeholder="全部状态" clearable aria-label="处理状态" @change="load()">
        <el-option v-for="(label, value) in labels" :key="value" :label="label" :value="value" />
      </el-select>
      <el-input v-model.trim="voucher" placeholder="活动 ID（可选）" aria-label="活动 ID" @keyup.enter="load()" />
      <el-button @click="load()">查询</el-button>
      <el-checkbox v-if="canViewAll" v-model="all" @change="load()">查看全局记录</el-checkbox>
    </section>
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon />
    <section class="records" aria-live="polite" :aria-busy="loading">
      <article v-for="item in items" :key="item.id">
        <div class="record-heading">
          <h2>{{ types[item.issueType] || item.issueType }}</h2>
          <el-tag :type="item.status === 'RESOLVED' ? 'success' : item.status === 'MANUAL' ? 'warning' : 'info'">{{ labels[item.status] || item.status }}</el-tag>
        </div>
        <p>活动：{{ item.voucherId }}</p>
        <p v-if="item.orderId">订单号：{{ item.orderId }}</p>
        <p v-if="item.traceId">预扣流水：{{ item.traceId }}</p>
        <p>{{ item.detail }}</p>
        <p class="secondary">处理 {{ item.attempts }} 次 · 更新于 {{ time(item.updatedAt) }}</p>
        <p v-if="item.status === 'RETRY'" class="secondary">下次重试：{{ time(item.nextAttemptAt) }}</p>
      </article>
      <el-empty v-if="!loading && !error && !items.length" description="当前筛选下暂无对账异常记录" />
      <el-button v-if="hasMore" :loading="loading" @click="load(false)">加载更多</el-button>
    </section>
    <section v-if="all && progress.length" class="progress-list">
      <h2>扫描进度</h2>
      <div v-for="scan in progress" :key="scan.scan">
        <p>{{ scan.scan }} · 已完成 {{ scan.cycles }} 轮 · {{ time(scan.updatedAt) }}</p>
        <p v-if="scan.lastError" class="secondary">{{ scan.lastError }}</p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.reconcile-page { max-width: 900px; margin: auto; padding: 20px; color: #303133; }
header, .record-heading { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; justify-content: space-between; }
h1 { font-size: 22px; } h2 { font-size: 17px; margin: 0; }
.filters { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; margin: 20px 0; }
.filters :deep(.el-select), .filters :deep(.el-input) { width: 220px; max-width: 100%; }
.records { display: grid; gap: 16px; margin-top: 16px; }
article { padding: 18px; border: 1px solid #ebeef5; border-radius: 12px; background: #fff; overflow-wrap: anywhere; }
p { line-height: 1.6; } .secondary { color: #606266; font-size: 13px; }
.progress-list { margin-top: 24px; } .progress-list > div { border-bottom: 1px solid #ebeef5; padding: 8px 0; }
@media(max-width: 480px) { .reconcile-page { padding: 12px; } .filters :deep(.el-select), .filters :deep(.el-input) { width: 100%; } }
</style>
