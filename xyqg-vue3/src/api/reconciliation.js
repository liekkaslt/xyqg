import request from '@/utils/request'

export const getReconciliation = (params, signal) =>
  request.get('/reconciliation', { params, signal })
