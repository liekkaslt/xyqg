import { createRouter, createWebHistory } from 'vue-router'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    { path: '/operations', component: () => import('@/views/orders/RecoveryOperations.vue') },
    { path: '/notices', component: () => import('@/views/notices/MyNotices.vue') },
    { path: '/activity-admin', component: () => import('@/views/activity/SalePlanAdmin.vue') },
    { path: '/activity-admin/:id/sale-plan', component: () => import('@/views/activity/SalePlanAdmin.vue') },
    { path: '/reconciliation', component: () => import('@/views/orders/Reconciliation.vue') },
    { path: '/orders', component: () => import('@/views/orders/MyOrders.vue') },
    { path: '/orders/:id', component: () => import('@/views/orders/OrderDetail.vue') },
    {
      path: '/voucherDetail/:id',
      component: () => import('@/views/voucher/VoucherDetail.vue')
    },
    {
      path: '/',
      redirect: '/index'
    },
    {
      path: '/login',
      name: 'LoginPage',
      component: () => import('@/views/login/LoginPage.vue')
    },
    {
      path: '/register',
      name: 'RegisterPage',
      component: () => import('@/views/register/RegisterPage.vue')
    },
    {
      path: '/index',
      name: 'indexPage',
      component: () => import('@/views/index.vue')
    },
    {
      path: '/shopList',
      component: () => import('@/views/shop/ShopList.vue')
    },
    {
      path: '/blogDetail/:id?', // 动态参数 `:id`
      component: () => import('@/views/blog/BlogDetail.vue')
    },
    {
      path: '/blogEdit',
      component: () => import('@/views/blog/BlogEdit.vue')
    },
    {
      path: '/InfoHtml',
      component: () => import('@/views/info/InfoHtml.vue')
    },
    {
      path: '/InfoEdit',
      component: () => import('@/views/info/InfoEdit.vue')
    },
    {
      path: '/InfoOther/:id?',
      component: () => import('@/views/info/InfoOther.vue')
    },
    {
      path: '/shopDetail/:id?',
      component: () => import('@/views/shop/ShopDetail.vue')
    }
  ]
})

export default router
