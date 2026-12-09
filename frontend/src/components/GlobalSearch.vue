<template>
  <div class="gs-wrap" ref="wrapRef">
    <!-- 搜索框：回车搜索、输入联想、上下键选择 -->
    <el-input
      ref="inputRef"
      v-model="keyword"
      class="gs-input"
      placeholder="搜索"
      clearable
      @keydown.enter.prevent="onEnter"
      @keydown.down.prevent="moveActive(1)"
      @keydown.up.prevent="moveActive(-1)"
      @keydown.esc="closePanel"
      @focus="openPanel"
    >
      <template #prefix>
        <el-icon><Search/></el-icon>
      </template>
    </el-input>

    <!-- 联想下拉：数据来自 ES completion suggester（FST），不是数据库 like；空输入时展示热词榜 -->
    <transition name="gs-fade">
      <div
        v-if="panelVisible && (keyword.trim() ? (suggests.length || suggestLoading || suggestTip) : hotList.length)"
        class="gs-panel"
      >
        <!-- 热词榜：来自 ES search_log 索引的 terms 聚合，近 7 天被搜最多的词 -->
        <template v-if="!keyword.trim() && hotList.length">
          <div class="gs-hot-title">热门搜索</div>
          <div class="gs-hot">
            <span
              v-for="(h, i) in hotList"
              :key="'hot' + i"
              class="gs-hot-item"
              :class="{ top: i === 0 }"
              @mousedown.prevent="pickHot(h.kw)"
            >{{ h.kw }}<em>{{ h.count }}</em></span>
          </div>
        </template>

        <template v-else>
          <div v-if="suggestTip" class="gs-tip">{{ suggestTip }}</div>
          <div v-if="suggestLoading && !suggests.length" class="gs-tip">联想中…</div>
          <div
            v-for="(s, i) in suggests"
            :key="i"
            class="gs-item"
            :class="{ active: i === activeIndex }"
            @mouseenter="activeIndex = i"
            @mousedown.prevent="pickSuggest(s)"
          >
            <el-tag size="small" :type="tagType(s.type)" effect="plain">{{ typeName(s.type) }}</el-tag>
            <span class="gs-item-text" v-html="highlightText(s.text, keyword)"></span>
            <span class="gs-item-go">↵</span>
          </div>
        </template>

        <div class="gs-hint">支持拼音与首字母：shujuku / sjk 也能搜到中文标题</div>
      </div>
    </transition>

    <!-- 结果弹窗 -->
    <el-dialog v-model="dialogVisible" width="860px" top="6vh" :show-close="true" class="gs-dialog">
      <template #header>
        <div class="gs-dialog-title">
          <span>全局搜索</span>
          <span class="gs-kw">“{{ lastKw }}”</span>
          <span v-if="result.took" class="gs-meta">ES 耗时 {{ result.took }} ms · 命中 {{ result.total }} 条</span>
        </div>
      </template>

      <div v-if="result.degraded" class="gs-degraded">
        <el-alert type="warning" :closable="false" :title="result.msg || 'Elasticsearch 暂不可用'"/>
      </div>

      <template v-else>
        <!-- 分类页签：数字来自 ES terms 聚合 -->
        <div class="gs-tabs">
          <span class="gs-tab" :class="{ on: !type }" @click="switchType('')">全部 {{ result.total }}</span>
          <span
            v-for="(cnt, key) in result.facets || {}"
            :key="key"
            class="gs-tab"
            :class="{ on: type === key }"
            @click="switchType(key)"
          >{{ typeName(key) }} {{ cnt }}</span>
        </div>

        <div v-loading="loading" class="gs-list">
          <div v-if="!loading && !items.length" class="gs-empty">没有匹配的内容，换个关键词试试</div>
          <div v-for="(it, i) in items" :key="i" class="gs-row" @click="openDetail(it)">
            <div class="gs-row-head">
              <el-tag size="small" :type="tagType(it.type)" effect="plain">{{ typeName(it.type) }}</el-tag>
              <span class="gs-title" v-html="highlightText(it.highlightTitle || it.title, lastKw)"></span>
            </div>
            <div class="gs-snippet">
              <span
                v-for="(f, j) in (it.highlightContent && it.highlightContent.length ? it.highlightContent : [it.content])"
                :key="j"
                v-html="highlightText(f, lastKw)"
              ></span>
            </div>
            <div class="gs-row-foot">
              <span>匹配度 {{ it.score }}</span>
              <span v-if="it.createTime">· {{ it.createTime }}</span>
            </div>
          </div>
        </div>

        <div v-if="result.total > 0" class="gs-pager">
          <el-pagination
            v-model:current-page="page"
            :page-size="size"
            :total="result.total"
            layout="prev, pager, next"
            background
            @current-change="doSearch"
          />
        </div>
      </template>
    </el-dialog>

    <!-- 结果详情抽屉：点结果即可看全文，不依赖业务页面路由 -->
    <el-drawer v-model="detailVisible" size="520px" :with-header="false">
      <div v-if="detail" class="gs-detail">
        <div class="gs-detail-head">
          <el-tag size="small" :type="tagType(detail.type)" effect="plain">{{ typeName(detail.type) }}</el-tag>
          <h3 v-html="highlightText(detail.title, lastKw)"></h3>
        </div>
        <div class="gs-detail-meta">
          <span>匹配度 {{ detail.score }}</span>
          <span v-if="detail.trainingId">所属实训 ID：{{ detail.trainingId }}</span>
          <span v-if="detail.createTime">{{ detail.createTime }}</span>
        </div>
        <div class="gs-detail-body">{{ detail.content || '（该条记录没有正文）' }}</div>
        <div class="gs-detail-tip">以上内容来自 Elasticsearch 索引中的文档，检索时直接返回，不需要再回查数据库。</div>
      </div>
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onBeforeUnmount, nextTick, watch } from 'vue'
import { Search } from '@element-plus/icons-vue'
import request from '@/utils/request'

const keyword = ref('')
const lastKw = ref('')
const suggests = ref([])
const suggestLoading = ref(false)
const suggestTip = ref('')
const hotList = ref([])
const panelVisible = ref(false)
const activeIndex = ref(-1)
const inputRef = ref(null)
const wrapRef = ref(null)

const dialogVisible = ref(false)
const loading = ref(false)
const page = ref(1)
const size = 10
const type = ref('')
const items = ref([])
const result = reactive({ total: 0, took: 0, facets: {}, degraded: false, msg: '' })
const detailVisible = ref(false)
const detail = ref(null)

const openDetail = it => {
  detail.value = it
  detailVisible.value = true
}

const TYPE_MAP = { training: '实训', result: '成果', user: '用户' }
const typeName = t => TYPE_MAP[t] || (t ? t : '其他')
const tagType = t => (t === 'training' ? 'primary' : t === 'result' ? 'success' : 'info')

/* ---------- 高亮：只高亮用户真正输入的关键词 ---------- */
const escapeHtml = s => String(s == null ? '' : s)
  .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
  .replace(/"/g, '&quot;').replace(/'/g, '&#39;')

// ES 的 highlight 片段带 <em> 标签，先剥掉，只留纯文本
const stripTags = s => String(s == null ? '' : s).replace(/<em[^>]*>/g, '').replace(/<\/em>/g, '')

// 把关键词（多词按空格拆）在纯文本里做精确匹配并包一层 <em>，其余内容一律不高亮
const highlightText = (s, kw) => {
  const plain = stripTags(s)
  const terms = String(kw || '').trim().split(/\s+/).filter(Boolean)
  if (!terms.length) return escapeHtml(plain)
  const pattern = terms
    .map(t => escapeHtml(t).replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .sort((a, b) => b.length - a.length)
    .join('|')
  return escapeHtml(plain).replace(new RegExp('(' + pattern + ')', 'gi'), m => `<em class="es-hl">${m}</em>`)
}

/* ---------- 输入联想（防抖 300ms + 丢弃过期响应） ---------- */
let timer = null
let seq = 0
let suppress = false   // 程序化回填关键词（点联想、点热词）时，不要再反过来多请求一次

const scheduleSuggest = () => {
  const kw = keyword.value.trim()
  clearTimeout(timer)
  if (!kw) {
    suggests.value = []
    suggestLoading.value = false
    if (!hotList.value.length) fetchHot()   // 清空输入时回退到热词榜
    return
  }
  timer = setTimeout(() => fetchSuggest(kw), 300)
}

/**
 * 不用 @input 事件驱动联想，改成监听 keyword 的值变化。
 * 原因：中文输入法（拼音/五笔）合成期间，原生 input 事件里是"还没上屏的拼音串"，
 * 而且上屏那一下 input / compositionend 的先后顺序各浏览器还不一样，
 * 监听事件很容易拿到旧值或空值去请求，表现就是"打中文没有联想"。
 * 监听 v-model 的值，只有真正上屏的文本才会触发，天然绕开这个坑；
 * 拼音串上屏前不请求，也顺便少打了一半无效请求。
 */
watch(keyword, () => {
  if (suppress) { suppress = false; return }
  panelVisible.value = true
  activeIndex.value = -1
  scheduleSuggest()
})

/* ---------- 热词榜：来自 /api/search/log/hot（ES terms 聚合） ---------- */
const fetchHot = async () => {
  try {
    const res = await request.get('/search/log/hot', { params: { size: 8 } })
    hotList.value = res.data || []
  } catch (e) {
    hotList.value = []
  }
}

const pickHot = kw => {
  suppress = true
  keyword.value = kw
  closePanel()
  runSearch(kw)
}

const fetchSuggest = async kw => {
  const mySeq = ++seq
  suggestLoading.value = true
  suggestTip.value = ''
  try {
    // silent：联想失败时不要弹全局错误框，只在下拉里给一句提示，避免每敲一个字弹一次
    const res = await request.get('/search/suggest', { params: { kw }, silent: true })
    if (mySeq !== seq) return
    suggests.value = res.data || []
  } catch (e) {
    if (mySeq !== seq) return
    suggests.value = []
    const st = e?.response?.status
    const code = e?.response?.data?.code
    suggestTip.value = (st === 429 || code === 429)
      ? '联想请求太频繁被限流，停一秒再打'
      : '联想暂时不可用（可回车直接搜索）'
  } finally {
    if (mySeq === seq) suggestLoading.value = false
  }
}

const openPanel = () => {
  panelVisible.value = true
  if (keyword.value.trim()) {
    // 已有输入时重新聚焦，补一次联想（面板里可能还是上次的旧结果）
    if (!suggests.value.length) scheduleSuggest()
  } else if (!hotList.value.length) {
    // 空输入时不显示空白面板：先拉热词，有数据才展开
    fetchHot()
  }
}

const closePanel = () => {
  panelVisible.value = false
  activeIndex.value = -1
}

const moveActive = step => {
  if (!suggests.value.length) return
  const n = suggests.value.length
  activeIndex.value = (activeIndex.value + step + n) % n
}

const pickSuggest = s => {
  suppress = true
  keyword.value = s.text
  closePanel()
  runSearch(s.text)
}

const onEnter = () => {
  if (activeIndex.value >= 0 && suggests.value[activeIndex.value]) {
    pickSuggest(suggests.value[activeIndex.value])
    return
  }
  const kw = keyword.value.trim()
  if (kw) runSearch(kw)
}

/* ---------- 结果查询 ---------- */
const runSearch = kw => {
  lastKw.value = kw
  page.value = 1
  type.value = ''
  dialogVisible.value = true
  doSearch()
}

const switchType = t => {
  type.value = t
  page.value = 1
  doSearch()
}

const doSearch = async () => {
  if (!lastKw.value) return
  loading.value = true
  try {
    const res = await request.get('/search/global', {
      params: { kw: lastKw.value, type: type.value || undefined, page: page.value, size }
    })
    const d = res.data || {}
    result.total = d.total || 0
    result.took = d.took || 0
    result.facets = d.facets || {}
    result.degraded = !!d.degraded
    result.msg = d.msg || ''
    items.value = d.items || []
  } catch (e) {
    items.value = []
    result.total = 0
  } finally {
    loading.value = false
  }
}

/* 点空白处收起联想面板 */
const onClickOutside = e => {
  if (wrapRef.value && !wrapRef.value.contains(e.target)) closePanel()
}

onMounted(() => {
  document.addEventListener('click', onClickOutside)
  nextTick(() => inputRef.value && inputRef.value.focus && inputRef.value.focus())
})
onBeforeUnmount(() => document.removeEventListener('click', onClickOutside))
</script>

<style scoped>
.gs-wrap {
  position: relative;
  width: 360px;
  /* 不参与 flex 收缩：窗口变窄时否则搜索框会被压成几十像素，联想面板跟着变窄，看起来像"没有联想" */
  flex: 0 0 360px;
  max-width: 92vw;
}

.gs-input :deep(.el-input__wrapper) {
  border-radius: 18px;
}

.gs-panel {
  position: absolute;
  top: 44px;
  left: 0;
  right: 0;
  background: #fff;
  border: 1px solid #ebeef5;
  border-radius: 8px;
  box-shadow: 0 6px 20px rgba(0, 0, 0, .12);
  z-index: 3000;
  padding: 6px 0;
  max-height: 320px;
  overflow: auto;
}

.gs-tip {
  padding: 10px 14px;
  color: #909399;
  font-size: 13px;
}

.gs-hot-title {
  padding: 8px 14px 4px;
  font-size: 12px;
  color: #909399;
}

.gs-hot {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 4px 14px 10px;
}

.gs-hot-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 12px;
  background: #f4f6f9;
  color: #4a5160;
  font-size: 13px;
  cursor: pointer;
  transition: all .15s;
}

.gs-hot-item:hover {
  background: #e8f2ff;
  color: #1677ff;
}

.gs-hot-item.top {
  background: #fff3e8;
  color: #d46b08;
}

.gs-hot-item em {
  font-style: normal;
  font-size: 11px;
  opacity: .6;
}

.gs-hint {
  padding: 6px 14px 8px;
  font-size: 11px;
  color: #b4b9c2;
  border-top: 1px solid #f4f5f7;
  margin-top: 4px;
}

.gs-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  cursor: pointer;
  font-size: 14px;
}

.gs-item.active {
  background: #ecf5ff;
}

.gs-item-text {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.gs-item-go {
  color: #c0c4cc;
  font-size: 12px;
}

.gs-dialog-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 16px;
  font-weight: 600;
}

.gs-kw {
  color: #409eff;
}

.gs-meta {
  font-size: 12px;
  color: #909399;
  font-weight: 400;
}

.gs-tabs {
  display: flex;
  gap: 18px;
  border-bottom: 1px solid #ebeef5;
  padding-bottom: 8px;
  margin-bottom: 8px;
}

.gs-tab {
  cursor: pointer;
  font-size: 13px;
  color: #606266;
  padding: 2px 4px;
  border-radius: 4px;
}

.gs-tab.on {
  color: #409eff;
  background: #ecf5ff;
  font-weight: 600;
}

.gs-list {
  min-height: 200px;
  max-height: 56vh;
  overflow: auto;
}

.gs-empty {
  padding: 40px 0;
  text-align: center;
  color: #909399;
  font-size: 14px;
}

.gs-row {
  padding: 12px 4px;
  border-bottom: 1px dashed #f0f0f0;
  cursor: pointer;
  transition: background .15s;
}

.gs-row:hover {
  background: #f7f9fc;
}

.gs-row-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.gs-title {
  font-size: 15px;
  color: #303133;
}

.gs-snippet {
  margin-top: 6px;
  font-size: 13px;
  color: #606266;
  line-height: 1.6;
}

.gs-row-foot {
  margin-top: 6px;
  font-size: 12px;
  color: #a8abb2;
  display: flex;
  gap: 6px;
}

.gs-pager {
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
}

.gs-detail-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.gs-detail-head h3 {
  margin: 0;
  font-size: 17px;
  color: #1f2329;
}

.gs-detail-meta {
  margin-top: 10px;
  display: flex;
  gap: 16px;
  font-size: 12px;
  color: #8a919e;
}

.gs-detail-body {
  margin-top: 16px;
  padding: 14px;
  background: #f7f8fa;
  border-radius: 8px;
  font-size: 14px;
  line-height: 1.8;
  color: #333;
  white-space: pre-wrap;
  word-break: break-word;
}

.gs-detail-tip {
  margin-top: 14px;
  font-size: 12px;
  color: #a3a9b3;
}

.gs-fade-enter-active,
.gs-fade-leave-active {
  transition: opacity .15s;
}

.gs-fade-enter-from,
.gs-fade-leave-to {
  opacity: 0;
}
</style>

<style>
/* 高亮样式要全局生效：v-html 内容不受 scoped 影响 */
.es-hl {
  color: #1677ff;
  font-style: normal;
  font-weight: 600;
  background: #e8f2ff;
  padding: 0 2px;
  border-radius: 2px;
}
</style>
