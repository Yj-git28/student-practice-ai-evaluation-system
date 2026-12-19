<template>
  <el-card class="chat-card">
    <div class="chat-wrap">
      <!-- 群列表 -->
      <div class="room-list">
        <div class="room-title">实训群聊</div>
        <el-scrollbar>
          <div
            v-for="r in rooms" :key="r.trainingId"
            class="room-item" :class="{ active: currentRoom?.trainingId === r.trainingId }"
            @click="selectRoom(r)"
          >
            <div class="room-name">{{ r.trainingName }}</div>
            <div class="room-meta">指导：{{ r.teacherName || '公共实训' }}</div>
          </div>
          <el-empty v-if="!rooms.length" description="暂无可参与的实训群" :image-size="60"/>
        </el-scrollbar>
      </div>

      <!-- 消息区 -->
      <div class="chat-main">
        <template v-if="currentRoom">
          <div class="chat-header">
            <span>{{ currentRoom.trainingName }}</span>
            <div class="header-tags">
              <el-tag size="small" type="success">在线 {{ onlineCount }}</el-tag>
              <el-tag size="small" :type="connected ? 'success' : 'info'">
                {{ connected ? '已连接' : '未连接' }}
              </el-tag>
            </div>
          </div>

          <el-scrollbar ref="msgScroll" class="msg-list">
            <div v-for="m in messages" :key="m.clientId || m.messageId" class="msg-row"
                 :class="{ mine: m.senderId === userStore.userId }">
              <div class="msg-bubble" @click="m.status === 'fail' && resend(m)">
                <div class="msg-meta">
                  {{ m.senderName }} · {{ m.createTime }}
                  <span v-if="m.status === 'sending'" class="msg-state sending">发送中…</span>
                  <span v-else-if="m.status === 'fail'" class="msg-state fail">发送失败，点击重发</span>
                </div>
                <div class="msg-content">{{ m.content }}</div>
              </div>
            </div>
            <el-empty v-if="!messages.length" description="还没有消息，来发第一条吧" :image-size="60"/>
          </el-scrollbar>

          <div class="chat-input">
            <el-input
              v-model="input"
              type="textarea"
              :rows="2"
              resize="none"
              maxlength="2000"
              placeholder="输入消息，Enter 发送，Shift+Enter 换行"
              @keydown.enter.exact.prevent="send"
            />
            <el-button type="primary" class="send-btn" :disabled="!input.trim()" @click="send">发送</el-button>
          </div>
        </template>
        <el-empty v-else description="请选择左侧实训群" :image-size="80"/>
      </div>
    </div>
  </el-card>
</template>

<script setup>
import { nextTick, onMounted, onUnmounted, ref } from 'vue'
import request from '@/utils/request'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/useUserStore'

const userStore = useUserStore()

const rooms = ref([])
const currentRoom = ref(null)
const messages = ref([])
const input = ref('')
const connected = ref(false)// WS 当前是否已连接
const onlineCount = ref(0)// 当前群在线人数（来自 Redis 在线表）
const msgScroll = ref(null)

let ws = null// WebSocket 实例
let reconnectTimer = null// 断线重连定时器
let pendingRoomId = null// 握手完成前暂存待加入的群 id

// 待确认消息表：clientId -> { msg, timer, retries }；收到后端 ACK 后移除
const pending = new Map()
let localSeq = 0// 本地 clientId 自增序号
const ACK_TIMEOUT = 3000// 3s 没收到 ACK 判定发送失败，准备重发
const MAX_RETRY = 3// 同一条消息最多重发次数

// 心跳保活：定时发 ping，超时没收到 pong 判定死连接
const HEARTBEAT_INTERVAL = 25000// 每 25s 发一次心跳
const PONG_TIMEOUT = 30000// 30s 没收到 pong 视为连接已死
let heartbeatTimer = null
let pongCheckTimer = null
let lastPongAt = Date.now()

// 指数退避重连：1s -> 2s -> 4s -> 8s，封顶 30s
const BASE_DELAY = 1000
const MAX_DELAY = 30000
let retryAttempt = 0

// 增量拉取离线消息的游标：当前群最后一条消息的 ID
let lastMessageId = 0

// 生成客户端幂等 ID：账号 + 本地序号 + 时间戳，作为去重与 ACK 匹配的锚点
function genClientId() {
  localSeq += 1
  return `${userStore.userId}-${localSeq}-${Date.now()}`
}

async function loadRooms() {
  try {
    const res = await request.get('/chat/rooms')
    if (res.code === 200) {
      rooms.value = res.data || []
      if (rooms.value.length && !currentRoom.value) selectRoom(rooms.value[0])
    }
  } catch (e) {
    ElMessage.error('群列表加载失败')
  }
}

function selectRoom(room) {
  currentRoom.value = room
  messages.value = []
  lastMessageId = 0
  onlineCount.value = 0
  clearPending()
  connectWs()
  joinRoom(room.trainingId)
  loadHistory(room.trainingId, null, false)
  loadOnline(room.trainingId)
}

async function loadHistory(trainingId, lastId, append) {
  try {
    const params = { trainingId }
    if (lastId && lastId > 0) params.lastId = lastId
    const res = await request.get('/chat/messages', { params })
    if (res.code === 200) {
      const list = res.data || []
      if (append) {
        // 增量补拉：按 messageId / clientId 去重后追加，避免重复
        const exist = new Set(messages.value.map(m => String(m.messageId || m.clientId)))
        list.forEach(m => {
          if (!exist.has(String(m.messageId || m.clientId))) messages.value.push(m)
        })
      } else {
        messages.value = list
      }
      sortMessages()
      refreshLastId(list)
      scrollToBottom()
    }
  } catch (e) {
    ElMessage.error('历史消息加载失败')
  }
}

// 拉取群在线状态（在线人数 / 在线用户）
async function loadOnline(trainingId) {
  if (!trainingId) return
  try {
    const res = await request.get('/chat/online', { params: { trainingId } })
    if (res.code === 200 && res.data) onlineCount.value = res.data.onlineCount || 0
  } catch (e) {
    // 在线状态非关键链路，失败不打断聊天
  }
}

// 按服务端 seq 升序排列（seq 缺失时退回 messageId），保证消息顺序由服务端决定
function sortMessages() {
  messages.value.sort((a, b) => {
    const sa = Number(a.seq || a.messageId) || 0
    const sb = Number(b.seq || b.messageId) || 0
    return sa - sb
  })
}

// 清空待确认消息表与超时定时器
function clearPending() {
  pending.forEach(item => clearTimeout(item.timer))
  pending.clear()
}

// 记录当前群最新消息 ID，作为下次增量拉取离线消息的游标
function refreshLastId(list) {
  ;(list || []).forEach(m => {
    const id = Number(m.messageId)
    if (!Number.isNaN(id) && id > lastMessageId) lastMessageId = id
  })
}
/**
 * ① 建立（或复用）WebSocket 连接。
 * 已处于打开/连接中就不重复创建，避免重复连接。
 */
function connectWs() {
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
    return// https 页面用 wss，http 页面用 ws；token 拼在 query 上供后端握手验签
  }
  stopHeartbeat()
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const url = `${proto}://${location.host}/ws/chat?token=${userStore.token}`
  ws = new WebSocket(url)
  // 连接打开：标记已连接，重置退避次数，启动心跳，补发 join 并增量补拉离线消息
  ws.onopen = () => {
    connected.value = true
    retryAttempt = 0
    lastPongAt = Date.now()
    startHeartbeat()
    if (pendingRoomId != null) {
      ws.send(JSON.stringify({ type: 'join', trainingId: pendingRoomId, device: 'web' }))
      pendingRoomId = null
    }
    if (currentRoom.value) {
      loadHistory(currentRoom.value.trainingId, lastMessageId, true)
      loadOnline(currentRoom.value.trainingId)
    }
  }
  // 收到后端推送：解析帧；按类型分发给 ACK / 新消息 / 在线状态 / 错误
  ws.onmessage = (ev) => {
    let frame
    try { frame = JSON.parse(ev.data) } catch (e) { return }
    if (frame.type === 'pong') {
      // 心跳响应：更新最后存活时间
      lastPongAt = Date.now()
      return
    }
    if (frame.type === 'join-ack') {
      // 加入群成功：刷新在线人数
      loadOnline(frame.trainingId)
      return
    }
    if (frame.type === 'ack') {
      handleAck(frame)
      return
    }
    if (frame.type === 'message') {
      handleMessage(frame)
      return
    }
    if (frame.type === 'error') {
      ElMessage.error(frame.msg || '消息发送失败')
    }
  }
  // 连接关闭：停止心跳，按指数退避延迟重连并重新订阅
  ws.onclose = () => {
    connected.value = false
    stopHeartbeat()
    pendingRoomId = currentRoom.value?.trainingId
    const delay = backoffDelay()
    reconnectTimer = setTimeout(connectWs, delay)
  }
  // 出错也标记为断开
  ws.onerror = () => { connected.value = false }
}

/** 启动心跳：定时发 ping，单独定时器检测 pong 是否超时 */
function startHeartbeat() {
  stopHeartbeat()
  lastPongAt = Date.now()
  heartbeatTimer = setInterval(() => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'ping' }))
    }
  }, HEARTBEAT_INTERVAL)
  pongCheckTimer = setInterval(() => {
    if (ws && ws.readyState === WebSocket.OPEN && Date.now() - lastPongAt > PONG_TIMEOUT) {
      // 长时间没收到 pong：判定死连接，主动关闭以触发重连
      stopHeartbeat()
      ws.close()
    }
  }, PONG_TIMEOUT)
}

/** 停止心跳两个定时器 */
function stopHeartbeat() {
  if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null }
  if (pongCheckTimer) { clearInterval(pongCheckTimer); pongCheckTimer = null }
}

/** 指数退避：1s -> 2s -> 4s -> 8s，封顶 30s；返回本次延迟后再累加次数 */
function backoffDelay() {
  const delay = Math.min(BASE_DELAY * 2 ** retryAttempt, MAX_DELAY)
  retryAttempt++
  return delay
}
/** ② 连接就绪后发 join 帧，订阅指定群；未连上则先缓存，onopen 后补发。 */
function joinRoom(trainingId) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'join', trainingId, device: 'web' }))
  } else {
    pendingRoomId = trainingId
  }
}

/** 收到后端 ACK：本地待确认消息置为已发送，回填 messageId / seq，结束超时定时器 */
function handleAck(frame) {
  const item = pending.get(frame.clientId)
  if (!item) return
  clearTimeout(item.timer)
  pending.delete(frame.clientId)
  item.msg.messageId = frame.messageId
  item.msg.seq = frame.seq
  item.msg.status = 'ok'
  const idx = messages.value.findIndex(m => m.clientId === frame.clientId)
  const formal = { ...item.msg, messageId: frame.messageId, seq: frame.seq, status: 'ok' }
  if (idx >= 0) messages.value[idx] = formal
  sortMessages()
  refreshLastId([formal])
  scrollToBottom()
}

/** 收到群广播消息：先匹配本地待确认消息，否则按 messageId 去重后追加，再按 seq 排序 */
function handleMessage(frame) {
  if (Number(frame.trainingId) !== Number(currentRoom.value?.trainingId)) return
  const item = pending.get(frame.clientId)
  if (item) {
    clearTimeout(item.timer)
    pending.delete(frame.clientId)
    const idx = messages.value.findIndex(m => m.clientId === frame.clientId)
    const formal = { ...item.msg, ...frame, status: 'ok' }
    if (idx >= 0) messages.value[idx] = formal
    sortMessages()
    refreshLastId([frame])
    scrollToBottom()
    return
  }
  const duplicated = messages.value.some(m =>
    String(m.messageId) === String(frame.messageId) ||
    (frame.clientId && String(m.clientId) === String(frame.clientId))
  )
  if (!duplicated) {
    messages.value.push({ ...frame, status: 'ok' })
    sortMessages()
    refreshLastId([frame])
    scrollToBottom()
  }
}

/** 失败消息点击重发：沿用原 clientId，服务端据此幂等去重，不会产生重复消息 */
function resend(msg) {
  if (!msg || msg.status !== 'fail') return
  msg.status = 'sending'
  if (ws && ws.readyState === WebSocket.OPEN) {
    scheduleRetry(msg, 0)
  } else {
    // 连接还没好：先走 HTTP 兜底重发
    sendHttpFallback(msg)
  }
}
/**
 * ③ 发送消息：优先走 WebSocket；WS 未连上时降级调用 HTTP 接口兜底。
 */
async function send() {
  const content = input.value.trim()
  if (!content || !currentRoom.value) return
  const trainingId = currentRoom.value.trainingId
  const clientId = genClientId()

  // 先本地入列展示“发送中”，不等服务端回执；clientId 作为去重与 ACK 匹配锚点
  const localMsg = {
    messageId: 'local-' + Date.now(),
    clientId,
    trainingId,
    senderId: userStore.userId,
    senderName: userStore.realName || userStore.username,
    content,
    status: 'sending',
    seq: 0,
    createTime: new Date().toLocaleString('zh-CN')
  }
  messages.value.push(localMsg)
  scrollToBottom()
  input.value = ''

  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'message', trainingId, content, clientId, device: 'web' }))
    scheduleRetry(localMsg, 0)
  } else {
    // WebSocket 不可用时走 HTTP 兜底，沿用同一 clientId
    sendHttpFallback(localMsg)
  }
}

// 超时未收到 ACK 则重发，沿用原 clientId；达到重发上限标记失败
function scheduleRetry(msg, retries) {
  const timer = setTimeout(() => {
    const item = pending.get(msg.clientId)
    if (!item) return// 已收到 ACK，无需再处理
    if (retries + 1 >= MAX_RETRY) {
      pending.delete(msg.clientId)
      msg.status = 'fail'
      return
    }
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({
        type: 'message', trainingId: msg.trainingId,
        content: msg.content, clientId: msg.clientId, device: 'web'
      }))
      scheduleRetry(msg, retries + 1)
    } else {
      sendHttpFallback(msg)
    }
  }, ACK_TIMEOUT)
  pending.set(msg.clientId, { msg, timer, retries })
}

// HTTP 兜底发送：成功后按 clientId 对齐本地消息，失败标记重发
async function sendHttpFallback(msg) {
  try {
    const res = await request.post('/chat/messages', {
      trainingId: msg.trainingId, content: msg.content, clientId: msg.clientId
    })
    if (res.code === 200) {
      const data = res.data
      pending.delete(msg.clientId)
      const idx = messages.value.findIndex(m => m.clientId === msg.clientId)
      const formal = { ...msg, ...data, status: 'ok' }
      if (idx >= 0) messages.value[idx] = formal
      sortMessages()
      refreshLastId([formal])
      scrollToBottom()
    } else {
      msg.status = 'fail'
      ElMessage.error(res.msg || '发送失败')
    }
  } catch (e) {
    msg.status = 'fail'
    ElMessage.error('发送失败')
  }
}

function scrollToBottom() {
  nextTick(() => {
    const bar = msgScroll.value?.wrapRef
    if (bar) bar.scrollTop = bar.scrollHeight
  })
}

onMounted(loadRooms)
// ④ 离开页面：清重连定时器、关闭连接。
// 先把 onclose 置空再 close()，否则关闭动作会触发 onclose 又启动一次重连定时器。
onUnmounted(() => {
  clearTimeout(reconnectTimer)
  clearPending()
  stopHeartbeat()
  if (ws) {
    ws.onclose = null
    ws.close()
    ws = null
  }
})
</script>

<style scoped>
.chat-card {
  height: calc(100vh - 110px);
}

.chat-wrap {
  display: flex;
  gap: 16px;
  height: 100%;
}

.room-list {
  width: 260px;
  border-right: 1px solid #ebeef5;
  padding-right: 12px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.room-title {
  font-weight: 600;
  margin-bottom: 10px;
}

.room-item {
  padding: 10px 12px;
  border-radius: 6px;
  cursor: pointer;
  margin-bottom: 6px;
}

.room-item:hover {
  background: #f5f7fa;
}

.room-item.active {
  background: #ecf5ff;
}

.room-name {
  font-size: 14px;
  color: #303133;
}

.room-meta {
  font-size: 12px;
  color: #909399;
  margin-top: 4px;
}

.chat-main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.chat-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: 10px;
  border-bottom: 1px solid #ebeef5;
  margin-bottom: 10px;
}

.header-tags {
  display: flex;
  gap: 8px;
  align-items: center;
}

.msg-state {
  margin-left: 6px;
  font-size: 12px;
}

.msg-state.sending {
  color: #909399;
}

.msg-state.fail {
  color: #f56c6c;
  cursor: pointer;
}

.msg-list {
  flex: 1;
  overflow-y: auto;
  padding: 8px 4px;
}

.msg-row {
  display: flex;
  margin-bottom: 14px;
}

.msg-row.mine {
  justify-content: flex-end;
}

.msg-bubble {
  max-width: 60%;
  background: #f4f4f5;
  border-radius: 8px;
  padding: 8px 12px;
}

.msg-row.mine .msg-bubble {
  background: #ecf5ff;
}

.msg-meta {
  font-size: 12px;
  color: #909399;
  margin-bottom: 4px;
}

.msg-content {
  font-size: 14px;
  color: #303133;
  white-space: pre-wrap;
  word-break: break-word;
}

.chat-input {
  display: flex;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid #ebeef5;
}

.send-btn {
  align-self: flex-end;
}
</style>
