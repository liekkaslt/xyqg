<script setup>
import { ref, reactive, watch, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getMaintenancePermission, getSalePlan, changeSalePlan, publishActivity } from '@/api/reminder'
import { useUserStore } from '@/stores'
const route = useRoute(), router = useRouter()
const user = useUserStore()
const allowed = ref(false), loading = ref(false), saving = ref(false), error = ref(''), plan = ref(null), lookup = ref('')
const edit = reactive({ beginTime: '', endTime: '' })
const fresh = reactive({ shopId: '1', title: '', subTitle: '', rules: '', pay: 50, actual: 100, stock: 100, beginTime: '', endTime: '' })
let version = 0
const load = async () => {
  const ticket = ++version; loading.value = true; saving.value = false; error.value = ''; plan.value = null; allowed.value = false
  try {
    const permission = await getMaintenancePermission()
    if (ticket !== version) return
    allowed.value = permission?.success && permission.data === true
    if (!allowed.value) return
    if (route.params.id) {
      const res = await getSalePlan(route.params.id)
      if (ticket !== version) return
      if (!res?.success || !res.data) throw new Error(res?.errorMsg || '活动不存在')
      plan.value = res.data
      edit.beginTime = String(res.data.beginTime).replace('T', ' '); edit.endTime = String(res.data.endTime).replace('T', ' ')
    }
  } catch (e) { if (ticket === version) error.value = e.message || '无法加载开售设置' }
  finally { if (ticket === version) loading.value = false }
}
const change = async () => {
  if (saving.value || !plan.value) return
  const ticket = version, token = user.token
  saving.value = true
  try {
    const res = await changeSalePlan(plan.value.voucherId, { expectedVersion: plan.value.saleVersion, ...edit })
    if (ticket !== version || token !== user.token) return
    if (!res?.success) throw new Error(res?.errorMsg || '开售时间更新失败')
    ElMessage.success('新开售计划已保存'); await load()
  } catch (e) { ElMessage.warning(e.message || '请刷新后重试') }
  finally { if (ticket === version) saving.value = false }
}
const publish = async () => {
  if (saving.value) return
  const ticket = version, token = user.token
  saving.value = true
  try {
    const res = await publishActivity({ shopId: fresh.shopId, title: fresh.title, subTitle: fresh.subTitle, rules: fresh.rules,
      payValue: Math.round(Number(fresh.pay) * 100), actualValue: Math.round(Number(fresh.actual) * 100), stock: fresh.stock,
      beginTime: fresh.beginTime, endTime: fresh.endTime, allowedLevels: null, minLevel: null })
    if (ticket !== version || token !== user.token) return
    if (!res?.success || !res.data) throw new Error(res?.errorMsg || '发布失败，请检查表单')
    ElMessage.success('活动已发布'); router.push(`/activity-admin/${res.data}/sale-plan`)
  } catch (e) { ElMessage.warning(e.message || '发布失败') }
  finally { if (ticket === version) saving.value = false }
}
watch(() => [route.params.id, user.token], load, { immediate: true })
onUnmounted(() => { version++ })
</script>
<template>
  <main class="sale-admin" v-loading="loading">
    <header><el-button text @click="router.back()">返回</el-button><h1>活动开售设置</h1></header>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <el-empty v-if="!loading && !allowed && !error" description="当前账号没有活动维护权限，请联系维护人员" />
    <template v-if="allowed">
      <el-input v-model="lookup" placeholder="输入活动编号"><template #append><el-button @click="lookup && router.push(`/activity-admin/${lookup}/sale-plan`)">打开活动</el-button></template></el-input>
      <section v-if="plan">
        <h2>{{ plan.title }}</h2><p>活动编号：{{ plan.voucherId }}</p>
        <p>仅未开售且没有领取记录的活动可以改期，已有订阅继续有效。</p>
        <el-form label-position="top">
          <el-form-item label="开售时间"><el-date-picker v-model="edit.beginTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" /></el-form-item>
          <el-form-item label="结束时间"><el-date-picker v-model="edit.endTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" /></el-form-item>
          <el-button type="primary" :loading="saving" @click="change">保存开售时间</el-button>
          <el-button @click="router.push(`/voucherDetail/${plan.voucherId}`)">查看活动</el-button>
          <el-button text @click="router.push('/activity-admin')">发布新活动</el-button>
        </el-form>
      </section>
      <section v-else>
        <h2>发布活动</h2>
        <el-form label-position="top">
          <el-form-item label="商铺编号"><el-input v-model="fresh.shopId" /></el-form-item>
          <el-form-item label="活动名称"><el-input v-model="fresh.title" maxlength="255" /></el-form-item>
          <el-form-item label="副标题"><el-input v-model="fresh.subTitle" maxlength="255" /></el-form-item>
          <el-form-item label="使用规则"><el-input v-model="fresh.rules" type="textarea" maxlength="1024" /></el-form-item>
          <el-form-item label="购买金额（元）"><el-input-number v-model="fresh.pay" :min="0.01" :precision="2" /></el-form-item>
          <el-form-item label="抵扣金额（元）"><el-input-number v-model="fresh.actual" :min="0.01" :precision="2" /></el-form-item>
          <el-form-item label="库存"><el-input-number v-model="fresh.stock" :min="0" :max="1000000" /></el-form-item>
          <el-form-item label="开售时间"><el-date-picker v-model="fresh.beginTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" /></el-form-item>
          <el-form-item label="结束时间"><el-date-picker v-model="fresh.endTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" /></el-form-item>
          <el-button type="primary" :loading="saving" @click="publish">发布活动</el-button>
        </el-form>
      </section>
    </template>
  </main>
</template>
<style scoped>
.sale-admin { max-width: 760px; margin: auto; padding: 20px 18px 100px; } header { display: flex; align-items: center; gap: 20px; } h1 { font-size: 24px; } h2 { font-size: 20px; } section { padding-top: 25px; } section p { color: #777; font-size: 14px; }
</style>
