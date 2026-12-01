import request from '@/utils/request'
export const getCoreMode = () => request.get('/voucher/core-mode')
export const getVoucherList = (shopId) => request.get('/voucher/list/' + shopId)
export const getActivityDetail = (id) =>
  request.get('/voucher/' + id + '/detail')
export const getActivityStock = (id) => request.get('/voucher/' + id + '/stock')
export const issueSeckillAccessToken = (id) =>
  request.get('/voucher-order/seckill/token/' + id)
export const submitCoreSeckill = (voucherId, accessToken) =>
  request.post('/voucher-order/core/submit', {
    voucherId: String(voucherId),
    accessToken
  })
export const getCoreResult = (voucherId, orderId) =>
  request.post('/voucher-order/core/result', {
    voucherId: String(voucherId),
    orderId: String(orderId)
  })
export const getCurrentCoreOrder = (voucherId) =>
  request.get('/voucher-order/core/current/' + voucherId)
export const cancelCoreOrder = (voucherId, orderId) =>
  request.post('/voucher-order/core/cancel', {
    voucherId: String(voucherId),
    orderId: String(orderId)
  })
export const joinWaitlist = (voucherId) =>
  request.post('/voucher-order/core/waitlist/join', { voucherId: String(voucherId) })
export const getCurrentWaitlist = (voucherId) =>
  request.get('/voucher-order/core/waitlist/current/' + voucherId)
export const cancelWaitlist = (voucherId, registrationId) =>
  request.post('/voucher-order/core/waitlist/cancel', {
    voucherId: String(voucherId), registrationId: String(registrationId)
  })
