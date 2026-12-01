<script setup>
defineProps({ result: Object, busy: Boolean, canJoin: Boolean })
defineEmits(['join', 'refresh', 'cancel'])
const labels = { WAITING: '候补排队中', PROCESSING: '已分配，正在处理', CREATED: '候补领取成功',
  CANCELED: '候补已取消', EXPIRED: '活动已结束', INELIGIBLE: '当前不满足参与条件' }
</script>

<template>
  <section class="waitlist-panel" aria-live="polite">
    <el-button v-if="canJoin" type="primary" plain size="small" :loading="busy" @click="$emit('join')">加入候补</el-button>
    <template v-if="result">
      <div>{{ labels[result.status] || '候补状态确认中' }}</div>
      <div v-if="result.status === 'WAITING'">
        当前第 {{ result.position }} 位 · 共 {{ result.waiting }} 人
        <small>候补不保证领取成功</small>
      </div>
      <div v-else>{{ result.reason }}</div>
      <el-button size="small" text :loading="busy" @click="$emit('refresh')">刷新候补</el-button>
      <el-button v-if="result.status === 'WAITING'" size="small" text type="warning" :disabled="busy" @click="$emit('cancel')">退出候补</el-button>
    </template>
  </section>
</template>

<style scoped>
.waitlist-panel { margin-top: 10px; padding-top: 8px; border-top: 1px solid #f1f1f1; font-size: 13px; line-height: 1.7; color: #606266; }
.waitlist-panel small { display: block; color: #909399; }
</style>
