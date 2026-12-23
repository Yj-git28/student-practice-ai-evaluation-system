import request from './request'
import { getToken } from './token'

const queue = []
const MAX_BATCH = 10
const FLUSH_INTERVAL = 5000
const MAX_QUEUE = 100

const hasToken = () => !!getToken()

function addEvent(event) {
  // 未登录不采集，避免埋点请求在登录页反复 401
  if (!hasToken()) return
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
  // 未登录直接丢弃待发送事件，否则定时器每 5 秒发一次无 token 请求触发 401 弹窗
  if (!hasToken()) {
    queue.length = 0
    return
  }
  const events = queue.splice(0, MAX_BATCH)
  try {
    await request.post('/stats/events', { events }, { skipBehaviorTrack: true, skipAuthHandler: true })
  } catch (e) {
    // 401 说明登录态已失效，丢弃队列，不再重试，防止“登录已过期”循环弹窗
    if (e?.response?.status === 401 || !hasToken()) {
      queue.length = 0
      return
    }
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
