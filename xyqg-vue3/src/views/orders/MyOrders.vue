<script setup>
import { reactive, ref, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowLeft } from '@element-plus/icons-vue'
import { getMyOrders } from '@/api/orders'
import { createOrderPager, newOrderPageState } from '@/composables/orderPager'

const router = useRouter()
const range = ref([])
const state = reactive(newOrderPageState())
const pager = createOrderPager(state, getMyOrders)
const refresh = () =>
  pager.reload(
    range.value?.length === 2
      ? { from: range.value[0], to: range.value[1] }
      : {}
  )
const time = (value) => value?.replace('T', ' ') || ''
onMounted(refresh)
onUnmounted(pager.dispose)
</script>

<template>
  <main class="orders-page">
    <header class="orders-header">
      <el-button text :icon="ArrowLeft" @click="router.push('/InfoHtml')"
        >个人中心</el-button
      >
      <h1>我的订单</h1>
      <el-button text @click="router.push('/reconciliation')">对账记录</el-button>
      <el-button text :loading="state.loading" @click="refresh">刷新</el-button>
    </header>
    <section class="orders-filter">
      <p>已成功领取的优惠券</p>
      <el-date-picker
        v-model="range"
        type="datetimerange"
        value-format="YYYY-MM-DDTHH:mm:ss"
        start-placeholder="开始时间"
        end-placeholder="结束时间"
        range-separator="至"
        @change="refresh"
      />
      <small v-if="range?.length">按北京时间筛选，结束时间不含该时刻。</small>
    </section>
    <el-alert
      v-if="state.error"
      :title="state.error"
      type="error"
      :closable="false"
      show-icon
    />
    <section class="order-list" aria-live="polite">
      <article
        v-for="order in state.items"
        :key="order.orderId"
        class="order-card"
      >
        <div class="order-card-top">
          <h2>{{ order.title }}</h2>
          <el-tag :type="order.status === 'CREATED' ? 'success' : 'info'">{{
            order.status === 'CREATED' ? '抢券成功' : '已取消'
          }}</el-tag>
        </div>
        <p class="order-number">订单号：{{ order.orderId }}</p>
        <p class="order-time">{{ time(order.createTime) }}</p>
        <el-button
          type="primary"
          plain
          @click="router.push(`/orders/${order.orderId}`)"
          >查看详情</el-button
        >
      </article>
      <el-empty
        v-if="!state.loading && !state.error && !state.items.length"
        description="暂无订单，去逛逛优惠券吧"
      />
      <div class="orders-footer">
        <el-button
          v-if="state.hasMore"
          :loading="state.loading"
          @click="pager.more"
          >加载更多</el-button
        >
        <el-button
          v-else-if="state.error"
          @click="state.items.length ? pager.more() : refresh()"
          >重试</el-button
        >
        <p v-else-if="state.loading">正在加载订单…</p>
        <p v-else-if="state.items.length">已显示全部订单</p>
      </div>
    </section>
  </main>
</template>

<style scoped>
.orders-page {
  max-width: 760px;
  min-height: 100vh;
  margin: auto;
  padding: 0 16px 32px;
  background: #f7f8fa;
  color: #303133;
}
.orders-header {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  padding: 16px 0;
}
h1 {
  font-size: 22px;
  margin: 0;
}
.orders-filter {
  padding: 16px;
  margin-bottom: 18px;
  background: #fff;
  border-radius: 12px;
}
.orders-filter p {
  margin: 0 0 14px;
  color: #606266;
}
.orders-filter :deep(.el-date-editor) {
  max-width: 100%;
  width: 100%;
  box-sizing: border-box;
}
.orders-filter small {
  display: block;
  margin-top: 10px;
  color: #909399;
}
.order-card {
  padding: 20px;
  margin: 14px 0;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 12px;
}
.order-card-top {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: start;
}
h2 {
  font-size: 17px;
  margin: 0;
  line-height: 1.5;
}
.order-card-top :deep(.el-tag) {
  flex-shrink: 0;
}
.order-number {
  overflow-wrap: anywhere;
  color: #606266;
  font-size: 13px;
}
.order-time {
  color: #909399;
  font-size: 13px;
}
.orders-footer {
  padding: 12px;
  text-align: center;
  color: #909399;
  font-size: 13px;
}
@media (max-width: 480px) {
  .orders-page {
    padding-inline: 10px;
  }
  h1 {
    font-size: 19px;
  }
  .order-card {
    padding: 16px;
  }
}
</style>
