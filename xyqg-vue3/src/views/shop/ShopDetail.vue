<script setup>
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ArrowLeft, ArrowRight, Location, Timer } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { getShopById } from '@/api/shop'
import { getVoucherList, getCoreMode } from '@/api/voucher'
import { useUserStore } from '@/stores'
import { useCoreSeckill } from '@/composables/useCoreSeckill'
import { useCoreWaitlist } from '@/composables/useCoreWaitlist'
import CoreWaitlistPanel from '@/components/CoreWaitlistPanel.vue'
import SaleReminderPanel from '@/components/SaleReminderPanel.vue'
import { formatCents as formatPrice } from '@/utils/money'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const rate = ref(4.5)
const shop = ref({})
const vouchers = ref([])
const coreMode = ref(true)
const waitlistEnabled = ref(false)
const waitlistSupported = ref(false)
const waitlistSuggested = ref({})
let disposed = false
onUnmounted(() => {
  disposed = true
})

const loadVoucherList = async (shopId) => {
  const res = await getVoucherList(shopId)
  if (!res?.success || !Array.isArray(res.data))
    throw new Error(res?.errorMsg || '获取优惠券列表失败')
  if (!disposed) vouchers.value = res.data
}
const {
  coreResults,
  coreBusy,
  coreResultBusy,
  purchasedMap,
  checkCoreResult,
  rememberCoreResult,
  submitCore,
  cancelPendingCore,
  viewCoreResult
} = useCoreSeckill({
  refreshStock: () => loadVoucherList(route.params.id),
  userStore,
  router,
  onWaitlistOffer: v => { waitlistSuggested.value[String(v.id)] = true },
  onResult: (id, result) => syncOrderResult(id, result)
})
const { waitResults, waitBusy, checkWaitlist, syncOrderResult, joinWaitlist, cancelWaitlist, viewWaitlist } = useCoreWaitlist({
  userStore, router, refreshStock: () => loadVoucherList(route.params.id), onOrder: rememberCoreResult
})
const canJoinWaitlist = v => waitlistEnabled.value && !isNotBegin(v) && !isEnd(v) && !isPurchased(v.id)
  && coreResults.value[String(v.id)]?.status !== 'PROCESSING'
  && (!waitResults.value[String(v.id)] || ['CANCELED','EXPIRED','INELIGIBLE'].includes(waitResults.value[String(v.id)].status))
  && (Number(v.stock) < 1 || waitlistSuggested.value[String(v.id)])
const isPurchased = (id) => !!purchasedMap.value[String(id)]
const seckill = (v) => submitCore(v)
const refreshPurchaseStatus = async () => {
  if (!userStore.token) return
  await Promise.all(
    vouchers.value.map(async v => {
      await checkCoreResult(v).catch(() => {})
      if (waitlistSupported.value) await checkWaitlist(v).catch(() => {})
    })
  )
}
const queryShopById = async (id) => {
  try {
    const res = await getShopById(id)
    if (!res?.success || !res.data) throw new Error('店铺不存在')
    const data = res.data
    data.images = (data.images || '').split(',').filter(Boolean)
    if (!disposed) shop.value = data
  } catch {
    ElMessage.error('获取店铺详情失败')
  }
}
const queryVoucher = async (id) => {
  try {
    await loadVoucherList(id)
    await refreshPurchaseStatus()
  } catch {
    ElMessage.error('获取优惠券列表失败')
  }
}
const isNotBegin = (v) => new Date(v.beginTime).getTime() > Date.now()
const isEnd = (v) => new Date(v.endTime).getTime() < Date.now()
const formatTime = (v) => {
  const format = (value) => {
    const d = new Date(value)
    return `${d.getMonth() + 1}月${d.getDate()}日 ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  }
  return `${format(v.beginTime)} ~ ${format(v.endTime)}`
}
const goBack = () => router.back()
const filteredVouchers = computed(() => vouchers.value.filter((v) => !isEnd(v) || waitResults.value[String(v.id)]))
onMounted(async () => {
  try {
    const mode = await getCoreMode()
    if (!mode?.success || !mode.data?.enabled)
      throw new Error('核心抢券服务未启用')
    waitlistEnabled.value = !!mode.data.waitlistEnabled
    waitlistSupported.value = !!(mode.data.waitlistSupported || mode.data.waitlistEnabled)
    queryShopById(route.params.id)
    queryVoucher(route.params.id)
  } catch {
    ElMessage.error('无法连接抢券服务，请刷新重试')
  }
})
</script>

<template>
  <div class="shop-detail-container">
    <!-- 头部 -->
    <div class="header">
      <div class="header-back-btn" @click="goBack">
        <el-icon><ArrowLeft /></el-icon>
      </div>
      <div class="header-title"></div>
      <div class="header-share">...</div>
    </div>

    <!-- 店铺信息 -->
    <div class="shop-info-box">
      <div class="shop-title">{{ shop.name }}</div>
      <div class="shop-rate">
        <el-rate
          v-model="shop.score"
          disabled
          :max="5"
          :value="shop.score / 10"
          text-color="#F63"
          show-score
        />
        <span>{{ shop.comments }}条</span>
      </div>
      <div class="shop-rate-info">口味:4.9 环境:4.8 服务:4.7</div>
      <div class="shop-rank">
        <img src="/imgs/bd.png" width="63" height="20" alt="" />
        <span>拱墅区好评榜第3名</span>
        <div>
          <el-icon><ArrowRight /></el-icon>
        </div>
      </div>
      <div class="shop-images">
        <div v-for="(s, i) in shop.images" :key="i">
          <img :src="s" alt="" />
        </div>
      </div>
      <div class="shop-address">
        <div>
          <el-icon><Location /></el-icon>
        </div>
        <span>{{ shop.address }}</span>
        <div
          style="width: 10px; flex-grow: 2; text-align: center; color: #e1e2e3"
        >
          |
        </div>
        <div style="margin: 0 5px">
          <img
            src="https://p0.meituan.net/travelcube/bf684aa196c870810655e45b1e52ce843484.png@24w_16h_40q"
            alt=""
          />
        </div>
        <div>
          <img
            src="https://p0.meituan.net/travelcube/9277ace32123e0c9f59dedf4407892221566.png@24w_24h_40q"
            alt=""
          />
        </div>
      </div>
    </div>

    <div class="shop-divider"></div>

    <!-- 营业时间 -->
    <div class="shop-open-time">
      <span>
        <el-icon><Timer /></el-icon>
      </span>
      <div>营业时间</div>
      <div>{{ shop.openHours }}</div>
      <span class="line-right">
        查看详情
        <el-icon><ArrowRight /></el-icon>
      </span>
    </div>

    <div class="shop-divider"></div>

    <!-- 优惠券 -->
    <div class="shop-voucher">
      <div>
        <span class="voucher-icon">券</span>
        <span style="font-weight: bold">代金券</span>
      </div>
      <div class="voucher-box" v-for="v in filteredVouchers" :key="v.id">
        <div class="voucher-circle">
          <div class="voucher-b"></div>
          <div class="voucher-b"></div>
          <div class="voucher-b"></div>
        </div>
        <div class="voucher-left">
          <div class="voucher-title">{{ v.title }}</div>
          <div class="voucher-subtitle">{{ v.subTitle }}</div>
          <el-button
            v-if="v.type"
            link
            type="primary"
            @click="router.push('/voucherDetail/' + v.id)"
            >查看活动详情</el-button
          >
          <div class="voucher-price">
            <div>￥ {{ formatPrice(v.payValue) }}</div>
            <span>{{ (v.payValue * 10) / v.actualValue }}折</span>
          </div>
        </div>
        <div class="voucher-right">
          <div v-if="v.type" class="seckill-box">
            <div
              class="voucher-btn"
              :class="{
                'disable-btn':
                  isNotBegin(v) ||
                  isEnd(v) ||
                  v.stock < 1 ||
                  isPurchased(v.id) ||
                  waitResults[String(v.id)]?.status === 'WAITING' ||
                  coreBusy[String(v.id)]
              }"
              @click="seckill(v)"
            >
              {{
                waitResults[String(v.id)]?.status === 'WAITING'
                  ? '候补排队中'
                  : coreMode && coreBusy[String(v.id)]
                  ? '正在查询结果…'
                  : '限时抢购'
              }}
            </div>
            <div class="seckill-stock">
              剩余 <span>{{ v.stock }}</span> 张
            </div>
            <CoreWaitlistPanel v-if="waitlistSupported && (waitResults[String(v.id)] || canJoinWaitlist(v))" :result="waitResults[String(v.id)]"
              :busy="!!waitBusy[String(v.id)]" :can-join="canJoinWaitlist(v)"
              @join="joinWaitlist(v)" @refresh="viewWaitlist(v)" @cancel="cancelWaitlist(v)" />
            <div class="seckill-time">{{ formatTime(v) }}</div>
            <SaleReminderPanel :activity="v" @plan="p => { v.beginTime = p.beginTime; v.endTime = p.endTime }" />
            <div
              v-if="coreMode && coreResults[String(v.id)]"
              class="core-order-status"
              aria-live="polite"
            >
              <div>订单号：{{ coreResults[String(v.id)].orderId }}</div>
              <div v-if="coreResults[String(v.id)].status === 'PROCESSING'">
                处理中，请勿重复提交
              </div>
              <div v-else-if="coreResults[String(v.id)].status === 'CREATED'">
                抢券成功
              </div>
              <div v-else>已取消：{{ coreResults[String(v.id)].reason }}</div>
              <el-button
                link
                type="primary"
                :loading="coreResultBusy[String(v.id)]"
                @click="viewCoreResult(v)"
                >查看结果</el-button
              >
              <el-button
                v-if="coreResults[String(v.id)].status === 'CREATED'"
                link
                type="primary"
                @click="
                  router.push(`/orders/${coreResults[String(v.id)].orderId}`)
                "
                >查看订单</el-button
              >
              <el-button
                v-if="coreResults[String(v.id)].status === 'PROCESSING'"
                link
                type="warning"
                @click="cancelPendingCore(v)"
                >取消本次请求</el-button
              >
            </div>
          </div>
          <div class="voucher-btn" v-else>抢购</div>
        </div>
      </div>
    </div>

    <div class="shop-divider"></div>

    <!-- 评论 -->
    <div class="shop-comments">
      <div class="comments-head">
        <div>网友评价 <span>（119）</span></div>
        <div>
          <el-icon><ArrowRight /></el-icon>
        </div>
      </div>
      <div class="comment-tags">
        <div class="tag">味道赞(19)</div>
        <div class="tag">牛肉赞(16)</div>
        <div class="tag">菜品不错(11)</div>
        <div class="tag">回头客(4)</div>
        <div class="tag">分量足(4)</div>
        <div class="tag">停车方便(3)</div>
        <div class="tag">海鲜棒(3)</div>
        <div class="tag">饮品赞(3)</div>
        <div class="tag">朋友聚餐(6)</div>
      </div>
      <div class="comment-list">
        <div class="comment-box" v-for="i in 3" :key="i">
          <div class="comment-icon">
            <img
              src="https://p0.meituan.net/userheadpicbackend/57e44d6eba01aad0d8d711788f30a126549507.jpg%4048w_48h_1e_1c_1l%7Cwatermark%3D0"
              alt=""
            />
          </div>
          <div class="comment-info">
            <div class="comment-user">叶小乙 <span>Lv5</span></div>
            <div style="display: flex">
              打分
              <el-rate disabled v-model="rate"></el-rate>
            </div>
            <div style="padding: 5px 0; font-size: 14px">
              某平台上买的券，价格可以当工作餐吃，虽然价格便宜，但是这家店一点都没有...
            </div>
            <div class="comment-images">
              <img
                src="https://qcloud.dpfile.com/pc/6T7MfXzx7USPIkSy7jzm40qZSmlHUF2jd-FZUL6WpjE9byagjLlrseWxnl1LcbuSGybIjx5eX6WNgCPvcASYAw.jpg"
                alt=""
              />
              <img
                src="https://qcloud.dpfile.com/pc/sZ5q-zgglv4VXEWU71xCFjnLM_jUHq-ylq0GKivtrz3JksWQ1f7oBWZsxm1DWgcaGybIjx5eX6WNgCPvcASYAw.jpg"
                alt=""
              />
              <img
                src="https://qcloud.dpfile.com/pc/xZy6W4NwuRFchlOi43DVLPFsx7KWWvPqifE1JTe_jreqdsBYA9CFkeSm2ZlF0OVmGybIjx5eX6WNgCPvcASYAw.jpg"
                alt=""
              />
              <img
                src="https://qcloud.dpfile.com/pc/xZy6W4NwuRFchlOi43DVLPFsx7KWWvPqifE1JTe_jreqdsBYA9CFkeSm2ZlF0OVmGybIjx5eX6WNgCPvcASYAw.jpg"
                alt=""
              />
            </div>
            <div>浏览641 &nbsp;&nbsp;&nbsp;&nbsp;评论5</div>
          </div>
        </div>
        <div
          style="
            display: flex;
            justify-content: space-between;
            padding: 15px 0;
            border-top: 1px solid #f1f1f1;
            margin-top: 10px;
          "
        >
          <div>查看全部119条评价</div>
          <div>
            <el-icon><ArrowRight /></el-icon>
          </div>
        </div>
      </div>
    </div>

    <div class="shop-divider"></div>

    <div class="copyright">XYQG · 优惠券秒杀与热点活动</div>
  </div>
</template>

<style scoped>
.core-order-status {
  margin-top: 8px;
  max-width: 230px;
  font-size: 12px;
  line-height: 1.7;
  color: #555;
  overflow-wrap: anywhere;
}
.shop-detail-container {
  min-height: 100vh;
  background-color: #f5f5f5;
}

.header {
  display: flex;
  align-items: center;
  padding: 10px;
  background-color: #fff;
  position: sticky;
  top: 0;
  z-index: 100;
}

.header-back-btn {
  padding: 5px;
  cursor: pointer;
}

.header-title {
  flex: 1;
  text-align: center;
  font-size: 16px;
  font-weight: bold;
}

.header-share {
  padding: 5px;
  cursor: pointer;
}

.shop-info-box {
  padding: 15px;
  background-color: #fff;
}

.shop-title {
  font-size: 18px;
  font-weight: bold;
  margin-bottom: 10px;
}

.shop-rate {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 5px;
}

.shop-rate-info {
  color: #666;
  font-size: 14px;
  margin-bottom: 10px;
}

.shop-rank {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.shop-images {
  display: flex;
  gap: 10px;
  margin-bottom: 10px;
  overflow-x: auto;
}

.shop-images img {
  width: 100px;
  height: 100px;
  object-fit: cover;
  border-radius: 4px;
}

.shop-address {
  display: flex;
  align-items: center;
  color: #666;
  font-size: 14px;
}

.shop-divider {
  height: 10px;
  background-color: #f5f5f5;
}

.shop-open-time {
  display: flex;
  align-items: center;
  padding: 15px;
  background-color: #fff;
}

.shop-open-time > div {
  margin-left: 10px;
}

.line-right {
  margin-left: auto;
  color: #666;
  display: flex;
  align-items: center;
  gap: 5px;
}

.shop-voucher {
  padding: 15px;
  background-color: #fff;
}

.voucher-icon {
  background-color: #f63;
  color: #fff;
  padding: 2px 5px;
  border-radius: 2px;
  margin-right: 5px;
}

.voucher-box {
  display: flex;
  margin-top: 10px;
  background-color: #fff;
  border: 1px solid #eee;
  border-radius: 10px;
  position: relative;
  overflow: hidden;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
  padding: 12px 12px 12px 16px;
}

.voucher-circle {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 10px;
  display: flex;
  flex-direction: column;
  justify-content: space-around;
}

.voucher-b {
  width: 10px;
  height: 10px;
  background-color: #f5f5f5;
  border-radius: 50%;
}

.voucher-left {
  flex: 1;
  padding: 10px;
  border-right: 1px solid #f0f0f0;
}

.voucher-title {
  font-size: 16px;
  font-weight: bold;
  margin-bottom: 5px;
}

.voucher-subtitle {
  color: #666;
  font-size: 14px;
  margin-bottom: 5px;
}

.voucher-price {
  color: #f63;
  font-size: 16px;
  display: flex;
  align-items: baseline;
  gap: 5px;
}

/* 放大价格数字，折扣轻量展示 */
.voucher-price div {
  font-size: 22px;
  font-weight: 700;
}
.voucher-price span {
  font-size: 14px;
  color: #ff6d6d;
  padding: 0 6px;
  line-height: 18px;
  border-radius: 9px;
  background-color: #fff2f0;
}

.voucher-right {
  flex: 0 0 220px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 10px;
}

.voucher-btn {
  width: 100%;
  max-width: 240px;
  height: 40px;
  line-height: 40px;
  border: none;
  border-radius: 20px;
  cursor: pointer;
  text-align: center;
  font-weight: 600;
  letter-spacing: 0.5px;
  color: #fff;
  background: linear-gradient(135deg, #ff7a45 0%, #ff4d4f 100%);
  box-shadow: 0 6px 14px rgba(255, 77, 79, 0.25);
}

.disable-btn {
  opacity: 0.7;
  cursor: not-allowed;
  background: #d9d9d9;
  box-shadow: none;
  color: #fff;
}

.seckill-box {
  display: flex;
  flex-direction: column;
  gap: 8px;
  text-align: left;
}

.seckill-stock {
  font-size: 12px;
  color: #8a8a8a;
  margin-top: 4px;
}
.seckill-stock span {
  display: inline-block;
  padding: 0 6px;
  line-height: 18px;
  border-radius: 9px;
  background-color: #fff5f0;
  color: #ff4d4f;
  margin: 0 2px;
}

.seckill-time {
  font-size: 12px;
  color: #8a8a8a;
}

.shop-comments {
  padding: 15px;
  background-color: #fff;
}

.comments-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
}

.comment-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 15px;
}

.tag {
  padding: 5px 10px;
  background-color: #f5f5f5;
  border-radius: 15px;
  font-size: 14px;
}

.comment-box {
  display: flex;
  margin-bottom: 15px;
}

.comment-icon img {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  margin-right: 10px;
}

.comment-info {
  flex: 1;
}

.comment-user span {
  color: #666;
  font-size: 12px;
  margin-left: 5px;
}

.comment-images {
  display: flex;
  gap: 5px;
  margin: 10px 0;
}

.comment-images img {
  width: 80px;
  height: 80px;
  object-fit: cover;
  border-radius: 4px;
}

.copyright {
  text-align: center;
  padding: 15px;
  color: #999;
  font-size: 12px;
}

/* 订单结果按行展示，长订单号在小屏幕上也能完整阅读。 */
:global(.core-result-dialog) {
  width: 420px;
  max-width: calc(100vw - 32px);
}

:global(.core-result-dialog .el-message-box__message p) {
  white-space: pre-line;
  overflow-wrap: anywhere;
}
</style>
