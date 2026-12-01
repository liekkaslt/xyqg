<script setup>
import { ref, watch, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores'
import { useNoticeStore } from '@/stores/modules/notices'
import { getNotices, readNotice } from '@/api/reminder'
const router = useRouter(), user = useUserStore(), summary = useNoticeStore()
const items = ref([]), loading = ref(false), error = ref(''), cursor = ref(null), more = ref(false)
let generation = 0, openVersion = 0, disposed = false
const load = async (reset = false) => {
  if (!user.token) { router.push('/login'); return }
  if (loading.value && !reset) return
  const ticket = reset ? ++generation : generation, token = user.token
  loading.value = true; error.value = ''
  if (reset) { items.value = []; cursor.value = null }
  try {
    const res = await getNotices({ before: reset ? undefined : cursor.value, limit: 20 })
    if (ticket !== generation || token !== user.token) return
    if (!res?.success || !Array.isArray(res.data?.items)) throw new Error(res?.errorMsg || '消息暂不可用')
    const seen = new Set(items.value.map(i => String(i.id)))
    items.value.push(...res.data.items.filter(i => !seen.has(String(i.id))))
    cursor.value = res.data.nextCursor; more.value = !!res.data.hasMore
    void summary.refresh()
  } catch (e) { if (ticket === generation) error.value = e.message || '消息加载失败' }
  finally { if (ticket === generation) loading.value = false }
}
const open = async item => {
  const token = user.token, ticket = generation, operation = ++openVersion
  const current = () => !disposed && ticket === generation && operation === openVersion && token === user.token
  try {
    const res = await readNotice(item.id)
    if (!current()) return
    if (!res?.success) throw new Error(res?.errorMsg || '消息更新失败')
    item.read = true; void summary.refresh(); router.push(`/voucherDetail/${item.voucherId}`)
  } catch (e) { if (current()) ElMessage.warning(e.message || '请稍后重试') }
}
watch(() => user.token, () => { generation++; items.value = []; cursor.value = null; more.value = false; loading.value = false; void load(true) }, { immediate: true })
onUnmounted(() => { disposed = true; generation++; openVersion++ })
</script>
<template>
  <main class="inbox">
    <header><el-button text @click="router.back()">返回</el-button><h1>我的消息</h1><el-button :loading="loading" @click="load(true)">刷新</el-button></header>
    <p class="hint">开售提醒会保存在这里，库存和参与条件以活动页面为准。</p>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <el-empty v-if="!items.length && !loading && !error" description="暂无消息，订阅活动后可在这里查看开售提醒" />
    <article v-for="item in items" :key="item.id" :class="{ unread: !item.read }">
      <div class="title"><span v-if="!item.read" class="dot"></span>{{ item.title }}</div>
      <p>{{ item.content }}</p><small>{{ String(item.createdAt || '').replace('T', ' ') }}</small>
      <el-button link type="primary" @click="open(item)">查看活动</el-button>
    </article>
    <el-button v-if="more" :loading="loading" @click="load()">加载更多</el-button>
  </main>
</template>
<style scoped>
.inbox { max-width: 860px; margin: auto; padding: 20px 16px 100px; } header { display: flex; align-items: center; justify-content: space-between; } h1 { font-size: 24px; }
.hint, small { color: #888; } article { padding: 20px; margin: 15px 0; border: 1px solid #eee; border-radius: 12px; } .unread { background: #fff8f1; } .title { font-weight: 600; }
.dot { display: inline-block; width: 8px; height: 8px; background: #ff713d; border-radius: 50%; margin-right: 8px; } article p { color: #555; } article .el-button { float: right; }
</style>
