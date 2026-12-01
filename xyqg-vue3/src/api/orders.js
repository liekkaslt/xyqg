import request from '@/utils/request'

export const getMyOrders = (params, signal) =>
  request.get('/orders', { params, signal })
export const getMyOrder = (id) =>
  request.get(`/orders/${encodeURIComponent(id)}`)
