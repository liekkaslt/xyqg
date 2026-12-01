<script setup>
import { watch, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { Bell } from '@element-plus/icons-vue'
import { ElNotification } from 'element-plus'
import { useUserStore } from '@/stores'
import { useNoticeStore } from '@/stores/modules/notices'
import { readNotice } from '@/api/reminder'
const user = useUserStore(), notices = useNoticeStore(), router = useRouter()
const popups = []
watch(() => user.token, token => {
  popups.splice(0).forEach(p => p.close())
  if (!token) { notices.stop(); return }
  notices.start(notice => {
    if (user.token !== token) return
    while (popups.length >= 3) popups.shift().close()
    popups.push(ElNotification({ title: notice.title || '活动开售提醒', message: notice.content, duration: 6000,
      onClick: () => {
        if (user.token !== token) return
        void readNotice(notice.id).then(() => notices.refresh()).catch(() => {})
        router.push(`/voucherDetail/${notice.voucherId}`)
      } }))
  })
}, { immediate: true })
const resume = () => { if (document.visibilityState === 'visible') void notices.refresh() }
onMounted(() => { document.addEventListener('visibilitychange', resume); window.addEventListener('focus', resume) })
onUnmounted(() => { document.removeEventListener('visibilitychange', resume); window.removeEventListener('focus', resume); notices.stop(); popups.forEach(p => p.close()) })
</script>
<template>
  <div v-if="user.token" class="notice-bell">
    <el-badge :value="notices.unread" :hidden="!notices.unread" :max="99">
      <el-button round :icon="Bell" @click="router.push('/notices')">我的消息</el-button>
    </el-badge>
  </div>
</template>
<style scoped>
.notice-bell { position: fixed; right: 18px; bottom: 82px; z-index: 1000; }
.notice-bell :deep(.el-button) { box-shadow: 0 3px 14px #0002; }
</style>
