// Incremental SSE parser. IDs and hints contain no login token or private message content.
export function createSseParser(onEvent) {
  let buffer = '', event = 'message', data = [], dataLength = 0
  return chunk => {
    buffer += chunk
    if (buffer.length > 65536) throw new Error('提示数据过大')
    let end
    while ((end = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, end).replace(/\r$/, ''); buffer = buffer.slice(end + 1)
      if (!line) {
        if (data.length) onEvent({ event, data: data.join('\n') })
        event = 'message'; data = []; dataLength = 0
      } else if (!line.startsWith(':')) {
        const colon = line.indexOf(':'); const key = colon < 0 ? line : line.slice(0, colon)
        const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '')
        if (key === 'event') event = value
        if (key === 'data') { data.push(value); dataLength += value.length + 1 }
        if (dataLength > 65536) throw new Error('提示数据过大')
      }
    }
  }
}
export function connectNoticeStream({ token, onReady, onHint, onUnauthorized = () => {}, fetcher = fetch }) {
  const controller = new AbortController()
  const wait = ms => new Promise(resolve => {
    const finish = () => { clearTimeout(timer); controller.signal.removeEventListener('abort', finish); resolve() }
    const timer = setTimeout(finish, ms); controller.signal.addEventListener('abort', finish, { once: true })
  })
  void (async () => {
    let delay = 1000
    while (!controller.signal.aborted) {
      let reader
      try {
        const res = await fetcher('/api/notices/stream', {
          headers: { Authorization: token, Accept: 'text/event-stream' }, signal: controller.signal
        })
        if (res.status === 401 || res.status === 403) { onUnauthorized(); return }
        if (!res.ok || !res.headers.get('content-type')?.includes('text/event-stream') || !res.body) throw new Error('在线提示暂不可用')
        const decoder = new TextDecoder()
        const parse = createSseParser(message => {
          if (controller.signal.aborted) return
          if (message.event === 'ready') { delay = 1000; onReady() }
          else if (message.event === 'notice-changed') onHint()
        })
        reader = res.body.getReader()
        while (!controller.signal.aborted) {
          const part = await reader.read(); if (part.done) break
          parse(decoder.decode(part.value, { stream: true }))
        }
      } catch { /* Inbox refresh remains available while reconnecting. */ }
      finally { if (reader) await reader.cancel().catch(() => {}) }
      if (!controller.signal.aborted) { await wait(delay + Math.floor(Math.random() * 300)); delay = Math.min(30000, delay * 2) }
    }
  })()
  return () => controller.abort()
}
