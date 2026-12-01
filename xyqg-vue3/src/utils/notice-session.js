const idValue = value => { try { const n = BigInt(value || '0'); return n >= 0n ? n : 0n } catch { return 0n } }

// One authenticated session; reconnect, focus and periodic refresh all share the same bounded pull.
export function createNoticeSession({ getToken, summary, newer, connect, onState, onToast,
  interval = setInterval, clear = clearInterval, later = setTimeout, cancelLater = clearTimeout }) {
  const token = getToken()
  let stopped = false, initialized = false, loading = false, again = false, latest = '0', continuation
  const current = () => !stopped && getToken() === token
  const refresh = async () => {
    if (!current()) return
    if (loading) { again = true; return }
    loading = true
    try {
      const state = await summary()
      if (!current() || !state?.success) return
      const count = Number(state.data?.unread)
      onState(Number.isFinite(count) ? Math.max(0, count) : 0)
      if (!initialized) { latest = String(state.data?.latestSequence || '0'); initialized = true; return }
      let shown = 0
      for (let page = 0; page < 3 && current(); page++) {
        const res = await newer({ after: latest, limit: 20 })
        if (!current() || !res?.success || !Array.isArray(res.data?.items)) return
        let advanced = false
        for (const notice of res.data.items) if (idValue(notice.sequence) > idValue(latest)) {
          latest = String(notice.sequence); advanced = true
          if (!notice.read && shown++ < 3) onToast(notice)
        }
        if (!res.data.hasMore || !advanced) break
        if (page === 2) again = true
      }
    } catch { /* A failed hint never discards a persisted notice or resets its cursor. */ }
    finally {
      loading = false
      if (again && current()) { again = false; continuation = later(() => { continuation = undefined; void refresh() }, 250) }
    }
  }
  const disconnect = connect({ token, onReady: () => void refresh(), onHint: () => void refresh() })
  const timer = interval(() => void refresh(), 60000)
  void refresh()
  return { refresh, stop() { stopped = true; disconnect(); clear(timer); if (continuation !== undefined) cancelLater(continuation) } }
}
