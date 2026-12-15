/**
 * 埋点 SDK（用户行为采集的采集端）。
 *
 * 设计要点：
 *   1) 攒批：不是点一下发一个请求，攒够 20 条或 5 秒发一次，减少请求数、降低后端压力；
 *   2) 不阻塞：全部 fire-and-forget，失败静默，绝不让埋点影响页面；
 *   3) 不丢最后几条：pagehide / 切后台时立刻 flush，并用 fetch keepalive 保证请求能发出去；
 *   4) 有身份：带 Authorization 头，后端据此记录 user_id / role_code，不用前端传（防伪造）。
 *
 * 事件命名与后端 BehaviorEventDTO 对齐：
 *   page_view / page_stay / screen_view / search / submit / review / view_training / click
 */

const FLUSH_INTERVAL = 5000
const MAX_BATCH = 20
const ENDPOINT = '/api/behavior/report'

let queue = []
let timer = null
let clientId = ''

function ensureClientId() {
  if (clientId) return clientId
  try {
    clientId = localStorage.getItem('track_cid') || ''
    if (!clientId) {
      clientId = 'c_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 8)
      localStorage.setItem('track_cid', clientId)
    }
  } catch (e) {
    clientId = 'c_anon'
  }
  return clientId
}

export function track(eventType, payload = {}) {
  if (!eventType) return
  // 未登录不采集：后端 /api/** 需要鉴权，发了也是 401
  if (!localStorage.getItem('token')) return

  queue.push({
    eventType,
    page: payload.page,
    targetType: payload.targetType,
    targetId: payload.targetId,
    keyword: payload.keyword,
    durationMs: payload.durationMs,
    extra: payload.extra,
    ts: Date.now()
  })

  if (queue.length >= MAX_BATCH) {
    flush()
  } else if (!timer) {
    timer = setTimeout(() => flush(), FLUSH_INTERVAL)
  }
}

export function flush() {
  if (timer) {
    clearTimeout(timer)
    timer = null
  }
  if (!queue.length) return

  const events = queue
  queue = []
  const token = localStorage.getItem('token')
  if (!token) return

  try {
    fetch(ENDPOINT, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`
      },
      body: JSON.stringify({ events, clientId: ensureClientId() }),
      // keepalive：页面关闭/跳转时请求仍能发完（sendBeacon 不能带 Authorization，所以不用它）
      keepalive: true
    }).catch(() => {})
  } catch (e) {
    // 网络异常就丢弃这一批：埋点永远不能影响用户
  }
}

/**
 * 接入路由：每次进入新页面记一条 page_view，离开时补一条 page_stay（带停留时长）。
 * 这样既能统计"看了哪些页"，也能统计"看了多久"。
 */
export function initTracker(router) {
  let currentPath = ''
  let enteredAt = Date.now()

  router.afterEach(to => {
    if (currentPath) {
      track('page_stay', { page: currentPath, durationMs: Date.now() - enteredAt })
    }
    currentPath = to.path
    enteredAt = Date.now()
    track('page_view', { page: to.path })
  })

  window.addEventListener('pagehide', () => flush())
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') flush()
  })
}
