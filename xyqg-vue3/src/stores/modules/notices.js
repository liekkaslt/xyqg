import { defineStore } from 'pinia'
import { ref } from 'vue'
import { useUserStore } from './user'
import { getNoticeSummary, getNotices } from '@/api/reminder'
import { connectNoticeStream } from '@/utils/notice-stream'
import { createNoticeSession } from '@/utils/notice-session'

export const useNoticeStore = defineStore('activity-notices', () => {
  const unread = ref(0)
  let session
  const stop = () => { session?.stop(); session = undefined; unread.value = 0 }
  const start = onToast => {
    stop(); const user = useUserStore(); if (!user.token) return
    session = createNoticeSession({ getToken: () => user.token, summary: getNoticeSummary, newer: getNotices,
      connect: connectNoticeStream, onState: count => { unread.value = count }, onToast })
  }
  const refresh = () => session?.refresh()
  return { unread, start, stop, refresh }
})
