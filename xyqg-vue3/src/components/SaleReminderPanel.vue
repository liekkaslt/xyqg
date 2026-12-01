<script setup>
import { ref, computed, watch, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores'
import { getReminder, subscribeReminder, cancelReminder } from '@/api/reminder'
const props = defineProps({ activity: { type: Object, required: true } })
const emit = defineEmits(['plan'])
const user = useUserStore(), router = useRouter(), state = ref(null), busy = ref(false), now = ref(Date.now())
let version = 0, disposed = false, poll, clock
const plan = computed(() => state.value?.plan || props.activity)
const upcoming = computed(() => plan.value?.status == 1 && new Date(plan.value.beginTime).getTime() > now.value)
const load = async () => {
  const ticket = ++version, token = user.token, id = String(props.activity.id)
  if (!token) { state.value = null; return }
  try {
    const res = await getReminder(id)
    if (!disposed && ticket === version && token === user.token && id === String(props.activity.id) && res?.success) {
      state.value = res.data
      if (res.data?.plan) emit('plan', res.data.plan)
    }
  } catch { /* Existing subscription state remains available for a manual retry. */ }
}
const change = async () => {
  if (!user.token) { ElMessage.warning('请先登录'); router.push('/register'); return }
  if (busy.value) return
  busy.value = true; const token = user.token, id = String(props.activity.id)
  try {
    const subscribed = !!state.value?.subscribed
    const res = await (subscribed ? cancelReminder(id) : subscribeReminder(id))
    if (token !== user.token || disposed || id !== String(props.activity.id)) return
    if (!res?.success) throw new Error(res?.errorMsg || '提醒订阅暂不可用')
    ElMessage.success(subscribed ? '已取消开售提醒' : '已订阅，开售后可在我的消息查看提醒')
  } catch (error) { if (!disposed && token === user.token) ElMessage.warning(error.message || '订阅结果待确认，请刷新查看') }
  finally { if (!disposed) { busy.value = false; await load() } }
}
watch(() => [props.activity.id, user.token], () => { state.value = null; void load() }, { immediate: true })
onMounted(() => { poll = setInterval(() => { if (document.visibilityState === 'visible') void load() }, 30000); clock = setInterval(() => { now.value = Date.now() }, 1000) })
onUnmounted(() => { disposed = true; version++; clearInterval(poll); clearInterval(clock) })
</script>
<template>
  <section v-if="upcoming || state?.subscribed || state?.canManage" class="sale-reminder">
    <el-button v-if="upcoming" size="small" :type="state?.subscribed ? 'info' : 'primary'" plain :loading="busy"
      :disabled="!state?.subscribed && state?.enabled === false" @click="change">
      {{ state?.subscribed ? '已订阅 · 取消提醒' : '提醒我' }}
    </el-button>
    <span v-if="state?.subscribed">{{ upcoming ? '开售后将发送站内提醒' : '本轮订阅已截止，请查看我的消息' }}</span>
    <el-button v-if="user.token" size="small" text @click="load">刷新提醒状态</el-button>
    <el-button v-if="state?.canManage" size="small" text @click="router.push(`/activity-admin/${activity.id}/sale-plan`)">开售设置</el-button>
  </section>
</template>
<style scoped>
.sale-reminder { margin-top: 10px; font-size: 12px; color: #777; display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
</style>
