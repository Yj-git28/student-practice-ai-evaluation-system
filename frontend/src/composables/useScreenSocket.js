import { computed, onBeforeUnmount, ref } from 'vue'
import { getToken } from '@/utils/token'

/**
 * 大屏实时连接（解决"假连接"和"断流静默定格"）。
 *
 * 什么算"真连接"：WebSocket OPEN + 最近一帧 snapshot 在 10 秒内到达。
 * 只判断 OPEN 是不够的——网络抖动时 TCP 可能还挂着，但服务端已经不推数据了，
 * 这时候如果界面还显示"实时中"，就是自欺欺人（假连接）。
 *
 * 四态：
 *   connecting 正在建立          灰色
 *   online     正常收数据        绿色
 *   stale      连着但数据停滞    黄色（HTTP 还在，WS 可能断流）
 *   offline    连接已断，重连中  红色
 *
 * 心跳：每 8 秒发 ping，5 秒收不到 pong 立即判 stale；
 * 看门狗：每 2 秒检查"距上一帧多久"，超过 15 秒判 stale。
 */
export function useScreenSocket({ onSnapshot, onStatusChange } = {}) {
  const status = ref('connecting')
  const lastAt = ref(0)
  const role = ref('')

  let ws = null
  let retry = 0
  let reconnectTimer = null
  let pingTimer = null
  let pongTimer = null
  let watchdogTimer = null
  let disposed = false

  const statusText = computed(() => ({
    connecting: '正在连接',
    online: '实时中',
    stale: '数据停滞',
    offline: '连接断开'
  }[status.value] || '未知'))

  const isDegraded = computed(() => status.value === 'stale' || status.value === 'offline')

  function setStatus(next) {
    if (status.value === next) return
    status.value = next
    if (onStatusChange) onStatusChange(next)
  }

  function buildUrl() {
    const proto = location.protocol === 'https:' ? 'wss' : 'ws'
    const token = getToken()
    const qs = new URLSearchParams({ token })
    if (role.value) qs.set('role', role.value)
    return `${proto}://${location.host}/ws/screen?${qs.toString()}`
  }

  function clearTimers() {
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null }
    if (pingTimer) { clearInterval(pingTimer); pingTimer = null }
    if (pongTimer) { clearTimeout(pongTimer); pongTimer = null }
    if (watchdogTimer) { clearInterval(watchdogTimer); watchdogTimer = null }
  }

  function closeSocket() {
    if (!ws) return
    const old = ws
    ws = null
    old.onopen = null
    old.onmessage = null
    old.onerror = null
    old.onclose = null
    try { old.close() } catch (e) { /* 已经关了 */ }
  }

  function scheduleReconnect() {
    if (disposed) return
    if (reconnectTimer) return
    const delay = Math.min(1000 * Math.pow(2, retry), 15000)
    retry += 1
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null
      connect()
    }, delay)
  }

  function startHeartbeat() {
    if (pingTimer) clearInterval(pingTimer)
    pingTimer = setInterval(() => {
      if (!ws || ws.readyState !== WebSocket.OPEN) return
      try { ws.send(JSON.stringify({ type: 'ping' })) } catch (e) { /* 交给 onclose */ }
      if (pongTimer) clearTimeout(pongTimer)
      pongTimer = setTimeout(() => {
        // 发出去了但没回音：不装正常，直接降级
        if (status.value === 'online') setStatus('stale')
      }, 5000)
    }, 8000)

    if (watchdogTimer) clearInterval(watchdogTimer)
    watchdogTimer = setInterval(() => {
      const silentMs = Date.now() - lastAt.value
      if (ws && ws.readyState === WebSocket.OPEN) {
        if (lastAt.value && silentMs > 15000) setStatus('stale')
      } else if (status.value !== 'offline') {
        setStatus('offline')
      }
    }, 2000)
  }

  function connect() {
    if (disposed) return
    closeSocket()
    clearTimers()
    setStatus('connecting')

    let socket
    try {
      socket = new WebSocket(buildUrl())
    } catch (e) {
      setStatus('offline')
      scheduleReconnect()
      return
    }
    ws = socket

    socket.onopen = () => {
      retry = 0
      startHeartbeat()
      // 这里不置 online：等第一帧 snapshot 到达才算数
    }

    socket.onmessage = ev => {
      let frame
      try { frame = JSON.parse(ev.data) } catch (e) { return }

      if (frame.type === 'pong') {
        if (pongTimer) { clearTimeout(pongTimer); pongTimer = null }
        if (lastAt.value) setStatus('online')
        return
      }

      if (frame.type === 'snapshot' && frame.data) {
        lastAt.value = Date.now()
        setStatus('online')
        if (onSnapshot) onSnapshot(frame.data)
      }
    }

    socket.onerror = () => {
      // onerror 之后通常紧跟 onclose，这里只标记，重连统一由 onclose 负责
      if (status.value === 'online') setStatus('stale')
    }

    socket.onclose = () => {
      if (disposed) return
      clearTimers()
      setStatus('offline')
      scheduleReconnect()
    }
  }

  /** 管理员切视角时调用：换角色必须重连，让服务端按新角色算数据 */
  function setRole(next) {
    if (role.value === next) return
    role.value = next || ''
    retry = 0
    connect()
  }

  function reconnectNow() {
    retry = 0
    connect()
  }

  function onVisible() {
    if (document.visibilityState !== 'visible') return
    // 切回标签页时如果已经断了，别等退避，立刻重连
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      retry = 0
      connect()
    }
  }

  document.addEventListener('visibilitychange', onVisible)

  onBeforeUnmount(() => {
    disposed = true
    document.removeEventListener('visibilitychange', onVisible)
    clearTimers()
    closeSocket()
  })

  return { status, statusText, isDegraded, lastAt, role, connect, setRole, reconnectNow }
}
