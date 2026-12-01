<script setup>
import { ref, watch, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft } from '@element-plus/icons-vue'
import { getMyOrder } from '@/api/orders'
import { formatCents as money } from '@/utils/money'

const route = useRoute()
const router = useRouter()
const order = ref(null)
const loading = ref(false)
const error = ref('')
let requestVersion = 0
onUnmounted(() => {
  requestVersion++
})
const load = async () => {
  const current = ++requestVersion
  loading.value = true
  error.value = ''
  order.value = null
  try {
    const response = await getMyOrder(route.params.id)
    if (current !== requestVersion) return
    if (!response?.success)
      throw new Error(response?.errorMsg || '订单加载失败')
    order.value = response.data
  } catch (reason) {
    if (current === requestVersion)
      error.value = reason?.message || '订单加载失败，请重试'
  } finally {
    if (current === requestVersion) loading.value = false
  }
}
watch(() => route.params.id, load, { immediate: true })
</script>

<template>
  <main class="order-detail-page" v-loading="loading">
    <header>
      <el-button text :icon="ArrowLeft" @click="router.push('/orders')"
        >我的订单</el-button
      >
      <h1>订单详情</h1>
    </header>
    <el-result
      v-if="error"
      icon="warning"
      title="暂时无法查看订单"
      :sub-title="error"
    >
      <template #extra><el-button @click="load">重新加载</el-button></template>
    </el-result>
    <template v-else-if="order">
      <section class="result-card">
        <el-tag :type="order.status === 'CREATED' ? 'success' : 'info'">{{
          order.status === 'CREATED' ? '抢券成功' : '已取消'
        }}</el-tag>
        <h2>{{ order.title }}</h2>
        <p>{{ order.subTitle }}</p>
        <div v-if="order.payValue != null" class="price">
          券价 ¥{{ money(order.payValue)
          }}<small>面额 ¥{{ money(order.actualValue) }}</small>
        </div>
        <el-button
          v-if="order.shopId"
          type="primary"
          plain
          @click="router.push(`/shopDetail/${order.shopId}`)"
          >查看店铺</el-button
        >
      </section>
      <section class="detail-card">
        <dl>
          <dt>订单号</dt>
          <dd>{{ order.orderId }}</dd>
          <dt>领取时间</dt>
          <dd>{{ order.createTime?.replace('T', ' ') }}</dd>
          <dt>优惠券编号</dt>
          <dd>{{ order.voucherId }}</dd>
        </dl>
        <p class="hint">优惠券名称和价格展示当前信息。</p>
      </section>
    </template>
  </main>
</template>

<style scoped>
.order-detail-page {
  max-width: 760px;
  min-height: 100vh;
  margin: auto;
  padding: 0 16px 32px;
  box-sizing: border-box;
  background: #f7f8fa;
  color: #303133;
}
header {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 16px 0;
}
h1 {
  font-size: 22px;
  margin: 0;
}
.result-card,
.detail-card {
  margin-bottom: 18px;
  padding: 24px;
  border-radius: 12px;
  background: #fff;
  border: 1px solid #ebeef5;
}
h2 {
  margin: 18px 0 10px;
  font-size: 22px;
}
.result-card p {
  color: #606266;
}
.price {
  margin: 24px 0;
  font-size: 24px;
  font-weight: 600;
  color: #ff6633;
}
.price small {
  display: inline-block;
  margin-left: 16px;
  font-size: 14px;
  color: #909399;
  font-weight: 400;
}
dl {
  display: grid;
  grid-template-columns: 90px minmax(0, 1fr);
  gap: 20px 14px;
  font-size: 14px;
}
dt {
  color: #909399;
}
dd {
  margin: 0;
  overflow-wrap: anywhere;
}
.hint {
  margin-top: 24px;
  font-size: 12px;
  color: #909399;
}
@media (max-width: 480px) {
  .result-card,
  .detail-card {
    padding: 18px;
  }
  dl {
    grid-template-columns: 70px minmax(0, 1fr);
  }
}
</style>
