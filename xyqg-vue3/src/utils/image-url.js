const DEFAULT_IMAGE = '/imgs/icons/default-icon.png'

// Database paths and uploaded images use public URLs in both dev and production.
export function imageUrl(value, fallback = DEFAULT_IMAGE) {
  if (typeof value !== 'string' || !value.trim()) return fallback
  const url = value.trim().replace(/^\/?src\/assets(?=\/imgs\/)/, '')
  if (/^https?:\/\//i.test(url)) return url
  if (url.startsWith('/imgs/') && !/[\\?#]/.test(url) && !url.split('/').includes('..')) return url
  return fallback
}
