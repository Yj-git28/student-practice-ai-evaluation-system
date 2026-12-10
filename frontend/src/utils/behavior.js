import request from './request'

const queue = []
const MAX_BATCH = 10
const FLUSH_INTERVAL = 5000
const MAX_QUEUE = 100

function addEvent(event) {
  const now = new Date()
  queue.push({
    eventType: event.eventType || 'CLICK',
    eventName: event.eventName,
    targetId: event.targetId ?? null,
    targetType: event.targetType ?? null,
    pagePath: event.pagePath || window.location.pathname,
    referrerPath: event.referrerPath || document.referrer || '',
    requestUrl: event.requestUrl ?? null,
    requestMethod: event.requestMethod ?? null,
    responseStatus: event.responseStatus ?? null,
    costMs: event.costMs ?? null,
    success: event.success ?? null,
    payload: event.payload ? JSON.stringify(event.payload) : null,
    eventTime: now.toISOString()
  })

  if (queue.length > MAX_QUEUE) queue.splice(0, queue.length - MAX_QUEUE)
  if (queue.length >= MAX_BATCH) flush()
}

async function flush() {
  if (!queue.length) return
  const events = queue.splice(0, MAX_BATCH)
  try {
    await request.post('/stats/events', { events }, { skipBehaviorTrack: true })
  } catch (e) {
    queue.unshift(...events)
  }
}

export function trackEvent(eventName, payload = {}, extra = {}) {
  if (!eventName) return
  addEvent({ eventName, payload, ...extra })
}

export function trackPageView(to, from) {
  trackEvent(to.name || to.path, {
    path: to.path,
    title: to.meta?.title || to.name
  }, {
    eventType: 'PAGE_VIEW',
    eventName: to.name || to.path,
    pagePath: to.path,
    referrerPath: from?.path || ''
  })
}

export function trackApi(config, responseStatus, success, costMs) {
  if (!config || config.skipBehaviorTrack) return
  if (config.url?.includes('/stats/events')) return

  trackEvent(`api_${config.method || 'get'}_${config.url || ''}`, {
    url: config.url,
    method: config.method,
    status: responseStatus
  }, {
    eventType: 'API',
    requestUrl: config.url,
    requestMethod: (config.method || 'get').toUpperCase(),
    responseStatus,
    success,
    costMs
  })
}

setInterval(flush, FLUSH_INTERVAL)
window.addEventListener('beforeunload', flush)

export default {
  trackEvent,
  trackPageView,
  trackApi,
  flush
}
