<template>
  <div class="screen-page">
  <ScreenScaler>
    <div class="canvas" :class="{ 'is-degraded': degraded }">
      <!-- ===== 顶栏 ===== -->
      <header class="topbar">
        <div class="brand">
          <div class="brand-mark">AI</div>
          <div>
            <h1>实训评价 · 数据大屏</h1>
            <p class="brand-sub">MySQL 明细 + Redis 实时窗口 · 5 秒推送</p>
          </div>
        </div>

        <div class="top-center">
          <div v-if="isAdmin" class="role-tabs">
            <button
              v-for="tab in roleTabs"
              :key="tab.value"
              class="role-tab"
              :class="{ active: activeRole === tab.value }"
              @click="switchRole(tab.value)"
            >
              {{ tab.label }}
            </button>
          </div>
          <div v-else class="scope-pill">{{ snapshot?.scopeLabel || '数据加载中' }}</div>
        </div>

        <div class="top-right">
          <button class="back-btn" @click="toggleFullscreen">{{ isFullscreen ? '退出全屏' : '全屏展示' }}</button>
          <button v-if="isAdmin" class="seed-btn" :disabled="seeding" @click="seedDemo">
            {{ seeding ? '写入中…' : '造演示数据' }}
          </button>
          <div class="conn" :class="status">
            <span class="dot"></span>
            <span>{{ statusText }}</span>
          </div>
          <div class="clock">
            <div class="clock-time">{{ clock }}</div>
            <div class="clock-sub">最后更新 {{ lastUpdateText }}</div>
          </div>
        </div>
      </header>

      <!-- ===== 断流提示：绝不静默定格 ===== -->
      <transition name="fade">
        <div v-if="degraded" class="stale-banner">
          <span class="stale-dot"></span>
          <strong>{{ status === 'offline' ? '实时连接已断开' : '实时数据已停滞' }}</strong>
          <span>最后成功更新：{{ lastUpdateText }}，正在自动重连…</span>
          <button class="retry" @click="forceReconnect">立即重连</button>
        </div>
      </transition>

      <!-- ===== KPI ===== -->
      <section class="kpi-row">
        <div v-for="k in kpis" :key="k.label" class="kpi" :class="{ warn: k.warn }">
          <div class="kpi-label">{{ k.label }}</div>
          <div class="kpi-value">
            <span class="num">{{ k.value }}</span>
            <span class="unit">{{ k.unit }}</span>
          </div>
        </div>
      </section>

      <!-- ===== 主体三栏 ===== -->
      <main class="grid">
        <div class="col">
          <section class="panel" style="height:340px">
            <div class="panel-head">
              <h2>成绩分布</h2>
              <span class="panel-tip">按最终分（无最终分取 AI 分）</span>
            </div>
            <div ref="bucketRef" class="chart" style="height:270px"></div>
          </section>

          <section class="panel" style="height:360px">
            <div class="panel-head">
              <h2>搜索热词</h2>
              <span class="panel-tip">近 30 分钟</span>
            </div>
            <div ref="kwRef" class="chart" style="height:290px"></div>
          </section>
        </div>

        <div class="col">
          <section class="panel" style="height:400px">
            <div class="panel-head">
              <h2>近 30 分钟趋势</h2>
              <span class="panel-tip">提交数 / 活跃人数</span>
            </div>
            <div ref="trendRef" class="chart" style="height:330px"></div>
          </section>

          <section class="panel" style="height:300px">
            <div class="panel-head">
              <h2>实训热度</h2>
              <span class="panel-tip">近 30 分钟访问与提交</span>
            </div>
            <div ref="hotRef" class="chart" style="height:230px"></div>
          </section>
        </div>

        <div class="col">
          <section class="panel" style="height:420px">
            <div class="panel-head">
              <h2>实时推荐</h2>
              <span class="panel-tip">规则打分 · 可解释</span>
            </div>
            <div class="rec-list">
              <div v-if="!recommend.length" class="empty">暂无推荐，产生真实行为后自动生成</div>
              <div v-for="(r, i) in recommend" :key="i" class="rec-item">
                <div class="rec-top">
                  <span class="rec-tag">{{ r.tag }}</span>
                  <span class="rec-title">{{ r.title }}</span>
                </div>
                <div class="rec-reason">{{ r.reason }}</div>
                <div class="rec-bar">
                  <i :style="{ width: Math.round((r.score || 0) * 100) + '%' }"></i>
                </div>
              </div>
            </div>
          </section>

          <section class="panel" style="height:280px">
            <div class="panel-head">
              <h2>{{ ranking.title || '排行榜' }}</h2>
              <span class="panel-tip">实时计算</span>
            </div>
            <div class="rank-list">
              <div v-if="!ranking.items || !ranking.items.length" class="empty">暂无排名数据</div>
              <div v-for="(it, i) in ranking.items" :key="i" class="rank-item">
                <span class="rank-no" :class="'no' + (i + 1)">{{ i + 1 }}</span>
                <span class="rank-name">{{ it.name }}</span>
                <div class="rank-track">
                  <i :style="{ width: rankWidth(it.value) }"></i>
                </div>
                <span class="rank-val">{{ it.value ?? '-' }}</span>
              </div>
            </div>
          </section>
        </div>
      </main>

      <footer class="footer">
        <span>数据源：sys_behavior_event（团队统一行为表）+ Redis 滑动窗口（实时特征）</span>
        <span v-if="alerts.length" class="footer-alert">{{ alerts.join(' · ') }}</span>
        <span>连接方式：WebSocket /ws/screen · 心跳 8s · 无数据 15s 判停滞</span>
      </footer>
    </div>
  </ScreenScaler>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import * as echarts from 'echarts'
import ScreenScaler from '@/components/screen/ScreenScaler.vue'
import { useEChart } from '@/composables/useEChart'
import { useScreenSocket } from '@/composables/useScreenSocket'
import { track } from '@/utils/tracker'
import request from '@/utils/request'
import { ElMessage } from 'element-plus'

const snapshot = ref(null)
const activeRole = ref('')
const clock = ref('')
const lastOkAt = ref(0)

// 大屏现在嵌在后台框架右侧区域里渲染，投屏时用这个按钮把整个窗口切成全屏，
// 退出全屏后仍然停在后台框架内（不再单独开窗口，路由状态也不会丢）
const isFullscreen = ref(false)

function toggleFullscreen() {
  if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {})
  } else {
    const el = document.documentElement
    if (el.requestFullscreen) el.requestFullscreen().catch(() => {})
  }
}

function onFullscreenChange() {
  isFullscreen.value = !!document.fullscreenElement
}

const roleTabs = [
  { value: 'ADMIN', label: '全校总览' },
  { value: 'TEACHER', label: '教师视角' },
  { value: 'STUDENT', label: '学生视角' }
]

const isAdmin = computed(() => snapshot.value?.viewerRole === 'ADMIN')
const recommend = computed(() => snapshot.value?.recommend || [])
const ranking = computed(() => snapshot.value?.ranking || {})
const alerts = computed(() => snapshot.value?.alerts || [])

const lastUpdateText = computed(() => {
  if (!lastOkAt.value) return '--:--:--'
  const d = new Date(lastOkAt.value)
  const p = n => String(n).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
})

const kpis = computed(() => {
  const d = snapshot.value
  if (!d) return []
  const k = d.kpi || {}
  if (d.role === 'ADMIN') {
    return [
      { label: '当前在线', value: k.online ?? 0, unit: '人' },
      { label: '每分钟事件', value: k.eventsPerMin ?? 0, unit: '条' },
      { label: '今日提交', value: k.todaySubmit ?? 0, unit: '份' },
      { label: '待批改', value: k.pendingReview ?? 0, unit: '份', warn: (k.pendingReview ?? 0) > 0 },
      { label: '学生总数', value: k.totalUsers ?? 0, unit: '人' },
      { label: '平均分', value: k.avgScore ?? '-', unit: '分' }
    ]
  }
  if (d.role === 'TEACHER') {
    return [
      { label: '当前在线', value: k.online ?? 0, unit: '人' },
      { label: '今日提交', value: k.todaySubmit ?? 0, unit: '份' },
      { label: '待批改', value: k.pendingReview ?? 0, unit: '份', warn: (k.pendingReview ?? 0) > 0 },
      { label: '我的实训', value: k.myTrainings ?? 0, unit: '个' },
      { label: '平均分', value: k.avgScore ?? '-', unit: '分' },
      { label: '每分钟事件', value: k.eventsPerMin ?? 0, unit: '条' }
    ]
  }
  return [
    { label: '今日提交', value: k.todaySubmit ?? 0, unit: '份' },
    { label: '我的提交', value: k.myResults ?? 0, unit: '份' },
    { label: '我的平均分', value: k.avgScore ?? '-', unit: '分' },
    { label: '当前在线', value: k.online ?? 0, unit: '人' },
    { label: '每分钟提交', value: k.submitPerMin ?? 0, unit: '条' },
    { label: '每分钟事件', value: k.eventsPerMin ?? 0, unit: '条' }
  ]
})

/* ================= 图表 ================= */

const trendRef = ref(null)
const bucketRef = ref(null)
const hotRef = ref(null)
const kwRef = ref(null)

const trendChart = useEChart(trendRef)
const bucketChart = useEChart(bucketRef)
const hotChart = useEChart(hotRef)
const kwChart = useEChart(kwRef)

const AXIS = '#7fa6cc'
const GRID = 'rgba(58,106,150,.35)'

function emptyGraphic(text) {
  return [{
    type: 'text',
    left: 'center',
    top: 'middle',
    style: { text, fill: '#4f7ba6', fontSize: 15 }
  }]
}

function renderTrend(d) {
  const t = d.trend || { labels: [], submit: [], active: [] }
  trendChart.setOption({
    grid: { left: 48, right: 24, top: 46, bottom: 34 },
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(8,24,44,.92)', borderColor: '#2b6a8f', textStyle: { color: '#d6ecff' } },
    legend: { right: 10, top: 8, textStyle: { color: AXIS }, itemWidth: 14, itemHeight: 8 },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: t.labels,
      axisLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, interval: 4, fontSize: 12 },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, fontSize: 12 }
    },
    series: [
      {
        name: '提交数',
        type: 'line',
        smooth: true,
        symbol: 'none',
        data: t.submit,
        lineStyle: { width: 2.4, color: '#38e1ff' },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(56,225,255,.42)' },
            { offset: 1, color: 'rgba(56,225,255,0)' }
          ])
        }
      },
      {
        name: '活跃人数',
        type: 'line',
        smooth: true,
        symbol: 'none',
        data: t.active,
        lineStyle: { width: 2.2, color: '#ffd166' }
      }
    ]
  })
}

function renderBuckets(d) {
  const b = d.scoreBuckets || { labels: [], values: [] }
  const hasData = (b.values || []).some(v => Number(v) > 0)
  bucketChart.setOption({
    grid: { left: 42, right: 18, top: 28, bottom: 30 },
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(8,24,44,.92)', borderColor: '#2b6a8f', textStyle: { color: '#d6ecff' } },
    xAxis: {
      type: 'category',
      data: b.labels,
      axisLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, fontSize: 12 },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, fontSize: 12 }
    },
    graphic: hasData ? [] : emptyGraphic('暂无成绩数据'),
    series: [{
      type: 'bar',
      barWidth: 30,
      data: b.values,
      itemStyle: {
        borderRadius: [4, 4, 0, 0],
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: '#5ce1ff' },
          { offset: 1, color: 'rgba(33,120,190,.35)' }
        ])
      }
    }]
  })
}

function renderHot(d) {
  const list = d.hotTrainings || []
  const names = list.map(x => x.name || '-').slice().reverse()
  const values = list.map(x => Number(x.value) || 0).slice().reverse()
  hotChart.setOption({
    grid: { left: 12, right: 42, top: 18, bottom: 18, containLabel: true },
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' }, backgroundColor: 'rgba(8,24,44,.92)', borderColor: '#2b6a8f', textStyle: { color: '#d6ecff' } },
    xAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: GRID } }, axisLabel: { color: AXIS, fontSize: 12 } },
    yAxis: {
      type: 'category',
      data: names,
      axisLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, fontSize: 12, width: 210, overflow: 'truncate' },
      axisTick: { show: false }
    },
    graphic: names.length ? [] : emptyGraphic('近 30 分钟暂无访问'),
    series: [{
      type: 'bar',
      data: values,
      barWidth: 14,
      itemStyle: {
        borderRadius: [0, 6, 6, 0],
        color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
          { offset: 0, color: 'rgba(56,225,255,.28)' },
          { offset: 1, color: '#38e1ff' }
        ])
      },
      label: { show: true, position: 'right', color: '#9fd8ff', fontSize: 12 }
    }]
  })
}

function renderKw(d) {
  const list = (d.hotKeywords || []).slice(0, 8)
  const names = list.map(x => x.kw).slice().reverse()
  const values = list.map(x => Number(x.count) || 0).slice().reverse()
  kwChart.setOption({
    grid: { left: 12, right: 40, top: 16, bottom: 16, containLabel: true },
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' }, backgroundColor: 'rgba(8,24,44,.92)', borderColor: '#2b6a8f', textStyle: { color: '#d6ecff' } },
    xAxis: { type: 'value', minInterval: 1, splitLine: { lineStyle: { color: GRID } }, axisLabel: { color: AXIS, fontSize: 12 } },
    yAxis: {
      type: 'category',
      data: names,
      axisLine: { lineStyle: { color: GRID } },
      axisLabel: { color: AXIS, fontSize: 13 },
      axisTick: { show: false }
    },
    graphic: names.length ? [] : emptyGraphic('暂无搜索记录'),
    series: [{
      type: 'bar',
      data: values,
      barWidth: 12,
      itemStyle: {
        borderRadius: [0, 6, 6, 0],
        color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
          { offset: 0, color: 'rgba(255,209,102,.25)' },
          { offset: 1, color: '#ffd166' }
        ])
      },
      label: { show: true, position: 'right', color: '#ffe3a3', fontSize: 12 }
    }]
  })
}

function applySnapshot(d) {
  if (!d) return
  snapshot.value = d
  lastOkAt.value = Date.now()
  activeRole.value = d.role
  renderTrend(d)
  renderBuckets(d)
  renderHot(d)
  renderKw(d)
}

function rankWidth(v) {
  const items = ranking.value.items || []
  const max = Math.max(1, ...items.map(x => Number(x.value) || 0))
  const pct = Math.round(((Number(v) || 0) / max) * 100)
  return Math.max(6, pct) + '%'
}

/* ================= 连接 ================= */

const { status, statusText, role: socketRole, connect: connectSocket, setRole, reconnectNow } = useScreenSocket({
  onSnapshot: applySnapshot
})

// 断流判定：只有拿到过帧才算在线，stale/offline 时整屏降级提示（核心要求：不允许静默定格）
const degraded = computed(() => status.value === 'stale' || status.value === 'offline')

async function loadOverview(roleParam) {
  try {
    const res = await request.get('/screen/overview', { params: roleParam ? { role: roleParam } : {} })
    if (res.code === 200 && res.data) applySnapshot(res.data)
  } catch (e) {
    // HTTP 失败不白屏：保留上一帧，由连接状态条提示
  }
}

function switchRole(r) {
  if (activeRole.value === r) return
  track('click', { page: '/screen', extra: 'switch-role:' + r })
  activeRole.value = r
  // 立刻用 HTTP 切一次给即时反馈；WS 重连后由推送接管
  loadOverview(r)
  setRole(r)
}

function forceReconnect() {
  const target = activeRole.value || ''
  // setRole 内部已经重连，别再多连一次
  if (target && socketRole.value !== target) setRole(target)
  else reconnectNow()
  loadOverview(target || undefined)
}

/* 演示用：往 behavior_event 里灌一批最近 30 分钟的假行为，让曲线和热词立刻有内容。
   只在管理员登录时显示；数据带 extra='demo' 标记，随时可按标记清掉，不碰业务表。 */
const seeding = ref(false)

async function seedDemo() {
  if (seeding.value) return
  seeding.value = true
  try {
    const res = await request.post('/screen/seed', null, { params: { count: 200 } })
    if (res.code === 200) {
      ElMessage.success('演示行为已写入，正在刷新大屏')
      // 缓存 3 秒，稍等一下再拉，避免拿到旧快照
      setTimeout(() => loadOverview(activeRole.value || undefined), 1200)
    } else {
      ElMessage.error(res.msg || '写入失败')
    }
  } catch (e) {
    // 错误提示已由 request 拦截器统一处理
  } finally {
    seeding.value = false
  }
}

let clockTimer = null

onMounted(() => {
  track('screen_view', { page: '/screen' })
  document.addEventListener('fullscreenchange', onFullscreenChange)
  isFullscreen.value = !!document.fullscreenElement
  const p = n => String(n).padStart(2, '0')
  const tick = () => {
    const d = new Date()
    clock.value = `${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
  }
  tick()
  clockTimer = setInterval(tick, 1000)

  // 先 HTTP 拿一帧保证不白屏，再建立长连接
  loadOverview(undefined)
  connectSocket()

  // HTTP 帧可能比图表 init 更早到（此时 chart 还是 null，setOption 会被忽略），这里补渲染一次
  if (snapshot.value) applySnapshot(snapshot.value)
})

onBeforeUnmount(() => {
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  if (clockTimer) clearInterval(clockTimer)
  clockTimer = null
})
</script>

<style scoped>
/* 嵌在后台框架右侧区域时铺满可用空间（el-main 已设 position:relative） */
.screen-page {
  position: absolute;
  inset: 0;
  overflow: hidden;
  background: #03060d;
}
.canvas {
  width: 1920px;
  height: 1080px;
  padding: 20px 26px 14px;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  color: #d9ecff;
  font-family: 'Microsoft YaHei', 'PingFang SC', system-ui, sans-serif;
  transition: filter .3s;
}

.canvas.is-degraded .chart,
.canvas.is-degraded .rec-list,
.canvas.is-degraded .rank-list {
  filter: grayscale(.65) opacity(.55);
}

/* 顶栏 */
.topbar {
  height: 76px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid rgba(56, 225, 255, .18);
  padding-bottom: 10px;
}

.brand { display: flex; align-items: center; gap: 14px; }

.brand-mark {
  width: 46px; height: 46px; border-radius: 10px;
  background: linear-gradient(135deg, #1f8fd0, #0b3f66);
  border: 1px solid rgba(56, 225, 255, .55);
  display: flex; align-items: center; justify-content: center;
  font-weight: 700; letter-spacing: 1px; color: #bff2ff;
  box-shadow: 0 0 18px rgba(56, 225, 255, .25);
}

.brand h1 { font-size: 24px; margin: 0; letter-spacing: 2px; }
.brand-sub { margin: 4px 0 0; font-size: 12px; color: #6f9cc4; }

.top-center { flex: 1; display: flex; justify-content: center; }

.role-tabs {
  display: flex; gap: 6px; padding: 4px;
  background: rgba(12, 38, 64, .75);
  border: 1px solid rgba(56, 225, 255, .18);
  border-radius: 999px;
}

.role-tab {
  border: 0; background: transparent; color: #7fa6cc;
  padding: 7px 18px; border-radius: 999px; cursor: pointer;
  font-size: 13px; transition: all .2s;
}
.role-tab:hover { color: #bfe9ff; }
.role-tab.active {
  background: linear-gradient(135deg, #1d7fb8, #0f4a73);
  color: #e8f8ff;
  box-shadow: 0 0 12px rgba(56, 225, 255, .25);
}

.scope-pill {
  font-size: 13px; color: #8fc0e6;
  padding: 7px 18px; border-radius: 999px;
  background: rgba(12, 38, 64, .7);
  border: 1px solid rgba(56, 225, 255, .16);
}

.top-right { display: flex; align-items: center; gap: 18px; }

.seed-btn {
  font-size: 13px; padding: 7px 14px; border-radius: 6px; cursor: pointer;
  color: #9fe0ff; background: rgba(56, 225, 255, .1);
  border: 1px solid rgba(56, 225, 255, .35);
  transition: background .15s;
}
.seed-btn:hover:not(:disabled) { background: rgba(56, 225, 255, .22); }
.seed-btn:disabled { opacity: .55; cursor: default; }

.back-btn {
  font-size: 13px; padding: 7px 14px; border-radius: 6px; cursor: pointer;
  color: #9fb8d0; background: rgba(255, 255, 255, .06);
  border: 1px solid rgba(255, 255, 255, .16);
  transition: background .15s;
}
.back-btn:hover { background: rgba(255, 255, 255, .14); color: #d8ecff; }

.conn {
  display: flex; align-items: center; gap: 7px;
  font-size: 13px; padding: 6px 12px; border-radius: 6px;
  background: rgba(12, 38, 64, .7);
  border: 1px solid rgba(255, 255, 255, .08);
}
.conn .dot { width: 8px; height: 8px; border-radius: 50%; background: #8a9bb0; }
.conn.online { color: #6ff2b0; border-color: rgba(111, 242, 176, .3); }
.conn.online .dot { background: #2ee08a; box-shadow: 0 0 8px #2ee08a; }
.conn.connecting { color: #9fc4e8; }
.conn.connecting .dot { background: #6f9cc4; }
.conn.stale { color: #ffd166; border-color: rgba(255, 209, 102, .35); }
.conn.stale .dot { background: #ffd166; box-shadow: 0 0 8px #ffd166; }
.conn.offline { color: #ff7a7a; border-color: rgba(255, 122, 122, .35); }
.conn.offline .dot { background: #ff5c5c; box-shadow: 0 0 8px #ff5c5c; }

.clock { text-align: right; }
.clock-time { font-size: 22px; font-variant-numeric: tabular-nums; letter-spacing: 1px; }
.clock-sub { font-size: 11px; color: #6f9cc4; margin-top: 2px; }

/* 断流横幅 */
.stale-banner {
  margin-top: 10px;
  height: 40px;
  display: flex; align-items: center; gap: 10px;
  padding: 0 16px;
  border-radius: 8px;
  background: rgba(120, 60, 20, .35);
  border: 1px solid rgba(255, 176, 74, .45);
  color: #ffd7a3;
  font-size: 13px;
}
.stale-banner strong { color: #ffb04a; }
.stale-dot {
  width: 9px; height: 9px; border-radius: 50%;
  background: #ffb04a; box-shadow: 0 0 10px #ffb04a;
  animation: blink 1.2s infinite;
}
@keyframes blink { 0%, 100% { opacity: 1; } 50% { opacity: .25; } }
.retry {
  margin-left: auto;
  background: rgba(255, 176, 74, .15);
  border: 1px solid rgba(255, 176, 74, .5);
  color: #ffd7a3; padding: 4px 12px; border-radius: 5px; cursor: pointer;
  font-size: 12px;
}
.retry:hover { background: rgba(255, 176, 74, .28); }

.fade-enter-active, .fade-leave-active { transition: opacity .25s; }
.fade-enter-from, .fade-leave-to { opacity: 0; }

/* KPI */
.kpi-row {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 14px;
  margin-top: 14px;
  height: 96px;
}

.kpi {
  border-radius: 10px;
  padding: 12px 16px;
  background: linear-gradient(180deg, rgba(18, 54, 88, .88), rgba(8, 24, 42, .88));
  border: 1px solid rgba(56, 225, 255, .14);
  position: relative;
  overflow: hidden;
}
.kpi::after {
  content: '';
  position: absolute; left: 0; top: 0; width: 3px; height: 100%;
  background: linear-gradient(180deg, #38e1ff, transparent);
  opacity: .7;
}
.kpi.warn::after { background: linear-gradient(180deg, #ffb04a, transparent); }
.kpi.warn .kpi-value { color: #ffc978; }

.kpi-label { font-size: 13px; color: #7fa6cc; }
.kpi-value { margin-top: 8px; display: flex; align-items: baseline; gap: 4px; }
.kpi-value .num { font-size: 30px; font-weight: 700; color: #e9f8ff; font-variant-numeric: tabular-nums; }
.kpi-value .unit { font-size: 12px; color: #6f9cc4; }

/* 主体 */
.grid {
  margin-top: 14px;
  display: grid;
  grid-template-columns: 470px 1fr 520px;
  gap: 16px;
  flex: 1;
  min-height: 0;
}

.col { display: flex; flex-direction: column; gap: 16px; min-height: 0; }

.panel {
  border-radius: 10px;
  padding: 12px 14px;
  background: linear-gradient(180deg, rgba(14, 42, 70, .72), rgba(6, 18, 32, .72));
  border: 1px solid rgba(56, 225, 255, .14);
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.panel-head {
  display: flex; align-items: baseline; justify-content: space-between;
  margin-bottom: 4px;
}
.panel-head h2 {
  font-size: 16px; margin: 0; letter-spacing: 1px; color: #cfeaff;
  padding-left: 10px; position: relative;
}
.panel-head h2::before {
  content: ''; position: absolute; left: 0; top: 3px;
  width: 3px; height: 14px; border-radius: 2px;
  background: #38e1ff; box-shadow: 0 0 8px #38e1ff;
}
.panel-tip { font-size: 11px; color: #5f8ab0; }

.chart { width: 100%; }

/* 推荐 */
.rec-list {
  flex: 1;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  gap: 9px;
  margin-top: 6px;
}

.rec-item {
  padding: 9px 11px;
  border-radius: 8px;
  background: rgba(20, 56, 90, .42);
  border: 1px solid rgba(56, 225, 255, .08);
}

.rec-top { display: flex; align-items: center; gap: 8px; }
.rec-tag {
  flex: none;
  font-size: 10px; padding: 2px 6px; border-radius: 4px;
  background: rgba(56, 225, 255, .12);
  border: 1px solid rgba(56, 225, 255, .3);
  color: #7fe6ff;
}
.rec-title {
  font-size: 13.5px; color: #e2f4ff;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.rec-reason {
  margin-top: 4px; font-size: 11.5px; color: #7fa6cc;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.rec-bar {
  margin-top: 6px; height: 3px; border-radius: 2px;
  background: rgba(255, 255, 255, .07);
  overflow: hidden;
}
.rec-bar i {
  display: block; height: 100%;
  background: linear-gradient(90deg, #1d7fb8, #38e1ff);
  border-radius: 2px;
}

/* 排行 */
.rank-list {
  flex: 1; margin-top: 8px;
  display: flex; flex-direction: column; gap: 10px;
  overflow: hidden;
}
.rank-item { display: flex; align-items: center; gap: 9px; font-size: 13px; }
.rank-no {
  width: 20px; height: 20px; border-radius: 5px; flex: none;
  display: flex; align-items: center; justify-content: center;
  font-size: 11px; background: rgba(255, 255, 255, .08); color: #9fc4e8;
}
.rank-no.no1 { background: linear-gradient(135deg, #ffd166, #b8860b); color: #2a1a00; }
.rank-no.no2 { background: linear-gradient(135deg, #cfd8e3, #7b8a9c); color: #1a2230; }
.rank-no.no3 { background: linear-gradient(135deg, #e08a4a, #8a4b1e); color: #2a1200; }
.rank-name {
  width: 150px; flex: none;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  color: #cfe6fa;
}
.rank-track {
  flex: 1; height: 6px; border-radius: 3px;
  background: rgba(255, 255, 255, .07); overflow: hidden;
}
.rank-track i {
  display: block; height: 100%;
  background: linear-gradient(90deg, rgba(56, 225, 255, .35), #38e1ff);
  border-radius: 3px;
}
.rank-val { width: 46px; text-align: right; color: #9fd8ff; font-variant-numeric: tabular-nums; }

.empty {
  flex: 1;
  display: flex; align-items: center; justify-content: center;
  color: #4f7ba6; font-size: 13px;
}

/* 页脚 */
.footer {
  height: 26px;
  margin-top: 10px;
  display: flex; align-items: center; justify-content: space-between;
  font-size: 11px; color: #4f7ba6;
}
.footer-alert { color: #b88b3f; }
</style>
