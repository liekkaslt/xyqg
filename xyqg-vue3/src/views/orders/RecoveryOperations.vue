<script setup>
import { ref, onMounted, onUnmounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores'
import { recoveryPermissions, recoveryOverview, recoveryFailures, recoveryTasks, previewRecovery, createRecovery, pauseRecovery } from '@/api/recovery'

const router = useRouter(), user = useUserStore()
const allowed = ref(false), enabled = ref(false), loading = ref(false), acting = ref(false), error = ref(''), feedback = ref('')
const failures = ref([]), tasks = ref([]), metrics = ref([]), previews = ref([]), selected = ref([])
const voucher = ref(''), order = ref(''), dlqOnly = ref(false), nextFailure = ref(null), nextTask = ref(null)
const moreFailures = ref(false), moreTasks = ref(false), sharedQps = ref(0)
let generation = 0, disposed = false, timer, readController, actionController
const states = { WAITING: '待执行', RETRY: '等待重试', VERIFYING: '核对成单结果', SUCCEEDED: '已成单', SKIPPED: '已跳过', MANUAL: '待人工核对' }
const verdicts = { ELIGIBLE: '允许重放', ALREADY_CREATED: '已成单', CANCELED: '已取消', EXPIRED: '预扣超时', INVALID_RESERVATION: '预扣无效', MANUAL: '待人工核对', UNAVAILABLE: '暂时无法核对' }
const metricNames = {
  'seckill.core.consume.stage.duration': '消费阶段耗时', 'seckill.core.consume.client.wait.duration': '客户端接收后等待',
  'seckill.core.consume.client.wait.unavailable': '客户端等待测量缺失',
  'hikaricp.connections.acquire': '共享连接池获取耗时', 'hikaricp.connections.timeout': '共享连接池获取超时',
  'hikaricp.connections.active': '共享连接池使用中', 'hikaricp.connections.pending': '共享连接池等待数',
  'seckill.core.send': '下单消息发送', 'seckill.core.consume': '订单消息消费', 'seckill.core.settlement': '预扣结算',
  'seckill.core.send.duration': '发送耗时', 'seckill.core.consume.duration': '消费耗时', 'seckill.core.replay': '恢复任务',
  'seckill.core.replay.send': '重放消息发送', 'seckill.core.replay.send.duration': '重放发送耗时',
  'seckill.core.recovery.permit': '后台发送额度', 'seckill.core.dlq.archived': '死信归档',
  'seckill.core.dlq.scan': '死信扫描', 'seckill.core.dlq.retention.gap': '归档范围缺口', 'seckill.core.failure.archive': '失败记录保存'
}
const results = { confirmed: '已确认', unknown: '结果未知', retry: '重试', success: '成功', pending: '待结算',
  transaction: '事务调用（含提交或回滚）', order_lock: '处理流水初始化与加锁',
  reservation_check: 'Redis预扣校验', stock_deduct: '数据库条件扣库存', settlement: '提交后Redis结算',
  returned: '调用返回', threw: '调用抛出异常', initial: '首次投递', redelivery: '重复投递',
  unsupported_view: '客户端未提供时间', clock_or_timestamp: '时间戳异常',
  normal: '正常链路', replay: '恢复链路', CREATED: '已成单', CANCELED: '已取消', ALLOWED: '已放行', LIMITED: '额度不足',
  COOLDOWN: '订单冷却中', UNAVAILABLE: '暂不可用', unavailable: '暂不可用', ...states }
const activeTask = task => ['WAITING', 'RETRY', 'VERIFYING'].includes(task.status)
const taskLabel = task => task.paused && activeTask(task) ? '已暂停' : states[task.status] || task.status
const time = value => value?.replace('T', ' ') || '—'
const current = (ticket, token) => !disposed && generation === ticket && user.token === token
function unwrap(response) { if (!response?.success) throw new Error(response?.errorMsg || '请求未完成'); return response.data }
function clearPreview() { previews.value = []; feedback.value = '' }
function selectionChanged(rows) { selected.value = rows.map(row => String(row.id)); clearPreview() }
function validFilters() {
  if ([voucher.value, order.value].some(value => value && !/^[1-9]\d{0,18}$/.test(value))) throw new Error('请输入有效的活动或订单编号')
}
async function load(reset = true) {
  const ticket = ++generation, token = user.token
  readController?.abort(); readController = new AbortController()
  actionController?.abort(); acting.value = false
  loading.value = true; error.value = ''; clearPreview(); selected.value = []
  if (reset) { failures.value = []; tasks.value = []; nextFailure.value = null; nextTask.value = null }
  try {
    const permission = unwrap(await recoveryPermissions(readController.signal))
    if (!current(ticket, token)) return
    allowed.value = permission.canManage; enabled.value = permission.enabled
    if (!allowed.value) { failures.value = []; tasks.value = []; metrics.value = []; return }
    validFilters()
    const params = { limit: 20, dlqOnly: dlqOnly.value, ...(voucher.value ? { voucherId: voucher.value } : {}), ...(order.value ? { orderId: order.value } : {}) }
    const [overview, fs, ts] = await Promise.all([
      recoveryOverview(readController.signal),
      !reset && !moreFailures.value ? Promise.resolve({ success: true, data: { items: [], hasMore: false, nextCursor: null } }) : recoveryFailures({ ...params, ...(!reset && nextFailure.value ? { before: nextFailure.value } : {}) }, readController.signal),
      !reset && !moreTasks.value ? Promise.resolve({ success: true, data: { items: [], hasMore: false, nextCursor: null } }) : recoveryTasks({ limit: 20, ...(!reset && nextTask.value ? { before: nextTask.value } : {}) }, readController.signal)
    ])
    if (!current(ticket, token)) return
    const o = unwrap(overview), f = unwrap(fs), t = unwrap(ts)
    // The application's JSON configuration serializes numeric values as strings.
    metrics.value = o.metrics.map(metric => ({ ...metric, count: Number(metric.count), totalMillis: Number(metric.totalMillis), maxMillis: Number(metric.maxMillis) }))
    sharedQps.value = o.sharedQps; enabled.value = o.enabled
    failures.value = reset ? f.items : [...failures.value, ...f.items]; nextFailure.value = f.nextCursor; moreFailures.value = f.hasMore
    tasks.value = reset ? t.items : [...tasks.value, ...t.items]; nextTask.value = t.nextCursor; moreTasks.value = t.hasMore
  } catch (e) { if (current(ticket, token) && e.code !== 'ERR_CANCELED') error.value = e.response?.data?.errorMsg || e.message }
  finally { if (current(ticket, token)) loading.value = false }
}
async function action(operation, apply) {
  if (acting.value || loading.value || !allowed.value) return
  const ticket = generation, token = user.token
  actionController?.abort(); actionController = new AbortController(); acting.value = true; error.value = ''; feedback.value = ''
  try {
    const value = unwrap(await operation(actionController.signal))
    if (current(ticket, token)) apply(value)
  } catch (e) { if (current(ticket, token) && e.code !== 'ERR_CANCELED') error.value = e.response?.data?.errorMsg || e.message }
  finally { if (current(ticket, token)) acting.value = false }
}
function preview() { if (selected.value.length && selected.value.length <= 20) action(signal => previewRecovery([...selected.value], signal), value => { previews.value = value }) }
function create() {
  const ids = previews.value.filter(item => item.code === 'ELIGIBLE' && !item.taskId && selected.value.includes(String(item.failureId))).map(item => String(item.failureId))
  if (!ids.length || !enabled.value) return
  action(signal => createRecovery(ids, signal), value => { feedback.value = value.map(item => `${item.failureId}：${item.reason}`).join('；'); previews.value = [] })
}
function toggle(task) {
  action(signal => pauseRecovery(task.id, !task.paused, signal), () => { task.paused = !task.paused; feedback.value = task.paused ? '后续投递已暂停，在途消息仍可能完成' : '任务已继续，执行前会重新核对原订单与预扣' })
}
function resetSession() {
  generation++; readController?.abort(); actionController?.abort(); allowed.value = false
  failures.value = []; tasks.value = []; metrics.value = []; selected.value = []; clearPreview(); acting.value = false; loading.value = false
  if (!disposed && user.token) load()
}
watch(() => user.token, resetSession)
onMounted(() => { load(); timer = setInterval(() => { if (!loading.value && !acting.value && !selected.value.length && allowed.value) load() }, 15000) })
onUnmounted(() => { disposed = true; generation++; readController?.abort(); actionController?.abort(); clearInterval(timer) })
</script>

<template>
  <main class="operations-page">
    <header><el-button text @click="router.push('/reconciliation')">返回对账记录</el-button><h1>链路运维</h1><el-button :loading="loading" :disabled="acting" @click="load()">刷新</el-button></header>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <el-alert v-if="!loading && !allowed" title="当前账号没有链路运维权限，请使用已配置的维护账号。" type="info" :closable="false" />
    <template v-if="allowed">
      <el-alert v-if="!enabled" title="人工重放当前已关闭，已有记录仍可查看。" type="info" :closable="false" />
      <section><h2>当前实例指标</h2><p class="muted">计数和总耗时为本次启动以来累计值，连接池使用/等待数为当前值，最大耗时为滚动窗口值；集群趋势和队列积压在 Prometheus 中查看。后台恢复共享发送额度：{{ sharedQps }} 次/秒。</p>
        <p class="muted">客户端接收后等待包含 SDK 缓存及本地重试等待；事务耗时包含连接获取、加锁和提交等子阶段，不能将各阶段相加。连接池指标覆盖实例内共用物理池的全部请求。调用返回表示方法正常返回，成单和结算结果请结合对应业务指标查看。</p>
        <div class="metric-grid"><article v-for="(metric, index) in metrics" :key="index"><strong>{{ metricNames[metric.name] || metric.name }}</strong><p>{{ Object.values(metric.tags).map(tag => results[tag] || tag).join(' · ') || '累计' }}</p><b>{{ metric.count }}</b><span v-if="metric.totalMillis"> · 均值 {{ (metric.totalMillis / Math.max(1, metric.count)).toFixed(1) }} ms · 窗口最大 {{ metric.maxMillis.toFixed(1) }} ms</span></article></div>
        <el-empty v-if="!metrics.length" description="当前实例暂未产生链路指标" />
      </section>
      <section><h2>失败消息</h2><p class="muted">先预检再创建恢复任务。已成单、已取消、超时或预扣无效的消息会跳过，不会重新领取优惠券。</p>
        <div class="filters"><el-input v-model.trim="voucher" placeholder="活动编号" aria-label="活动编号" /><el-input v-model.trim="order" placeholder="原订单号" aria-label="原订单号" /><el-checkbox v-model="dlqOnly">仅看死信</el-checkbox><el-button :disabled="acting" @click="load()">查询</el-button></div>
        <el-table :data="failures" row-key="id" @selection-change="selectionChanged"><el-table-column type="selection" width="45" :selectable="() => !acting && !loading" /><el-table-column prop="id" label="记录编号" width="90" /><el-table-column prop="orderId" label="原订单号" min-width="200" /><el-table-column prop="voucherId" label="活动" width="100" /><el-table-column label="来源" width="90"><template #default="{ row }">{{ row.inDlq ? '死信' : '消费失败' }}</template></el-table-column><el-table-column prop="lastError" label="最近异常" min-width="220" /><el-table-column label="更新时间" min-width="180"><template #default="{ row }">{{ time(row.lastSeenAt) }}</template></el-table-column></el-table>
        <div class="actions"><el-button :disabled="!selected.length || selected.length > 20 || loading || acting" :loading="acting" @click="preview">预检所选（最多 20 条）</el-button><el-button v-if="moreFailures || moreTasks" :disabled="acting" :loading="loading" @click="load(false)">加载更多记录</el-button></div>
        <div v-if="previews.length" class="preview"><p v-for="item in previews" :key="item.failureId">{{ item.failureId }} · {{ verdicts[item.code] || item.code }}：{{ item.reason }}{{ item.taskId ? '（已有任务）' : '' }}</p><el-button type="primary" :disabled="!enabled || !previews.some(item => item.code === 'ELIGIBLE' && !item.taskId) || acting" :loading="acting" @click="create">创建可执行项的恢复任务</el-button></div>
        <el-alert v-if="feedback" :title="feedback" type="success" :closable="false" />
      </section>
      <section><h2>恢复任务</h2><p class="muted">投递确认后继续核对 MySQL 终态；暂停只停止后续投递，在途消息仍可能完成。</p>
        <article v-for="task in tasks" :key="task.id" class="task"><div class="task-title"><strong>任务 {{ task.id }} · {{ taskLabel(task) }}</strong><el-button v-if="activeTask(task)" :disabled="acting || loading" @click="toggle(task)">{{ task.paused ? '继续' : '暂停' }}</el-button></div><p>原订单：{{ task.orderId }}</p><p>投递 {{ task.attempts }} 次 · {{ task.deliveryStatus === 'CONFIRMED' ? 'Broker 已确认' : task.deliveryStatus === 'UNKNOWN' ? '投递结果未知' : '尚未投递' }}</p><p>{{ task.result || '等待执行' }}</p><p class="muted">更新于 {{ time(task.updatedAt) }}</p></article>
        <el-empty v-if="!tasks.length" description="暂无恢复任务" />
      </section>
    </template>
  </main>
</template>

<style scoped>
.operations-page{max-width:1120px;margin:auto;padding:20px;color:#303133}header,.filters,.actions,.task-title{display:flex;align-items:center;gap:12px;flex-wrap:wrap}header,.task-title{justify-content:space-between}h1{font-size:24px}h2{font-size:19px}section{margin-top:24px}p{line-height:1.65}.muted{color:#606266;font-size:13px}.filters{margin:16px 0}.filters :deep(.el-input){width:230px;max-width:100%}.metric-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:12px}.metric-grid article,.task,.preview{border:1px solid #e4e7ed;border-radius:10px;padding:16px;overflow-wrap:anywhere}.metric-grid p{font-size:13px;color:#606266}.metric-grid span{font-size:12px}.task{margin:12px 0}.actions{margin:16px 0}@media(max-width:600px){.operations-page{padding:12px}.filters :deep(.el-input){width:100%}}
</style>
