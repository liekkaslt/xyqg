import request from '@/utils/request'

export const recoveryPermissions = signal => request.get('/recovery/permissions', { signal })
export const recoveryOverview = signal => request.get('/recovery/overview', { signal })
export const recoveryFailures = (params, signal) => request.get('/recovery/failures', { params, signal })
export const recoveryTasks = (params, signal) => request.get('/recovery/replays', { params, signal })
export const previewRecovery = (failureIds, signal) => request.post('/recovery/preview', { failureIds }, { signal })
export const createRecovery = (failureIds, signal) => request.post('/recovery/replays', { failureIds }, { signal })
export const pauseRecovery = (id, paused, signal) => request.post(`/recovery/replays/${id}/pause`, { paused }, { signal })
